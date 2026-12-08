package moe.antimony.hoshi.features.comic

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.di.IoDispatcher

@Singleton
class ComicRepository @Inject constructor(
    @param:FilesDir private val filesDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val indexMutex = Mutex()
    private val comicsRoot: File get() = File(filesDir, "Comics")
    private val indexFile: File get() = File(comicsRoot, "comics_index.json")

    private val _books = MutableStateFlow<List<ComicBookEntry>>(emptyList())
    val books: Flow<List<ComicBookEntry>> = _books.asStateFlow()

    @Volatile
    private var loaded = false

    suspend fun loadBooks(): List<ComicBookEntry> = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            _books.value
        }
    }

    suspend fun getBook(id: String): ComicBookEntry? = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            _books.value.firstOrNull { it.id == id }
        }
    }

    fun coverFile(entry: ComicBookEntry): File? =
        entry.coverFileName?.let { File(bookDir(entry.id), it) }?.takeIf { it.isFile }

    suspend fun importFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
    ): ComicBookEntry = withContext(io) {
        val displayName = queryDisplayName(contentResolver, uri) ?: uri.lastPathSegment ?: "comic"
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
        val format = when (ext) {
            "cbz", "zip" -> ComicFormat.Cbz
            "pdf" -> ComicFormat.Pdf
            else -> throw IllegalArgumentException("Unsupported file type '.$ext'. Select a .cbz or .pdf file.")
        }
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected file.")
        input.use { stream ->
            importFromStream(
                input = stream,
                displayName = displayName,
                format = format,
            )
        }
    }

    internal suspend fun importFromStream(
        input: InputStream,
        displayName: String,
        format: ComicFormat,
    ): ComicBookEntry = withContext(io) {
        val id = UUID.randomUUID().toString()
        val dir = bookDir(id).apply { mkdirs() }
        val ext = if (format == ComicFormat.Cbz) "cbz" else "pdf"
        val targetFileName = "book.$ext"
        val targetFile = File(dir, targetFileName)
        try {
            FileOutputStream(targetFile).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
            val title = displayName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .substringBeforeLast('.')
                .trim()
                .ifBlank { "Untitled" }
            var mokuroFileName: String? = null
            val pageCount: Int
            val coverFileName: String?
            when (format) {
                ComicFormat.Cbz -> {
                    ZipFile(targetFile).use { zip ->
                        val imageEntries = sortedCbzImageEntries(zip)
                        require(imageEntries.isNotEmpty()) { "CBZ archive contains no supported images." }
                        pageCount = imageEntries.size
                        // Auto-extract embedded .mokuro JSON if present inside the archive.
                        val embeddedMokuro = zip.entries().asSequence()
                            .firstOrNull { !it.isDirectory && it.name.lowercase(Locale.ROOT).endsWith(".mokuro") }
                        if (embeddedMokuro != null) {
                            val raw = zip.getInputStream(embeddedMokuro).bufferedReader(Charsets.UTF_8).use { it.readText() }
                            if (runCatching { MokuroParser.parse(raw) }.isSuccess) {
                                File(dir, SIDECAR_MOKURO_NAME).writeText(raw, Charsets.UTF_8)
                                mokuroFileName = SIDECAR_MOKURO_NAME
                            }
                        }
                        val firstBytes = zip.getInputStream(zip.getEntry(imageEntries.first())).use { it.readBytes() }
                        coverFileName = writeCoverThumbnail(dir, decodeScaledBitmap(firstBytes, MAX_COVER_EDGE_PX))
                    }
                }
                ComicFormat.Pdf -> {
                    ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        PdfRenderer(fd).use { renderer ->
                            require(renderer.pageCount > 0) { "PDF document contains no pages." }
                            pageCount = renderer.pageCount
                            val coverBitmap = renderPdfPageInternal(renderer, 0, MAX_COVER_EDGE_PX)
                            coverFileName = writeCoverThumbnail(dir, coverBitmap)
                        }
                    }
                }
            }
            val entry = ComicBookEntry(
                id = id,
                title = title,
                format = format,
                fileName = targetFileName,
                coverFileName = coverFileName,
                mokuroFileName = mokuroFileName,
                pageCount = pageCount,
                currentPage = 0,
                readingDirection = if (format == ComicFormat.Cbz) ComicReadingDirection.Rtl else ComicReadingDirection.Ltr,
                lastAccess = System.currentTimeMillis(),
            )
            indexMutex.withLock {
                ensureLoadedLocked()
                val updated = listOf(entry) + _books.value.filterNot { it.id == entry.id }
                saveIndexLocked(updated)
            }
            entry
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    suspend fun attachMokuro(
        comicId: String,
        contentResolver: ContentResolver,
        uri: Uri,
    ): ComicBookEntry = withContext(io) {
        val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalArgumentException("Could not open .mokuro file.")
        attachMokuroJson(comicId, raw)
    }

    internal suspend fun attachMokuroJson(comicId: String, rawJson: String): ComicBookEntry = withContext(io) {
        // Validate before saving.
        MokuroParser.parse(rawJson)
        indexMutex.withLock {
            ensureLoadedLocked()
            val existing = _books.value.firstOrNull { it.id == comicId }
                ?: throw IllegalArgumentException("Book not found.")
            val dir = bookDir(comicId).apply { mkdirs() }
            File(dir, SIDECAR_MOKURO_NAME).writeText(rawJson, Charsets.UTF_8)
            val updatedEntry = existing.copy(mokuroFileName = SIDECAR_MOKURO_NAME)
            saveIndexLocked(_books.value.map { if (it.id == comicId) updatedEntry else it })
            updatedEntry
        }
    }

    suspend fun loadMokuro(entry: ComicBookEntry): MokuroDocument? = withContext(io) {
        val name = entry.mokuroFileName ?: return@withContext null
        val file = File(bookDir(entry.id), name)
        if (!file.isFile) return@withContext null
        runCatching { MokuroParser.parse(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    suspend fun cbzImageEntryNames(entry: ComicBookEntry): List<String> = withContext(io) {
        if (entry.format != ComicFormat.Cbz) return@withContext emptyList()
        val file = bookFile(entry)
        if (!file.isFile) return@withContext emptyList()
        ZipFile(file).use { sortedCbzImageEntries(it) }
    }

    suspend fun renderPage(
        entry: ComicBookEntry,
        pageIndex: Int,
        maxEdgePx: Int = DEFAULT_PAGE_MAX_EDGE_PX,
    ): Bitmap = withContext(io) {
        val file = bookFile(entry)
        require(file.isFile) { "Book file is missing." }
        when (entry.format) {
            ComicFormat.Cbz -> ZipFile(file).use { zip ->
                val names = sortedCbzImageEntries(zip)
                val targetName = names.getOrNull(pageIndex)
                    ?: throw IndexOutOfBoundsException("Page $pageIndex out of bounds (${names.size}).")
                val bytes = zip.getInputStream(zip.getEntry(targetName)).use { it.readBytes() }
                decodeScaledBitmap(bytes, maxEdgePx)
                    ?: throw IllegalStateException("Could not decode page image $targetName.")
            }
            ComicFormat.Pdf -> ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    require(pageIndex in 0 until renderer.pageCount) {
                        "Page $pageIndex out of bounds (${renderer.pageCount})."
                    }
                    renderPdfPageInternal(renderer, pageIndex, maxEdgePx)
                }
            }
        }
    }

    /** Crops a normalized [region] at high resolution for crisp Japanese OCR. */
    suspend fun cropPageForOcr(
        entry: ComicBookEntry,
        pageIndex: Int,
        region: ComicRegionRect,
    ): Bitmap = withContext(io) {
        val normalized = region.normalized()
        require(normalized.isMeaningful()) { "Selected region is too small for OCR." }
        val pageBitmap = renderPage(entry, pageIndex, OCR_PAGE_MAX_EDGE_PX)
        try {
            val left = (normalized.left * pageBitmap.width).toInt().coerceIn(0, pageBitmap.width - 1)
            val top = (normalized.top * pageBitmap.height).toInt().coerceIn(0, pageBitmap.height - 1)
            val right = (normalized.right * pageBitmap.width).toInt().coerceIn(left + 1, pageBitmap.width)
            val bottom = (normalized.bottom * pageBitmap.height).toInt().coerceIn(top + 1, pageBitmap.height)
            Bitmap.createBitmap(pageBitmap, left, top, right - left, bottom - top)
        } finally {
            pageBitmap.recycle()
        }
    }

    suspend fun updateProgress(comicId: String, pageIndex: Int) = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            val updated = _books.value.map { entry ->
                if (entry.id == comicId) {
                    val clamped = pageIndex.coerceIn(0, (entry.pageCount - 1).coerceAtLeast(0))
                    entry.copy(currentPage = clamped, lastAccess = System.currentTimeMillis())
                } else {
                    entry
                }
            }.sortedByDescending { it.lastAccess }
            saveIndexLocked(updated)
        }
    }

    suspend fun updateReaderPreferences(
        comicId: String,
        direction: ComicReadingDirection? = null,
        fitMode: ComicFitMode? = null,
    ): ComicBookEntry? = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            var target: ComicBookEntry? = null
            val updated = _books.value.map { entry ->
                if (entry.id == comicId) {
                    entry.copy(
                        readingDirection = direction ?: entry.readingDirection,
                        fitMode = fitMode ?: entry.fitMode,
                    ).also { target = it }
                } else {
                    entry
                }
            }
            if (target != null) saveIndexLocked(updated)
            target
        }
    }

    suspend fun deleteBook(comicId: String) = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            val updated = _books.value.filterNot { it.id == comicId }
            saveIndexLocked(updated)
            bookDir(comicId).deleteRecursively()
        }
    }

    private fun bookDir(id: String): File = File(comicsRoot, id)

    private fun bookFile(entry: ComicBookEntry): File = File(bookDir(entry.id), entry.fileName)

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!indexFile.isFile) {
            _books.value = emptyList()
            return
        }
        val parsed = runCatching {
            json.decodeFromString<ComicLibraryIndex>(indexFile.readText(Charsets.UTF_8))
        }.getOrNull()
        _books.value = parsed?.books.orEmpty().sortedByDescending { it.lastAccess }
    }

    private fun saveIndexLocked(books: List<ComicBookEntry>) {
        comicsRoot.mkdirs()
        val payload = json.encodeToString(ComicLibraryIndex(books))
        val tmp = File(comicsRoot, "${indexFile.name}.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
        _books.value = books
    }

    private fun renderPdfPageInternal(renderer: PdfRenderer, pageIndex: Int, maxEdgePx: Int): Bitmap {
        renderer.openPage(pageIndex).use { page ->
            val srcW = page.width.coerceAtLeast(1)
            val srcH = page.height.coerceAtLeast(1)
            val scale = minOf(maxEdgePx.toFloat() / maxOf(srcW, srcH).toFloat(), 3.0f).coerceAtLeast(0.5f)
            val width = (srcW * scale).toInt().coerceAtLeast(1)
            val height = (srcH * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, Rect(0, 0, width, height), null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        }
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (longest > 0 && longest / (sampleSize * 2) >= maxEdgePx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun writeCoverThumbnail(dir: File, bitmap: Bitmap?): String? {
        if (bitmap == null) return null
        return try {
            val file = File(dir, COVER_FILE_NAME)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            COVER_FILE_NAME
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String? =
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()

    companion object {
        private const val COVER_FILE_NAME = "cover.jpg"
        private const val SIDECAR_MOKURO_NAME = "sidecar.mokuro"
        private const val MAX_COVER_EDGE_PX = 512
        private const val DEFAULT_PAGE_MAX_EDGE_PX = 1800
        private const val OCR_PAGE_MAX_EDGE_PX = 2800

        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp")

        internal fun sortedCbzImageEntries(zip: ZipFile): List<String> =
            zip.entries().asSequence()
                .filter { !it.isDirectory }
                .map { it.name }
                .filter { name ->
                    val normalized = name.replace('\\', '/')
                    val base = normalized.substringAfterLast('/')
                    val ext = base.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
                    !normalized.startsWith("__MACOSX/") && !base.startsWith(".") && ext in IMAGE_EXTENSIONS
                }
                .sortedWith(NaturalSortComparator)
                .toList()
    }
}
