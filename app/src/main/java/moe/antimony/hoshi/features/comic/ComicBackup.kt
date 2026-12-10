package moe.antimony.hoshi.features.comic

import java.io.File
import java.text.Normalizer
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.features.backup.remapBooksRestoreEntryName
import moe.antimony.hoshi.features.translation.TranslationSettings
import moe.antimony.hoshi.features.translation.TranslationSettingsRepository

/** Settings that ride along in a backup. Implementations must leave secrets out. */
internal interface ComicBackupSettings {
    /** JSON to store, or null when there is nothing worth saving. */
    suspend fun exportJson(): String?
    suspend fun restoreJson(raw: String)
}

/** Sentence-translation settings, without any API key; restoring keeps this device's keys. */
internal class TranslationSettingsBackup(private val repository: TranslationSettingsRepository) : ComicBackupSettings {
    override suspend fun exportJson(): String? {
        val settings = withoutApiKeys(repository.current())
        return if (settings == TranslationSettings()) null else backupJson.encodeToString(TranslationSettings.serializer(), settings)
    }

    override suspend fun restoreJson(raw: String) {
        val restored = backupJson.decodeFromString(TranslationSettings.serializer(), raw)
        repository.update { current -> restoreKeepingApiKeys(restored, current) }
    }

    companion object {
        fun withoutApiKeys(settings: TranslationSettings): TranslationSettings =
            settings.copy(encryptedApiKey = "", encryptedAnthropicApiKey = "", encryptedCustomApiKey = "")

        /** The backup's choices with this device's keys; the AI stays off when there is no key for it. */
        fun restoreKeepingApiKeys(restored: TranslationSettings, current: TranslationSettings): TranslationSettings {
            val merged = restored.copy(
                encryptedApiKey = current.encryptedApiKey,
                encryptedAnthropicApiKey = current.encryptedAnthropicApiKey,
                encryptedCustomApiKey = current.encryptedCustomApiKey,
            )
            return merged.copy(llmEnabled = restored.llmEnabled && merged.hasApiKey)
        }
    }
}

@Serializable
internal data class ComicBackupManifest(
    val version: Int = 1,
    val books: List<ComicBookEntry> = emptyList(),
    /** Bytes of each book's pages (the archive, the PDF or the image folder), to spot the same book. */
    val sizes: Map<String, Long> = emptyMap(),
)

/**
 * Manga and PDFs in Hoshi's Books backup. The whole comic library goes into one regular file at
 * the root of the `.hoshi` archive (marked with [EntryComment]), so an upstream Hoshi build still
 * restores the EPUBs and only leaves that file in `Books/`.
 *
 * Inside: the comic index, each book's folder (pages, cover, Mokuro file), the comic reading
 * statistics, the comic reader settings and the translation settings without API keys. Pages are
 * streamed, never held in memory, and images are stored without recompression.
 *
 * Restore merges by comic id and never adds a second copy of a book already on the shelf (same id,
 * or same title, format, page count and size): it keeps the local files, takes the newer reading
 * position and adds a missing Mokuro file.
 */
