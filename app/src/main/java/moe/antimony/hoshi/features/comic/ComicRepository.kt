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
import java.nio.charset.Charset
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.CacheDir
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.di.IoDispatcher

@Singleton
class ComicRepository @Inject constructor(
    @param:FilesDir private val filesDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    @param:CacheDir private val cacheDir: File = File(filesDir.parentFile ?: filesDir, "cache"),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val indexMutex = Mutex()
    private val pageFileMutex = Mutex()
    private val pageFilesRoot: File get() = File(cacheDir, "comic-pages")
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
        val format = ComicFolderImportPlanner.comicArchiveFormat(displayName)
            ?: throw IllegalArgumentException(
                "Unsupported file type '${displayName.substringAfterLast('.', "")}'. Select .cbz, .pdf, or image files.",
            )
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

    /**
     * Imports a user-selected batch of files:
     * - `.cbz`/`.zip`/`.pdf` files import as individual books (auto-pairing any selected `.mokuro` with matching stem).
     * - Loose `.jpg`/`.png`/`.webp`/`.bmp` files selected together are grouped into one naturally-sorted manga volume.
     */
    suspend fun importFilesBatch(
        contentResolver: ContentResolver,
        uris: List<Uri>,
    ): List<ComicBookEntry> = withContext(io) {
        if (uris.isEmpty()) return@withContext emptyList()
        val named = uris.map { uri -> uri to (queryDisplayName(contentResolver, uri) ?: uri.lastPathSegment ?: "file") }
            .filterNot { (_, name) -> ComicFolderImportPlanner.isIgnoredName(name) }
        val mokuroUris = named.filter { (_, name) -> ComicFolderImportPlanner.isMokuroFile(name) }
        val mokuroByStem = mokuroUris.associateBy { (_, name) -> ComicFolderImportPlanner.stemOf(name) }
        val imageUris = named.filter { (_, name) -> ComicFolderImportPlanner.isComicImageFile(name) }
        val otherUris = named.filter { (_, name) ->
            !ComicFolderImportPlanner.isMokuroFile(name) && !ComicFolderImportPlanner.isComicImageFile(name)
        }

        val imported = mutableListOf<ComicBookEntry>()
        val errors = mutableListOf<String>()

        for ((uri, name) in otherUris) {
            currentCoroutineContext().ensureActive()
            try {
                val entry = importFromUri(contentResolver, uri)
                val matchingMokuro = mokuroByStem[ComicFolderImportPlanner.stemOf(name)]?.first
                    ?: if (otherUris.size == 1 && imageUris.isEmpty() && mokuroUris.size == 1) mokuroUris.first().first else null
                val finalEntry = if (matchingMokuro != null && !entry.hasMokuro) {
                    runCatching { attachMokuro(entry.id, contentResolver, matchingMokuro) }.getOrDefault(entry)
                } else {
                    entry
                }
                imported += finalEntry
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors += "$name: ${error.message ?: "Import failed."}"
            }
        }

        if (imageUris.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val sortedImages = imageUris.sortedWith { a, b -> NaturalSortComparator.compare(a.second, b.second) }
            val volumeTitle = deriveVolumeTitleFromImageNames(sortedImages.map { it.second })
            val mokuroJson = (mokuroByStem[ComicFolderImportPlanner.stemOf(volumeTitle)]?.first
                ?: mokuroUris.firstOrNull()?.first)?.let { mokuroUri ->
                runCatching {
                    contentResolver.openInputStream(mokuroUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            try {
                imported += importImageFolder(
                    title = volumeTitle,
                    images = sortedImages.map { (uri, name) ->
                        name to {
                            contentResolver.openInputStream(uri)
                                ?: throw IllegalArgumentException("Could not open image $name.")
                        }
                    },
                    mokuroJson = mokuroJson,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors += error.message ?: "Failed to import images."
            }
        }

        if (imported.isEmpty() && errors.isNotEmpty()) {
            throw IllegalArgumentException(errors.joinToString("\n"))
        }
        if (imported.isEmpty() && mokuroUris.isNotEmpty()) {
            throw IllegalArgumentException("Select a .cbz, .pdf, or image files together with a .mokuro file (or attach .mokuro from a book's menu).")
        }
        imported
    }

    /** Imports a SAF folder containing loose JPG/PNG/WebP pages, multi-volume subfolders, and/or CBZ/PDF files with auto-paired .mokuro sidecars. */
    suspend fun importFolderFromTreeUri(
        contentResolver: ContentResolver,
        treeUri: Uri,
    ): List<ComicBookEntry> = withContext(io) {
        val tree = SafComicFolderTree(contentResolver, treeUri)
        val plan = ComicFolderImportPlanner(tree).plan(
            rootKey = tree.rootDocumentUri(),
            rootTitle = tree.rootDisplayName(),
        )
        require(plan.isNotEmpty()) { "Selected folder contains no supported images, CBZ archives, or PDF files." }

        val imported = mutableListOf<ComicBookEntry>()
        val errors = mutableListOf<String>()
        for (item in plan) {
            currentCoroutineContext().ensureActive()
            when (item) {
                is ComicFolderImportItem.ImageVolume -> {
                    try {
                        val mokuroJson = item.mokuroKey?.let { uri ->
                            runCatching {
                                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            }.getOrNull()
                        }
                        imported += importImageFolder(
                            title = item.title,
                            images = item.images.map { img ->
                                img.relativePath to {
                                    contentResolver.openInputStream(img.key)
                                        ?: throw IllegalArgumentException("Could not open image ${img.relativePath}.")
                                }
                            },
                            mokuroJson = mokuroJson,
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        errors += "${item.title}: ${error.message ?: "Import failed."}"
                    }
                }
                is ComicFolderImportItem.ArchiveFile -> {
                    try {
                        val input = contentResolver.openInputStream(item.fileKey)
                            ?: throw IllegalArgumentException("Could not open ${item.displayName}.")
                        val entry = input.use { stream ->
                            importFromStream(
                                input = stream,
                                displayName = item.displayName,
                                format = item.format,
                            )
                        }
                        val finalEntry = if (item.mokuroKey != null && !entry.hasMokuro) {
                            runCatching { attachMokuro(entry.id, contentResolver, item.mokuroKey) }.getOrDefault(entry)
                        } else {
                            entry
                        }
                        imported += finalEntry
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        errors += "${item.displayName}: ${error.message ?: "Import failed."}"
                    }
                }
            }
        }
        if (imported.isEmpty() && errors.isNotEmpty()) {
            throw IllegalArgumentException(errors.joinToString("\n"))
        }
        imported
    }

    internal suspend fun importImageFolder(
        title: String,
        images: List<Pair<String, () -> InputStream>>,
        mokuroJson: String? = null,
    ): ComicBookEntry = withContext(io) {
        require(images.isNotEmpty()) { "Folder contains no supported images." }
        val id = UUID.randomUUID().toString()
        val dir = bookDir(id).apply { mkdirs() }
        val pagesDir = File(dir, PAGES_DIR_NAME).apply { mkdirs() }
        try {
            val sorted = images.sortedWith { a, b -> NaturalSortComparator.compare(a.first, b.first) }
            val writtenFiles = mutableListOf<File>()
            sorted.forEachIndexed { idx, (rawRelPath, streamFactory) ->
                currentCoroutineContext().ensureActive()
                val safeRel = sanitizeRelativeImagePath(rawRelPath, idx)
                val outFile = File(pagesDir, safeRel)
                // Guard against path traversal and collisions.
                val canonicalRoot = pagesDir.canonicalFile
                val targetFile = if (outFile.canonicalFile.path.startsWith(canonicalRoot.path + File.separator) && !outFile.exists()) {
                    outFile
                } else {
                    val ext = rawRelPath.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                    File(pagesDir, "%05d.%s".format(Locale.ROOT, idx, ext))
                }
                targetFile.parentFile?.mkdirs()
                streamFactory().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                writtenFiles += targetFile
            }
            require(writtenFiles.isNotEmpty()) { "Folder contains no readable images." }

            var mokuroFileName: String? = null
            if (!mokuroJson.isNullOrBlank() && runCatching { MokuroParser.parse(mokuroJson) }.isSuccess) {
                File(dir, SIDECAR_MOKURO_NAME).writeText(mokuroJson, Charsets.UTF_8)
                mokuroFileName = SIDECAR_MOKURO_NAME
            }

            val firstImage = sortedImageFolderFiles(pagesDir).firstOrNull() ?: writtenFiles.first()
            val coverBitmap = runCatching { decodeScaledBitmapFile(firstImage, MAX_COVER_EDGE_PX) }.getOrNull()
            val coverFileName = writeCoverThumbnail(dir, coverBitmap)

            val entry = ComicBookEntry(
                id = id,
                title = title.trim().ifBlank { "Untitled" },
                format = ComicFormat.ImageFolder,
                fileName = PAGES_DIR_NAME,
                coverFileName = coverFileName,
                mokuroFileName = mokuroFileName,
                pageCount = writtenFiles.size,
                currentPage = 0,
                readingDirection = ComicReadingDirection.Rtl,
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
            val title = comicTitleFromFileName(displayName)
            var mokuroFileName: String? = null
            val pageCount: Int
            val coverFileName: String?
            when (format) {
                ComicFormat.Cbz -> {
                    openZipFile(targetFile).use { zip ->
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
                        val coverEntry = zip.getEntry(imageEntries.first())
                        val cover = decodeScaledBitmapStream(MAX_COVER_EDGE_PX) { zip.getInputStream(coverEntry) }
                        coverFileName = writeCoverThumbnail(dir, cover)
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
                ComicFormat.ImageFolder -> {
                    throw IllegalArgumentException("Use importImageFolder for loose image folders.")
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

    suspend fun pageEntryNames(entry: ComicBookEntry): List<String> = withContext(io) {
        when (entry.format) {
            ComicFormat.Cbz -> {
                val file = bookFile(entry)
                if (!file.isFile) return@withContext emptyList()
                openZipFile(file).use { sortedCbzImageEntries(it) }
            }
            ComicFormat.ImageFolder -> {
                val pagesDir = bookFile(entry)
                if (!pagesDir.isDirectory) return@withContext emptyList()
                sortedImageFolderFiles(pagesDir).map { it.relativeTo(pagesDir).path.replace('\\', '/') }
            }
            ComicFormat.Pdf -> emptyList()
        }
    }

    /** Renders a page at about [maxEdgePx], with [gamma] baked in when it is not 1. */
    suspend fun renderPage(
        entry: ComicBookEntry,
        pageIndex: Int,
        maxEdgePx: Int = DEFAULT_PAGE_MAX_EDGE_PX,
        gamma: Float = 1f,
    ): Bitmap = withContext(io) {
        val bitmap = renderPageUntoned(entry, pageIndex, maxEdgePx, mutable = gamma != 1f)
        if (gamma != 1f) ComicPageToneMath.applyLut(bitmap, ComicPageToneMath.gammaLut(gamma))
        bitmap
    }

    private suspend fun renderPageUntoned(
        entry: ComicBookEntry,
        pageIndex: Int,
        maxEdgePx: Int,
        mutable: Boolean = false,
    ): Bitmap {
        val file = bookFile(entry)
        return when (entry.format) {
            ComicFormat.Cbz -> {
                // Decode from a small extracted file, not a byte array of the whole entry; the same
                // file feeds BitmapRegionDecoder for sharp zoom and OCR crops.
                val pageFile = extractCbzPage(entry, pageIndex)
                decodeScaledBitmapFile(pageFile, maxEdgePx, mutable)
                    ?: throw IllegalStateException("Could not decode page image ${pageFile.name}.")
            }
            ComicFormat.Pdf -> {
                require(file.isFile) { "Book file is missing." }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { renderer ->
                        require(pageIndex in 0 until renderer.pageCount) {
                            "Page $pageIndex out of bounds (${renderer.pageCount})."
                        }
                        renderPdfPageInternal(renderer, pageIndex, maxEdgePx)
                    }
                }
            }
            ComicFormat.ImageFolder -> {
                require(file.isDirectory) { "Book pages folder is missing." }
                val files = sortedImageFolderFiles(file)
                val target = files.getOrNull(pageIndex)
                    ?: throw IndexOutOfBoundsException("Page $pageIndex out of bounds (${files.size}).")
                decodeScaledBitmapFile(target, maxEdgePx, mutable)
                    ?: throw IllegalStateException("Could not decode page image ${target.name}.")
            }
        }
    }

    /**
     * Opens a decoder for any region of one page, or null when the page format cannot be region
     * decoded (for example BMP). The caller owns the decoder and must close it.
     */
    internal suspend fun openPageDecoder(entry: ComicBookEntry, pageIndex: Int): ComicPageDecoder? = withContext(io) {
        try {
            val file = bookFile(entry)
            when (entry.format) {
                ComicFormat.Cbz -> ImageFileRegionDecoder.open(extractCbzPage(entry, pageIndex))
                ComicFormat.ImageFolder -> {
                    if (!file.isDirectory) return@withContext null
                    sortedImageFolderFiles(file).getOrNull(pageIndex)?.let(ImageFileRegionDecoder::open)
                }
                ComicFormat.Pdf -> PdfPageRegionDecoder.open(file, pageIndex)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts one CBZ page to the cache so it can be decoded from a file. Only the open book's
     * pages are kept, and at most [MAX_CACHED_PAGE_FILES] of them.
     */
    private suspend fun extractCbzPage(entry: ComicBookEntry, pageIndex: Int): File = pageFileMutex.withLock {
        val archive = bookFile(entry)
        require(archive.isFile) { "Book file is missing." }
        val bookPagesDir = File(pageFilesRoot, entry.id)
        pageFilesRoot.listFiles()?.forEach { if (it.name != entry.id) it.deleteRecursively() }
        bookPagesDir.mkdirs()
        val existing = bookPagesDir.listFiles()?.firstOrNull {
            it.name.substringBefore('.') == pageIndex.toString() && !it.name.endsWith(".tmp") && it.length() > 0
        }
        if (existing != null) {
            existing.setLastModified(System.currentTimeMillis())
            return@withLock existing
        }
        val target = openZipFile(archive).use { zip ->
            val names = sortedCbzImageEntries(zip)
            val targetName = names.getOrNull(pageIndex)
                ?: throw IndexOutOfBoundsException("Page $pageIndex out of bounds (${names.size}).")
            val ext = targetName.substringAfterLast('.', "img").lowercase(Locale.ROOT)
            val out = File(bookPagesDir, "$pageIndex.$ext")
            val tmp = File(bookPagesDir, "$pageIndex.$ext.tmp")
            zip.getInputStream(zip.getEntry(targetName)).use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            }
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            out
        }
        bookPagesDir.listFiles()
            ?.filter { it.isFile && it != target }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_CACHED_PAGE_FILES - 1)
            ?.forEach { it.delete() }
        target
    }

    /**
     * Crops a normalized [region] at high resolution for crisp Japanese OCR. Decodes only that
     * region (page long edge up to [OCR_PAGE_MAX_EDGE_PX]) instead of rendering the whole page.
     */
    suspend fun cropPageForOcr(
        entry: ComicBookEntry,
        pageIndex: Int,
        region: ComicRegionRect,
    ): Bitmap = withContext(io) {
        val normalized = region.normalized()
        require(normalized.isMeaningful()) { "Selected region is too small for OCR." }
        openPageDecoder(entry, pageIndex)?.use { decoder ->
            val size = ocrCropSize(normalized, decoder.sourceWidth, decoder.sourceHeight, OCR_PAGE_MAX_EDGE_PX)
            decoder.decodeRegion(normalized, size.width, size.height)
        }?.let { return@withContext it }
        // Fallback for formats the region decoder cannot read (BMP).
        val pageBitmap = renderPageUntoned(entry, pageIndex, OCR_PAGE_MAX_EDGE_PX)
        var cropped: Bitmap? = null
        try {
            val left = (normalized.left * pageBitmap.width).toInt().coerceIn(0, pageBitmap.width - 1)
            val top = (normalized.top * pageBitmap.height).toInt().coerceIn(0, pageBitmap.height - 1)
            val right = (normalized.right * pageBitmap.width).toInt().coerceIn(left + 1, pageBitmap.width)
            val bottom = (normalized.bottom * pageBitmap.height).toInt().coerceIn(top + 1, pageBitmap.height)
            cropped = Bitmap.createBitmap(pageBitmap, left, top, right - left, bottom - top)
            cropped
        } finally {
            // Bitmap.createBitmap returns pageBitmap itself when cropping the full immutable bitmap.
            if (cropped !== pageBitmap) {
                pageBitmap.recycle()
            }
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

    suspend fun updateBookPageTone(comicId: String, tone: ComicPageTone?): ComicBookEntry? = withContext(io) {
        indexMutex.withLock {
            ensureLoadedLocked()
            var target: ComicBookEntry? = null
            val updated = _books.value.map { entry ->
                if (entry.id == comicId) entry.copy(pageTone = tone?.clamped()).also { target = it } else entry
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
            File(pageFilesRoot, comicId).deleteRecursively()
        }
    }

    /** `Comics/`, the library root (index, settings, one folder per book). Used by [ComicBackup]. */
    internal val libraryRoot: File get() = comicsRoot

    internal fun bookDirectory(id: String): File = bookDir(id)

    /**
     * Restore: adds [restored] books to the index, or updates the ones already there (same id),
     * newest first. The files must already be in place.
     */
    internal suspend fun mergeRestoredEntries(restored: List<ComicBookEntry>) = withContext(io) {
        if (restored.isEmpty()) return@withContext
        indexMutex.withLock {
            ensureLoadedLocked()
            val byId = restored.associateBy { it.id }
            val kept = _books.value.map { byId[it.id] ?: it }
            val added = restored.filter { entry -> _books.value.none { it.id == entry.id } }
            saveIndexLocked((kept + added).sortedByDescending { it.lastAccess })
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
        if (parsed == null) {
            // Preserve the corrupt index file as a backup before starting clean.
            runCatching {
                val backup = File(comicsRoot, "${indexFile.name}.corrupt")
                indexFile.copyTo(backup, overwrite = true)
            }
        }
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
            val scale = minOf(maxEdgePx.toFloat() / maxOf(srcW, srcH).toFloat(), 3.0f).coerceAtLeast(0.1f)
            val width = (srcW * scale).toInt().coerceAtLeast(1)
            val height = (srcH * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, Rect(0, 0, width, height), null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        }
    }

    /** Two passes over a fresh stream (bounds, then pixels), so the image is never held as bytes. */
    private fun decodeScaledBitmapStream(maxEdgePx: Int, open: () -> InputStream): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeForMaxEdge(bounds.outWidth, bounds.outHeight, maxEdgePx)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return open().use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun decodeScaledBitmapFile(file: File, maxEdgePx: Int, mutable: Boolean = false): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeForMaxEdge(bounds.outWidth, bounds.outHeight, maxEdgePx)
            inPreferredConfig = Bitmap.Config.RGB_565
            inMutable = mutable
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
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
        private const val PAGES_DIR_NAME = "pages"
        private const val SIDECAR_MOKURO_NAME = "sidecar.mokuro"
        private const val MAX_COVER_EDGE_PX = 512
        private const val DEFAULT_PAGE_MAX_EDGE_PX = 1800
        private const val OCR_PAGE_MAX_EDGE_PX = 2800
        private const val MAX_CACHED_PAGE_FILES = 8

        private val IMAGE_EXTENSIONS = ComicFolderImportPlanner.IMAGE_EXTENSIONS

        /** Largest power-of-two sample size that keeps the longest edge at or above [maxEdgePx]. */
        internal fun sampleSizeForMaxEdge(width: Int, height: Int, maxEdgePx: Int): Int {
            val longest = maxOf(width, height)
            var sampleSize = 1
            while (longest > 0 && maxEdgePx > 0 && longest / (sampleSize * 2) >= maxEdgePx) {
                sampleSize *= 2
            }
            return sampleSize
        }

        /** OCR crop size: the region at full source resolution, as if the page's long edge were at most [maxPageEdgePx]. */
        internal fun ocrCropSize(region: ComicRegionRect, sourceWidth: Int, sourceHeight: Int, maxPageEdgePx: Int): ComicTileSize {
            val scale = minOf(1f, maxPageEdgePx.toFloat() / maxOf(sourceWidth, sourceHeight).coerceAtLeast(1))
            return ComicTileSize(
                width = (region.width * sourceWidth * scale).roundToInt().coerceAtLeast(1),
                height = (region.height * sourceHeight * scale).roundToInt().coerceAtLeast(1),
            )
        }

        /** Opens a ZIP/CBZ archive, falling back to Shift_JIS for Japanese Windows archives without the UTF-8 flag. */
        internal fun openZipFile(file: File): ZipFile = try {
            ZipFile(file)
        } catch (error: IllegalArgumentException) {
            ZipFile(file, Charset.forName("Shift_JIS"))
        }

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

        internal fun sortedImageFolderFiles(pagesDir: File): List<File> =
            pagesDir.walkTopDown()
                .filter { it.isFile }
                .filter { file ->
                    val rel = file.relativeTo(pagesDir).path.replace('\\', '/')
                    val base = file.name
                    val ext = base.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
                    !rel.startsWith("__MACOSX/") && !base.startsWith(".") && ext in IMAGE_EXTENSIONS
                }
                .sortedWith { a, b ->
                    val relA = a.relativeTo(pagesDir).path.replace('\\', '/')
                    val relB = b.relativeTo(pagesDir).path.replace('\\', '/')
                    NaturalSortComparator.compare(relA, relB)
                }
                .toList()

        internal fun sanitizeRelativeImagePath(rawPath: String, fallbackIndex: Int): String {
            val segments = rawPath.replace('\\', '/')
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
            if (segments.isEmpty()) return "%05d.jpg".format(Locale.ROOT, fallbackIndex)
            return segments.joinToString("/")
        }

        internal fun deriveVolumeTitleFromImageNames(names: List<String>): String {
            val stems = names.map { it.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').trim() }
                .filter { it.isNotEmpty() }
            if (stems.isEmpty()) return "Image Volume"
            val first = stems.first()
            if (stems.size == 1) return first
            var prefix = first
            for (stem in stems.drop(1)) {
                var i = 0
                val limit = minOf(prefix.length, stem.length)
                while (i < limit && prefix[i] == stem[i]) i++
                prefix = prefix.substring(0, i)
                if (prefix.isEmpty()) break
            }
            val cleaned = prefix
                .trimEnd { it.isDigit() }
                .trimEnd('_', '-', ' ', '.')
                .trim()
            return if (cleaned.length >= 2) cleaned else "$first (${names.size} pages)"
        }
    }
}

/** Book title from an imported file name; drops the extension and shiori-mokuro's `.mokuro` tag. */
internal fun comicTitleFromFileName(displayName: String): String =
    displayName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .substringBeforeLast('.')
        .trim()
        .removeSuffix(".mokuro")
        .removeSuffix(".MOKURO")
        .trim()
        .ifBlank { "Untitled" }
