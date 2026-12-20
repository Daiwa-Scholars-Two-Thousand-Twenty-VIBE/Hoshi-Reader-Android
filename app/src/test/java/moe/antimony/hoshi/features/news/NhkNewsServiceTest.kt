package moe.antimony.hoshi.features.news

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NhkNewsServiceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val tokyo = ZoneId.of("Asia/Tokyo")
    private var now = Instant.parse("2026-12-20T20:30:00Z") // 05:30, Mon 21 Dec in Tokyo
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun fixture(name: String): String = checkNotNull(javaClass.getResource("/news/$name")).readText()

    /** Serves the saved fixtures with their dates moved so they are fresh at [now]. */
    private inner class FakeFeeds : NewsFeedSource {
        var failure: Exception? = null
        val requested = mutableListOf<String>()

        override suspend fun fetch(url: String): String {
            requested += url
            failure?.let { throw it }
            return when {
                url.endsWith("/cat5.xml") -> fixture("nhk-cat5.xml")
                url.endsWith("/cat1.xml") -> fixture("nhk-cat1.xml")
                else -> """<?xml version="1.0"?><rss version="2.0"><channel><title>empty</title></channel></rss>"""
            }
        }
    }

    private class FakeLibrary(private val epubDir: File) : NewsLibrary {
        /** folder → (bookId, epub file name) of books "in the library". */
        val books = linkedMapOf<String, Pair<String, String>>()
        val shelvesUsed = mutableListOf<String>()
        val deleted = mutableListOf<NewsIssueRecord>()
        val importedFiles = mutableListOf<File>()
        var nextId = 1

        override suspend fun importIssue(epub: File, shelf: String): ImportedNewsBook {
            shelvesUsed += shelf
            val title = ZipFile(epub).use { zip ->
                val opf = String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes())
                Regex("<dc:title>(.*?)</dc:title>").find(opf)!!.groupValues[1]
            }
            // Like Hoshi: one book per title; an existing book with that title is returned as is.
            books[title]?.let { (id, file) -> return ImportedNewsBook(id, title, file) }
            val kept = epubDir.resolve(epub.name).also { epub.copyTo(it, overwrite = true) }
            importedFiles += kept
            val id = "book-${nextId++}"
            books[title] = id to epub.name
            return ImportedNewsBook(id, title, epub.name)
        }

        override suspend fun presentBookIds(records: List<NewsIssueRecord>): Set<String> =
            records.filter { books[it.folder]?.first == it.bookId }.mapTo(mutableSetOf()) { it.bookId }

        /** Book ids "opened in the reader" just now. */
        val recentlyOpened = mutableSetOf<String>()

        override suspend fun deleteIssue(record: NewsIssueRecord, sparedIfOpenedWithin: Duration): NewsDeleteOutcome {
            if (books[record.folder]?.first != record.bookId) return NewsDeleteOutcome.AlreadyGone
            if (record.bookId in recentlyOpened) return NewsDeleteOutcome.RecentlyOpened
            books.remove(record.folder)
            deleted += record
            return NewsDeleteOutcome.Deleted
        }
    }

    private val feeds = FakeFeeds()
    private val library by lazy { FakeLibrary(tempFolder.newFolder("library")) }
    private val settings by lazy {
        NewsSettingsRepository(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { tempFolder.root.resolve("news.preferences_pb") }),
        )
    }
    private val workDir by lazy { tempFolder.root.resolve("work") }

    private fun service() = NhkNewsService(
        settings = settings,
        feeds = feeds,
        library = library,
        workDir = workDir,
        appScope = scope,
        io = Dispatchers.IO,
        clock = { now },
        zone = { tokyo },
    )

    private fun record(date: String, bookId: String, folder: String = "NHKニュース $date") =
        NewsIssueRecord(date = date, bookId = bookId, folder = folder, epub = "shiori-nhk-news-$date.epub")

    @Test
    fun buildsTodaysIssueAndImportsItOntoTheNewsShelf() = runBlocking {
        val result = service().refresh(NewsTrigger.Scheduled)

        assertTrue(result is NewsRefreshResult.Fetched)
        val record = (result as NewsRefreshResult.Fetched).record
        assertEquals("2026-12-21", record.date)
        assertEquals("shiori-nhk-news-2026-12-21.epub", record.epub)
        assertEquals("NHKニュース 12月21日（月）", record.folder)
        assertEquals(listOf(NEWS_SHELF), library.shelvesUsed)
        assertEquals(NhkNewsFeeds.sections.size, feeds.requested.size)
        // 6 経済 stories + 社会 without the shared 図書館 story and the video digest, all within 72 hours.
        val epub = library.importedFiles.single()
        ZipFile(epub).use { zip ->
            val economy = String(zip.getInputStream(zip.getEntry("OEBPS/section-1.xhtml")).readBytes())
            val society = String(zip.getInputStream(zip.getEntry("OEBPS/section-2.xhtml")).readBytes())
            assertTrue(economy.contains("新しい市立図書館が開館"))
            assertFalse(society.contains("新しい市立図書館が開館"))
            assertFalse(society.contains("【動画】"))
            assertEquals(null, zip.getEntry("OEBPS/section-3.xhtml"))
        }
        assertEquals(8, record.itemCount)
        val saved = settings.current()
        assertEquals(listOf(record), saved.issues)
        assertEquals(now.toEpochMilli(), saved.lastSuccessAt)
        assertEquals(null, saved.lastFailure)
        // The temporary EPUB is gone once the library has its copy.
        assertEquals(emptyList<String>(), workDir.list().orEmpty().toList())
    }

    @Test
    fun aSecondRefreshTheSameDayNeverMakesASecondCopy() = runBlocking {
        val service = service()
        service.refresh(NewsTrigger.Scheduled)
        now = now.plusSeconds(3 * 3600)

        assertEquals(NewsRefreshResult.Skipped(NewsSkipReason.AlreadyHaveToday), service.refresh(NewsTrigger.AppOpen))
        assertEquals(NewsRefreshResult.Skipped(NewsSkipReason.AlreadyHaveToday), service.refresh(NewsTrigger.Manual))
        assertEquals(1, library.importedFiles.size)
        assertEquals(1, settings.current().issues.size)
    }

    @Test
    fun keepsTheLastThreeIssuesAndDeletesOnlyTrackedBooks() = runBlocking {
        val tracked = listOf(
            record("2026-12-18", "old-1"),
            record("2026-12-19", "old-2"),
            record("2026-12-20", "old-3"),
        )
        tracked.forEach { library.books[it.folder] = it.bookId to it.epub }
        // A book of the reader's own that happens to sit where an old issue was: never touched.
        library.books["NHKニュース 2026-12-17"] = "readers-own-book" to "mine.epub"
        settings.update { it.copy(issues = tracked + record("2026-12-17", "gone-issue")) }

        val result = service().refresh(NewsTrigger.Scheduled)

        assertTrue(result is NewsRefreshResult.Fetched)
        assertEquals(setOf("2026-12-21", "2026-12-20", "2026-12-19"), settings.current().issues.map { it.date }.toSet())
        assertEquals(listOf("old-1"), library.deleted.map { it.bookId })
        assertTrue(library.books.containsKey("NHKニュース 2026-12-19"))
        assertEquals("readers-own-book", library.books["NHKニュース 2026-12-17"]?.first)
    }

    @Test
    fun anOldIssueOpenedRecentlyWaitsForALaterCleanup() = runBlocking {
        val tracked = listOf(record("2026-12-17", "old-1"), record("2026-12-18", "old-2"), record("2026-12-19", "old-3"), record("2026-12-20", "old-4"))
        tracked.forEach { library.books[it.folder] = it.bookId to it.epub }
        library.recentlyOpened += "old-1"
        settings.update { it.copy(issues = tracked) }

        service().refresh(NewsTrigger.AppOpen)

        assertEquals(listOf("old-2"), library.deleted.map { it.bookId })
        assertEquals(listOf("2026-12-17", "2026-12-19", "2026-12-20", "2026-12-21"), settings.current().issues.map { it.date }.sorted())
        // Next day the reader has moved on: both extra issues go.
        library.recentlyOpened.clear()
        now = now.plus(Duration.ofDays(1))
        service().refresh(NewsTrigger.Scheduled)
        assertEquals(listOf("old-2", "old-3", "old-1"), library.deleted.map { it.bookId })
        assertEquals(listOf("2026-12-20", "2026-12-21", "2026-12-22"), settings.current().issues.map { it.date }.sorted())
    }

    @Test
    fun offlineFetchKeepsEveryIssueAndRecordsTheFailureQuietly() = runBlocking {
        val tracked = (15..20).map { record("2026-12-$it", "issue-$it") }
        tracked.forEach { library.books[it.folder] = it.bookId to it.epub }
        settings.update { it.copy(issues = tracked) }
        feeds.failure = UnknownHostException("news.web.nhk")

        val result = service().refresh(NewsTrigger.AppOpen)

        assertEquals(NewsRefreshResult.Failed(NewsFailure.Offline), result)
        assertEquals(tracked, settings.current().issues)
        assertEquals(emptyList<NewsIssueRecord>(), library.deleted)
        assertEquals(6, library.books.size)
        assertEquals(NewsFailure.Offline, settings.current().lastFailure)
        assertEquals(now.toEpochMilli(), settings.current().lastFailedAutoAttemptAt)
        // Opening the app again right away does not queue another attempt.
        assertFalse(service().autoFetchNeeded(NewsTrigger.AppOpen))
        assertTrue(service().autoFetchNeeded(NewsTrigger.Scheduled))
    }

    @Test
    fun httpErrorsAreFeedFailuresNotOffline() = runBlocking {
        feeds.failure = NewsFeedHttpException(503)

        assertEquals(NewsRefreshResult.Failed(NewsFailure.Feed), service().refresh(NewsTrigger.Manual))
        assertEquals(0L, settings.current().lastFailedAutoAttemptAt)
    }

    @Test
    fun aBookOfTheReaderWithTheSameTitleIsNeverClaimed() = runBlocking {
        library.books["NHKニュース 12月21日（月）"] = "readers-book" to "my-own-copy.epub"

        val result = service().refresh(NewsTrigger.Manual)

        assertEquals(NewsRefreshResult.Failed(NewsFailure.TitleTaken), result)
        assertEquals(emptyList<NewsIssueRecord>(), settings.current().issues)
        assertEquals("readers-book", library.books["NHKニュース 12月21日（月）"]?.first)
    }

    @Test
    fun aDeletedIssueComesBackOnlyThroughTheManualAction() = runBlocking {
        val service = service()
        service.refresh(NewsTrigger.Scheduled)
        library.books.clear() // the reader deleted today's issue

        assertEquals(NewsRefreshResult.Skipped(NewsSkipReason.RemovedToday), service.refresh(NewsTrigger.AppOpen))
        assertFalse(service.autoFetchNeeded(NewsTrigger.AppOpen))
        val manual = service.refresh(NewsTrigger.Manual)

        assertTrue(manual is NewsRefreshResult.Fetched)
        assertEquals(1, settings.current().issues.size)
        assertEquals((manual as NewsRefreshResult.Fetched).record, settings.current().issues.single())
    }

    @Test
    fun turnedOffMeansNoFetch() = runBlocking {
        settings.update { it.copy(enabled = false) }

        assertEquals(NewsRefreshResult.Skipped(NewsSkipReason.Disabled), service().refresh(NewsTrigger.Scheduled))
        assertFalse(service().autoFetchNeeded(NewsTrigger.AppOpen))
        assertEquals(emptyList<String>(), feeds.requested)
    }

    @Test
    fun onlyNetworkAndFeedFailuresAreRetriedByTheWorker() {
        assertTrue(newsWorkerShouldRetry(NewsRefreshResult.Failed(NewsFailure.Offline), runAttemptCount = 0))
        assertTrue(newsWorkerShouldRetry(NewsRefreshResult.Failed(NewsFailure.Feed), runAttemptCount = 2))
        assertFalse(newsWorkerShouldRetry(NewsRefreshResult.Failed(NewsFailure.Offline), runAttemptCount = 3))
        assertFalse(newsWorkerShouldRetry(NewsRefreshResult.Failed(NewsFailure.TitleTaken), runAttemptCount = 0))
        assertFalse(newsWorkerShouldRetry(NewsRefreshResult.Skipped(NewsSkipReason.AlreadyHaveToday), runAttemptCount = 0))
        assertFalse(newsWorkerShouldRetry(NewsRefreshResult.Failed(NewsFailure.Library), runAttemptCount = 0))
        assertFalse(IOException() is NewsFeedHttpException)
    }
}