@Singleton
class ComicBackup internal constructor(
    private val io: CoroutineDispatcher,
    private val comics: ComicRepository,
    private val readerSettings: ComicReaderSettingsStore,
    private val statistics: ComicStatisticsStore,
    private val translation: ComicBackupSettings?,
) {
    @Inject internal constructor(
        @IoDispatcher io: CoroutineDispatcher,
        comics: ComicRepository,
        readerSettings: ComicReaderSettingsStore,
        statistics: ComicStatisticsStore,
        translation: TranslationSettingsRepository,
    ) : this(io, comics, readerSettings, statistics, TranslationSettingsBackup(translation))

    /** Writes the comic library into [zip] as one entry; writes nothing when there is nothing to save. */
    suspend fun exportInto(zip: ZipOutputStream, booksRoot: File) = withContext(io) {
        val books = comics.loadBooks()
        val statDirs = statistics.root.listFiles().orEmpty()
            .filter { it.isDirectory && ComicStatisticsStore.isValidId(it.name) }
            .sortedBy { it.name }
        val readerJson = readerSettings.rawJson()
        val translationJson = translation?.let { runCatching { it.exportJson() }.getOrNull() }
        if (books.isEmpty() && statDirs.isEmpty() && readerJson == null && translationJson == null) return@withContext

        val name = generateSequence(EntryName) { "shiori_comics-${UUID.randomUUID()}.zip" }
            .first { !booksRoot.resolve(it).exists() }
        zip.setLevel(Deflater.NO_COMPRESSION)
        zip.putNextEntry(ZipEntry(name).apply { comment = EntryComment })
        val inner = ZipOutputStream(zip)
        val manifest = ComicBackupManifest(
            books = books,
            sizes = books.mapNotNull { book -> contentSize(book)?.let { book.id to it } }.toMap(),
        )
        inner.writeText(ManifestPath, backupJson.encodeToString(ComicBackupManifest.serializer(), manifest))
        readerJson?.let { inner.writeText(ReaderSettingsPath, it) }
        translationJson?.let { inner.writeText(TranslationSettingsPath, it) }
        for (book in books) {
            val dir = comics.bookDirectory(book.id)
            if (dir.isDirectory) inner.writeFolder(dir, "$BooksPrefix${book.id}/")
        }
        for (dir in statDirs) inner.writeFolder(dir, "$StatisticsPrefix${dir.name}/")
        // finish() ends the inner archive without closing the outer stream.
        inner.finish()
        zip.closeEntry()
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
    }

    /**
     * Finds the comic entry in a Books backup [archive] that upstream has unpacked into
     * [restoredBooksRoot], merges it into the library and removes the file from the books folder.
     */
    suspend fun restoreFrom(archive: File, restoredBooksRoot: File) = withContext(io) {
        val name = ZipFile(archive).use { zip ->
            zip.entries().asSequence().firstOrNull { !it.isDirectory && it.comment == EntryComment }?.name
        } ?: return@withContext
        val nested = restoredBooksRoot.resolve(remapBooksRestoreEntryName(name))
        try {
            if (nested.isFile) restoreLibrary(nested)
        } finally {
            nested.delete()
        }
    }

    internal suspend fun restoreLibrary(file: File) = withContext(io) {
        ZipFile(file).use { zip ->
            val manifest = zip.text(ManifestPath)
                ?.let { backupJson.decodeFromString(ComicBackupManifest.serializer(), it) }
                ?: return@use
            val idMap = restoreBooks(zip, manifest)
            restoreStatistics(zip, idMap)
            zip.text(ReaderSettingsPath)?.let { runCatching { readerSettings.restoreJson(it) } }
            zip.text(TranslationSettingsPath)?.let { raw -> translation?.let { runCatching { it.restoreJson(raw) } } }
            statistics.notifyChanged()
        }
    }

    /** Returns backup comic id to library comic id, for the books now on the shelf. */
    private suspend fun restoreBooks(zip: ZipFile, manifest: ComicBackupManifest): Map<String, String> {
        val local = comics.loadBooks()
        val localSizes = local.associate { it.id to contentSize(it) }
        val idMap = mutableMapOf<String, String>()
        val changed = mutableListOf<ComicBookEntry>()
        val claimed = mutableSetOf<String>()
        for (raw in manifest.books) {
            currentCoroutineContext().ensureActive()
            val backup = raw.sanitized() ?: continue
            if (backup.id in idMap) continue
            val twin = local.firstOrNull { it.id == backup.id }
                ?: local.firstOrNull { it.id !in claimed && isSameBook(it, localSizes[it.id], backup, manifest.sizes[backup.id]) }
            try {
                if (twin != null) {
                    claimed += twin.id
                    idMap[backup.id] = twin.id
                    val merged = mergeInto(zip, twin, backup)
                    if (merged != twin) changed += merged
                } else {
                    installBook(zip, backup)?.let { installed ->
                        idMap[backup.id] = installed.id
                        changed += installed
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // One broken book should not stop the rest of the restore.
            }
        }
        comics.mergeRestoredEntries(changed)
        return idMap
    }

    /** The local copy, with the newer reading position and a Mokuro file if only the backup had one. */
    private fun mergeInto(zip: ZipFile, local: ComicBookEntry, backup: ComicBookEntry): ComicBookEntry {
        var merged = local
        if (backup.lastAccess > local.lastAccess) {
            merged = merged.copy(
                currentPage = backup.currentPage.coerceIn(0, (local.pageCount - 1).coerceAtLeast(0)),
                lastAccess = backup.lastAccess,
                readingDirection = backup.readingDirection,
                fitMode = backup.fitMode,
                pageTone = backup.pageTone,
            )
        }
        val mokuroName = backup.mokuroFileName
        if (!local.hasMokuro && mokuroName != null) {
            val source = zip.getEntry("$BooksPrefix${backup.id}/$mokuroName")
            if (source != null && !source.isDirectory) {
                val dir = comics.bookDirectory(local.id).apply { mkdirs() }
                zip.getInputStream(source).use { input -> File(dir, mokuroName).outputStream().use { input.copyTo(it) } }
                merged = merged.copy(mokuroFileName = mokuroName)
            }
        }
        return merged
    }

    /** Unpacks a book that is not on the shelf yet; null when the backup has no pages for it. */
    private suspend fun installBook(zip: ZipFile, backup: ComicBookEntry): ComicBookEntry? {
        val prefix = "$BooksPrefix${backup.id}/"
        val entries = zip.entries().asSequence().filter { it.name.startsWith(prefix) && it.name.length > prefix.length }.toList()
        if (entries.isEmpty()) return null
        val root = comics.libraryRoot.apply { mkdirs() }
        val temp = File(root, ".restore-${UUID.randomUUID()}")
        try {
            val canonicalTemp = temp.apply { mkdirs() }.canonicalFile
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                val target = safeChild(canonicalTemp, entry.name.removePrefix(prefix)) ?: continue
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
                }
            }
            val main = File(temp, backup.fileName)
            val complete = when (backup.format) {
                ComicFormat.ImageFolder -> main.isDirectory && main.walkTopDown().any { it.isFile }
                ComicFormat.Cbz, ComicFormat.Pdf -> main.isFile && main.length() > 0
            }
            if (!complete) return null
            val installed = backup.copy(
                coverFileName = backup.coverFileName?.takeIf { File(temp, it).isFile },
                mokuroFileName = backup.mokuroFileName?.takeIf { File(temp, it).isFile },
            )
            val destination = comics.bookDirectory(backup.id)
            // A folder with this id but no index entry is left over from an earlier failure.
            destination.deleteRecursively()
            check(temp.renameTo(destination)) { "Could not move the restored book into place." }
            return installed
        } finally {
            temp.deleteRecursively()
        }
    }

    private suspend fun restoreStatistics(zip: ZipFile, idMap: Map<String, String>) {
        val ids = zip.entries().asSequence()
            .map { it.name }
            .filter { it.startsWith(StatisticsPrefix) }
            .mapNotNull { it.removePrefix(StatisticsPrefix).substringBefore('/', "").takeIf(ComicStatisticsStore::isValidId) }
            .toSortedSet()
        val tempCover = File(comics.libraryRoot.apply { mkdirs() }, ".restore-cover-${UUID.randomUUID()}.jpg")
        try {
            for (backupId in ids) {
                currentCoroutineContext().ensureActive()
                val dir = "$StatisticsPrefix$backupId/"
                val sessions = zip.text(dir + ComicStatisticsStore.SESSIONS_FILE)
                    ?.let { runCatching { statistics.parseSessions(it) }.getOrNull() }
                    ?: continue
                val title = zip.text(dir + ComicStatisticsStore.INFO_FILE)
                    ?.let { runCatching { (backupJson.parseToJsonElement(it) as? JsonObject)?.get("title") as? JsonPrimitive }.getOrNull()?.content }
                    .orEmpty()
                tempCover.delete()
                val cover = zip.getEntry(dir + ComicStatisticsStore.COVER_FILE)?.takeIf { !it.isDirectory }?.let { entry ->
                    zip.getInputStream(entry).use { input -> tempCover.outputStream().use { input.copyTo(it) } }
                    tempCover
                }
                val targetId = idMap[backupId] ?: backupId
                statistics.mergeSessions(targetId, title, sessions, cover)
            }
        } finally {
            tempCover.delete()
        }
    }

    private fun contentSize(book: ComicBookEntry): Long? {
        val main = File(comics.bookDirectory(book.id), book.fileName)
        return when {
            main.isFile -> main.length()
            main.isDirectory -> main.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            else -> null
        }
    }

    companion object {
        /** Marks the comic library entry in a Books backup, like upstream's series file. */
        const val EntryComment = "moe.antimony.hoshi.shiori.comics.v1"
        internal const val EntryName = "shiori_comics.zip"
        internal const val ManifestPath = "manifest.json"
        internal const val ReaderSettingsPath = "settings/comic_reader_settings.json"
        internal const val TranslationSettingsPath = "settings/translation.json"
        internal const val BooksPrefix = "books/"
        internal const val StatisticsPrefix = "statistics/"

        /** For upstream's file-only constructors (tests and tools): no translation settings. */
        fun standalone(filesDir: File, io: CoroutineDispatcher): ComicBackup = ComicBackup(
            io = io,
            comics = ComicRepository(filesDir, io),
            readerSettings = ComicReaderSettingsStore(filesDir, io),
            statistics = ComicStatisticsStore(filesDir, io) { 0 },
            translation = null,
        )

        /** Same book: same format, page count and size, and the same title. */
        internal fun isSameBook(local: ComicBookEntry, localSize: Long?, backup: ComicBookEntry, backupSize: Long?): Boolean =
            local.format == backup.format &&
                local.pageCount == backup.pageCount &&
                localSize != null && localSize == backupSize &&
                normalizedTitle(local.title) == normalizedTitle(backup.title)

        private fun normalizedTitle(title: String): String = Normalizer.normalize(title.trim(), Normalizer.Form.NFKC)

        /** The manifest entry with only safe ids and file names, or null to skip it. */
        internal fun ComicBookEntry.sanitized(): ComicBookEntry? {
            if (!ComicStatisticsStore.isValidId(id) || pageCount <= 0 || !isSafeName(fileName)) return null
            return copy(
                coverFileName = coverFileName?.takeIf(::isSafeName),
                mokuroFileName = mokuroFileName?.takeIf { isSafeName(it) && it.endsWith(".mokuro") && it != fileName },
                currentPage = currentPage.coerceIn(0, pageCount - 1),
            )
        }

        private fun isSafeName(name: String): Boolean =
            name.isNotBlank() && name != "." && name != ".." && name.length <= 128 && '/' !in name && '\\' !in name && '\u0000' !in name

        internal fun safeChild(root: File, relativePath: String): File? {
            val segments = relativePath.removeSuffix("/").split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." || '\\' in it || '\u0000' in it }) return null
            val target = File(root, segments.joinToString(File.separator)).canonicalFile
            return target.takeIf { it.path.startsWith(root.path + File.separator) }
        }
    }
}

private val backupJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Text files go in compressed; pages and archives are already compressed, so they are stored as is. */
private fun isCompressible(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".json") || lower.endsWith(".mokuro") || lower.endsWith(".txt")
}

private fun ZipOutputStream.writeText(path: String, text: String) {
    setLevel(Deflater.DEFAULT_COMPRESSION)
    putNextEntry(ZipEntry(path))
    write(text.toByteArray(Charsets.UTF_8))
    closeEntry()
}

private suspend fun ZipOutputStream.writeFolder(root: File, prefix: String) {
    root.walkTopDown()
        .filter { it.isFile && !it.name.endsWith(".tmp") }
        .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        .forEach { file ->
            currentCoroutineContext().ensureActive()
            setLevel(if (isCompressible(file.name)) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION)
            putNextEntry(ZipEntry(prefix + file.relativeTo(root).invariantSeparatorsPath))
            file.inputStream().use { it.copyTo(this, 64 * 1024) }
            closeEntry()
        }
}

private fun ZipFile.text(path: String): String? =
    getEntry(path)?.takeIf { !it.isDirectory }?.let { entry -> getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) } }
