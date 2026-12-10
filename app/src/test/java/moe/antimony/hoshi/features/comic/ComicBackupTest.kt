package moe.antimony.hoshi.features.comic

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import moe.antimony.hoshi.epub.ReadingSession
import moe.antimony.hoshi.features.backup.HoshiBackupRepository
import moe.antimony.hoshi.features.sync.Timestamped
import moe.antimony.hoshi.features.translation.LlmProvider
import moe.antimony.hoshi.features.translation.TranslationSettingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicBackupTest {
    private val io = Dispatchers.IO
    private val dirs = mutableListOf<File>()
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        dirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(name: String): File = Files.createTempDirectory(name).toFile().also { dirs += it }

    private val cbzId = "11111111-1111-1111-1111-111111111111"
    private val folderId = "22222222-2222-2222-2222-222222222222"
    private val deletedId = "33333333-3333-3333-3333-333333333333"
    private val noon = 1_765_000_000_000L

    private val cbz = ComicBookEntry(
        id = cbzId,
        title = "ワンピース 1巻",
        format = ComicFormat.Cbz,
        fileName = "book.cbz",
        coverFileName = "cover.jpg",
        mokuroFileName = "sidecar.mokuro",
        pageCount = 3,
        currentPage = 1,
        lastAccess = 2_000L,
    )
    private val folder = ComicBookEntry(
        id = folderId,
        title = "Yotsuba 2",
        format = ComicFormat.ImageFolder,
        fileName = "pages",
        pageCount = 2,
        currentPage = 0,
        lastAccess = 1_000L,
    )

    /** A library with a CBZ (cover, Mokuro), an image folder, stats (one for a deleted book) and settings. */
    private suspend fun seedLibrary(filesDir: File): ComicRepository {
        val repository = ComicRepository(filesDir, io)
        File(repository.bookDirectory(cbzId), "book.cbz").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(4096) { it.toByte() }) }
        File(repository.bookDirectory(cbzId), "cover.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(repository.bookDirectory(cbzId), "sidecar.mokuro").writeText("""{"pages":[]}""")
        File(repository.bookDirectory(folderId), "pages/001.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(100)) }
        File(repository.bookDirectory(folderId), "pages/002.jpg").writeBytes(ByteArray(200))
        repository.mergeRestoredEntries(listOf(cbz, folder))

        val stats = ComicStatisticsStore(filesDir, io) { 0 }
        val cover = File(filesDir, "stat-cover.jpg").apply { writeBytes(byteArrayOf(9)) }
        stats.mergeSessions(cbzId, cbz.title, mapOf("s1" to Timestamped<ReadingSession?>(noon, ReadingSession(noon, noon + 60_000, 120, 60.0))), cover)
        stats.mergeSessions(deletedId, "Gone", mapOf("s2" to Timestamped<ReadingSession?>(noon, ReadingSession(noon, noon + 30_000, 50, 30.0))))
        ComicReaderSettingsStore(filesDir, io).update { it.copy(twoPageSpreads = false, einkFullRefreshEvery = 12) }
        return repository
    }

    private suspend fun backupBytes(filesDir: File): ByteArray =
        ByteArrayOutputStream().also { HoshiBackupRepository(filesDir).exportBooks(it) }.toByteArray()

    private suspend fun restore(filesDir: File, backup: ByteArray) =
        HoshiBackupRepository(filesDir).restoreBooks(ByteArrayInputStream(backup))

    @Test
    fun booksBackupRoundTripsTheMangaLibrary() = runBlocking {
        val source = tempDir("comic-backup-source")
        val target = tempDir("comic-backup-target")
        seedLibrary(source)

        restore(target, backupBytes(source))

        val restored = ComicRepository(target, io)
        assertEquals(listOf(cbz, folder), restored.loadBooks())
        assertEquals(4096L, File(restored.bookDirectory(cbzId), "book.cbz").length())
        assertEquals("""{"pages":[]}""", File(restored.bookDirectory(cbzId), "sidecar.mokuro").readText())
        assertTrue(File(restored.bookDirectory(cbzId), "cover.jpg").isFile)
        assertEquals(200L, File(restored.bookDirectory(folderId), "pages/002.jpg").length())

        val stats = ComicStatisticsStore(target, io) { 0 }.loadAll().associateBy { it.comicId }
        assertEquals(setOf(cbzId, deletedId), stats.keys)
        assertEquals(120, stats.getValue(cbzId).sessions.getValue("s1").value!!.charactersRead)
        assertNotNull(stats.getValue(cbzId).coverPath)
        assertEquals("Gone", stats.getValue(deletedId).title)

        val settings = ComicReaderSettingsStore(target, io).load()
        assertFalse(settings.twoPageSpreads)
        assertEquals(12, settings.einkFullRefreshEvery)

        // The comic file is consumed, not left among the EPUB folders.
        assertEquals(emptyList<String>(), File(target, "Books").list().orEmpty().toList())
    }

    @Test
    fun restoringTwiceOrOntoACopyAddsNoDuplicates() = runBlocking {
        val source = tempDir("comic-dupe-source")
        seedLibrary(source)
        val backup = backupBytes(source)

        val sameDevice = tempDir("comic-dupe-same")
        restore(sameDevice, backup)
        restore(sameDevice, backup)
        assertEquals(2, ComicRepository(sameDevice, io).loadBooks().size)
        val stats = ComicStatisticsStore(sameDevice, io) { 0 }.loadAll()
        assertEquals(2, stats.size)
        assertEquals(1, stats.first { it.comicId == cbzId }.sessions.size)

        // Another device imported the same CBZ itself (other id, older position, no Mokuro).
        val other = tempDir("comic-dupe-other")
        val localId = "44444444-4444-4444-4444-444444444444"
        val repository = ComicRepository(other, io)
        File(repository.bookDirectory(localId), "book.cbz").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(4096) { it.toByte() }) }
        repository.mergeRestoredEntries(listOf(cbz.copy(id = localId, mokuroFileName = null, coverFileName = null, currentPage = 0, lastAccess = 500L)))

        restore(other, backup)

        val books = ComicRepository(other, io).loadBooks()
        assertEquals(2, books.size)
        val merged = books.first { it.format == ComicFormat.Cbz }
        assertEquals(localId, merged.id)
        assertEquals(1, merged.currentPage)
        assertEquals(2_000L, merged.lastAccess)
        assertEquals("sidecar.mokuro", merged.mokuroFileName)
        assertTrue(File(repository.bookDirectory(localId), "sidecar.mokuro").isFile)
        assertFalse(repository.bookDirectory(cbzId).exists())
        // Its reading time follows it to the local copy.
        val otherStats = ComicStatisticsStore(other, io) { 0 }.loadAll().map { it.comicId }.toSet()
        assertEquals(setOf(localId, deletedId), otherStats)
    }

    @Test
    fun newerLocalPositionWins() = runBlocking {
        val source = tempDir("comic-position-source")
        seedLibrary(source)
        val backup = backupBytes(source)
        val target = tempDir("comic-position-target")
        restore(target, backup)
        ComicRepository(target, io).mergeRestoredEntries(listOf(cbz.copy(currentPage = 2, lastAccess = 9_000L)))

        restore(target, backup)

        val book = ComicRepository(target, io).getBook(cbzId)!!
        assertEquals(2, book.currentPage)
        assertEquals(9_000L, book.lastAccess)
    }

    @Test
    fun emptyLibraryLeavesTheBackupAsUpstreamWritesIt() = runBlocking {
        val empty = tempDir("comic-backup-empty")
        val entries = ZipInputStream(ByteArrayInputStream(backupBytes(empty))).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name }.toList()
        }
        assertEquals(emptyList<String>(), entries)
    }

    @Test
    fun upstreamSeesOneRegularFileAtTheRoot() = runBlocking {
        val source = tempDir("comic-upstream-source")
        seedLibrary(source)
        val archive = File(source, "backup.hoshi").apply { writeBytes(backupBytes(source)) }
        ZipFile(archive).use { zip ->
            val entries = zip.entries().toList()
            assertEquals(1, entries.size)
            val entry = entries.single()
            assertEquals(ComicBackup.EntryName, entry.name)
            assertEquals(ComicBackup.EntryComment, entry.comment)
            assertFalse(entry.isDirectory)
        }
    }

    @Test
    fun translationSettingsTravelWithoutApiKeys() = runBlocking {
        val source = tempDir("comic-translation-source")
        val sourceTranslation = translationRepository(source)
        sourceTranslation.update {
            it.copy(
                llmEnabled = true,
                llmProvider = LlmProvider.OpenRouter,
                encryptedApiKey = "SECRET-OPENROUTER",
                encryptedAnthropicApiKey = "SECRET-ANTHROPIC",
                tryFirst = true,
                targetLanguageCode = "de",
            )
        }
        val sourceBackup = comicBackup(source, sourceTranslation)
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { sourceBackup.exportInto(it, File(source, "Books")) }
        }.toByteArray()
        val stored = nestedTexts(bytes)
        assertTrue(stored.getValue(ComicBackup.TranslationSettingsPath).contains("\"tryFirst\":true"))
        assertFalse(stored.values.any { it.contains("SECRET") })

        // A device with its own OpenRouter key keeps it and keeps the AI on.
        val withKey = tempDir("comic-translation-with-key")
        val withKeyTranslation = translationRepository(withKey)
        withKeyTranslation.update { it.copy(encryptedApiKey = "MINE") }
        restoreNested(withKey, bytes, comicBackup(withKey, withKeyTranslation))
        val kept = withKeyTranslation.current()
        assertEquals("MINE", kept.encryptedApiKey)
        assertEquals("", kept.encryptedAnthropicApiKey)
        assertTrue(kept.tryFirst)
        assertEquals("de", kept.targetLanguageCode)
        assertEquals(LlmProvider.OpenRouter, kept.llmProvider)
        assertTrue(kept.llmEnabled)

        // A device without a key gets the settings, with the AI off until a key is added.
        val noKey = tempDir("comic-translation-no-key")
        val noKeyTranslation = translationRepository(noKey)
        restoreNested(noKey, bytes, comicBackup(noKey, noKeyTranslation))
        val fresh = noKeyTranslation.current()
        assertTrue(fresh.tryFirst)
        assertFalse(fresh.llmEnabled)
        assertEquals("", fresh.encryptedApiKey)
    }

    @Test
    fun unsafeManifestAndEntryNamesAreSkipped() = runBlocking {
        val target = tempDir("comic-unsafe")
        val nested = File(target, "nested.zip")
        ZipOutputStream(nested.outputStream()).use { zip ->
            val manifest = """{"books":[
                {"id":"../escape","title":"x","format":"Cbz","fileName":"book.cbz","pageCount":1},
                {"id":"$cbzId","title":"x","format":"Cbz","fileName":"../book.cbz","pageCount":1},
                {"id":"$folderId","title":"y","format":"Cbz","fileName":"book.cbz","pageCount":1}
            ]}"""
            zip.putNextEntry(ZipEntry(ComicBackup.ManifestPath)); zip.write(manifest.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("books/$folderId/../../../evil.txt")); zip.write(byteArrayOf(1)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("books/$folderId/book.cbz")); zip.write(ByteArray(10)); zip.closeEntry()
        }
        ComicBackup.standalone(target, io).restoreLibrary(nested)

        assertEquals(listOf(folderId), ComicRepository(target, io).loadBooks().map { it.id })
        assertFalse(File(target, "evil.txt").exists())
        assertFalse(File(target, "Comics/evil.txt").exists())
        assertNull(File(target, "Comics").list()?.firstOrNull { it.startsWith(".restore") })
    }

    @Test
    fun sameBookNeedsMatchingSizeTitleAndPages() {
        assertTrue(ComicBackup.isSameBook(cbz, 10, cbz.copy(id = "other", title = " ワンピース 1巻 "), 10))
        assertFalse(ComicBackup.isSameBook(cbz, 10, cbz.copy(id = "other"), 11))
        assertFalse(ComicBackup.isSameBook(cbz, null, cbz.copy(id = "other"), 10))
        assertFalse(ComicBackup.isSameBook(cbz, 10, cbz.copy(id = "other", pageCount = 4), 10))
        assertFalse(ComicBackup.isSameBook(cbz, 10, cbz.copy(id = "other", title = "ワンピース 2巻"), 10))
    }

    private fun translationRepository(dir: File): TranslationSettingsRepository {
        val scope = CoroutineScope(Dispatchers.IO + Job()).also { scopes += it }
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "translation.preferences_pb") })
        return TranslationSettingsRepository(store, cipher = null)
    }

    private fun comicBackup(dir: File, translation: TranslationSettingsRepository) = ComicBackup(
        io = io,
        comics = ComicRepository(dir, io),
        readerSettings = ComicReaderSettingsStore(dir, io),
        statistics = ComicStatisticsStore(dir, io) { 0 },
        translation = TranslationSettingsBackup(translation),
    )

    /** Every entry of the comic file inside an outer backup, as text. */
    private fun nestedTexts(outerBytes: ByteArray): Map<String, String> {
        val nested = ZipInputStream(ByteArrayInputStream(outerBytes)).use { outer ->
            generateSequence { outer.nextEntry }.first { it.comment == null || it.name == ComicBackup.EntryName }
            outer.readBytes()
        }
        return ZipInputStream(ByteArrayInputStream(nested)).use { inner ->
            generateSequence { inner.nextEntry }.associate { it.name to inner.readBytes().toString(Charsets.UTF_8) }
        }
    }

    private suspend fun restoreNested(dir: File, outerBytes: ByteArray, backup: ComicBackup) {
        val archive = File(dir, "outer.zip").apply { writeBytes(outerBytes) }
        val books = File(dir, "books-temp").apply { mkdirs() }
        ZipFile(archive).use { zip ->
            val entry = zip.entries().toList().single()
            zip.getInputStream(entry).use { input -> File(books, entry.name).outputStream().use { input.copyTo(it) } }
        }
        backup.restoreFrom(archive, books)
        assertEquals(emptyList<String>(), books.list().orEmpty().toList())
    }
}
