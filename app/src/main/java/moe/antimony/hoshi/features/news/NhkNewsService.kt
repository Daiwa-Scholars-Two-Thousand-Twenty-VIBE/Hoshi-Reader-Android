package moe.antimony.hoshi.features.news

import android.net.Uri
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.R
import moe.antimony.hoshi.di.ApplicationScope
import moe.antimony.hoshi.di.CacheDir
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.epub.BookEntry
import moe.antimony.hoshi.epub.BookRepository
import moe.antimony.hoshi.features.bookshelf.BookshelfRepository
import moe.antimony.hoshi.ui.ErrorDiagnosticEvents
import moe.antimony.hoshi.ui.UiText
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The shelf daily issues go on. */
internal const val NEWS_SHELF = "ニュース"

/** Reads one feed. */
internal fun interface NewsFeedSource {
    /** The feed text. Throws [IOException] when the network fails, [NewsFeedHttpException] on an HTTP error. */
    suspend fun fetch(url: String): String
}

internal class NewsFeedHttpException(val code: Int) : IOException("HTTP $code")

/** What the import owner reports for an imported issue. */
internal data class ImportedNewsBook(val bookId: String, val folder: String, val epub: String?)

/** The library operations the feature needs, all through Hoshi's own book owners. */
internal interface NewsLibrary {
    /** Imports [epub] onto [shelf] (created when missing) and reports the resulting library book. */
    suspend fun importIssue(epub: File, shelf: String): ImportedNewsBook

    /** Ids of the recorded issues whose book is still in the library under the same folder. */
    suspend fun presentBookIds(records: List<NewsIssueRecord>): Set<String>

    /**
     * Deletes the recorded issue if its folder still holds that book, unless it was opened within
     * [sparedIfOpenedWithin] (it may be open in the reader right now; a later run removes it).
     */
    suspend fun deleteIssue(record: NewsIssueRecord, sparedIfOpenedWithin: Duration): NewsDeleteOutcome
}

internal enum class NewsDeleteOutcome { Deleted, AlreadyGone, RecentlyOpened }

internal sealed interface NewsRefreshResult {
    data class Fetched(val record: NewsIssueRecord) : NewsRefreshResult
    data class Skipped(val reason: NewsSkipReason) : NewsRefreshResult
    data class Failed(val failure: NewsFailure) : NewsRefreshResult
}

internal class NewsFetchException(val failure: NewsFailure, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Builds today's NHK issue and keeps the last [NewsIssuePlanner.KEPT_ISSUES]. Runs one refresh at a
 * time. A failed or offline refresh never deletes anything and never shows a dialog; the outcome is
 * kept in [NewsSettings] for the settings screen.
 */
@Singleton
internal class NhkNewsService internal constructor(
    private val settings: NewsSettingsRepository,
    private val feeds: NewsFeedSource,
    private val library: NewsLibrary,
    private val workDir: File,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Instant,
    private val zone: () -> ZoneId,
    private val sections: List<NhkNewsSection> = NhkNewsFeeds.sections,
) {
    @Inject
    constructor(
        settings: NewsSettingsRepository,
        library: BookshelfNewsLibrary,
        @CacheDir cacheDir: File,
        @ApplicationScope appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        settings,
        OkHttpNewsFeedSource(),
        library,
        File(cacheDir, "shiori-news"),
        appScope,
        io,
        Instant::now,
        ZoneId::systemDefault,
    )

    private val mutex = Mutex()
    private val mutableRunning = MutableStateFlow(false)
    val running: StateFlow<Boolean> = mutableRunning.asStateFlow()
    private val mutableLastManualResult = MutableStateFlow<NewsRefreshResult?>(null)

    /** Outcome of the last "Get today's news" tap, for the settings screen. */
    val lastManualResult: StateFlow<NewsRefreshResult?> = mutableLastManualResult.asStateFlow()

    /** Starts a manual refresh in the application scope, so leaving the screen does not cut an import short. */
    fun requestManualRefresh() {
        mutableLastManualResult.value = null
        appScope.launch {
            mutableLastManualResult.value = refresh(NewsTrigger.Manual)
        }
    }

    suspend fun refresh(trigger: NewsTrigger): NewsRefreshResult = mutex.withLock {
        mutableRunning.value = true
        try {
            // Parsing, EPUB writing and library work stay off the main thread (the application scope is main).
            withContext(io) { refreshLocked(trigger) }
        } finally {
            mutableRunning.value = false
        }
    }

    /** Whether an automatic trigger would fetch right now (used before queueing work). */
    suspend fun autoFetchNeeded(trigger: NewsTrigger): Boolean = withContext(io) {
        val current = settings.current()
        val now = clock()
        val today = NewsIssuePlanner.issueDate(now, zone())
        if (!current.enabled) return@withContext false
        val decision = NewsIssuePlanner.decide(
            trigger = trigger,
            enabled = true,
            today = today,
            issues = current.issues,
            presentBookIds = library.presentBookIds(current.issues.filter { it.date == today.toString() }),
            lastFailedAutoAttemptAt = current.lastFailedAutoAttemptAt.takeIf { it > 0 }?.let(Instant::ofEpochMilli),
            now = now,
        )
        decision == NewsFetchDecision.Fetch
    }

    private suspend fun refreshLocked(trigger: NewsTrigger): NewsRefreshResult {
        val current = settings.current()
        val now = clock()
        val zone = zone()
        val today = NewsIssuePlanner.issueDate(now, zone)
        val decision = NewsIssuePlanner.decide(
            trigger = trigger,
            enabled = current.enabled,
            today = today,
            issues = current.issues,
            presentBookIds = library.presentBookIds(current.issues.filter { it.date == today.toString() }),
            // The app-open pause after a failure applies when queueing work, not to the queued run or its retries.
            lastFailedAutoAttemptAt = null,
            now = now,
        )
        if (decision is NewsFetchDecision.Skip) return NewsRefreshResult.Skipped(decision.reason)

        return try {
            val record = buildAndImport(today, now, zone)
            val saved = settings.update { state ->
                state.copy(
                    issues = state.issues.filterNot { it.date == record.date } + record,
                    lastSuccessAt = now.toEpochMilli(),
                    lastFailedAutoAttemptAt = 0,
                    lastFailure = null,
                    lastError = "",
                )
            }
            removeOldIssues(saved.issues)
            NewsRefreshResult.Fetched(record)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = (error as? NewsFetchException)?.failure ?: NewsFailure.Library
            val automatic = trigger != NewsTrigger.Manual
            // Being offline on an automatic run is expected (the commute); everything else is kept for diagnostics.
            if (!(automatic && failure == NewsFailure.Offline)) {
                ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.news_fetch_failed), error)
            }
            settings.update { state ->
                state.copy(
                    lastFailure = failure,
                    lastError = error.message.orEmpty(),
                    lastFailedAutoAttemptAt = if (automatic) now.toEpochMilli() else state.lastFailedAutoAttemptAt,
                )
            }
            NewsRefreshResult.Failed(failure)
        }
    }

    private suspend fun buildAndImport(date: LocalDate, now: Instant, zone: ZoneId): NewsIssueRecord {
        val fetched = fetchFeeds()
        val selected = NewsIssuePlanner.selectItems(fetched, now)
        if (selected.isEmpty()) throw NewsFetchException(NewsFailure.NoStories, "NHK's feeds had no recent stories")
        val issue = NewsIssue(date = date, generatedAt = now, zone = zone, sections = selected)
        val fileName = NewsIssuePlanner.epubFileName(date)
        workDir.mkdirs()
        val file = File(workDir, fileName).also { file -> file.outputStream().use { NewsEpubWriter.write(issue, it) } }
        try {
            val imported = try {
                library.importIssue(file, NEWS_SHELF)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                throw NewsFetchException(NewsFailure.Library, error.message ?: "Import failed", error)
            }
            // Hoshi keeps one book per title. If that book is not one of ours, leave it alone.
            if (imported.epub != fileName) {
                throw NewsFetchException(NewsFailure.TitleTaken, "A book named \"${issue.title}\" is already in the library")
            }
            return NewsIssueRecord(
                date = date.toString(),
                bookId = imported.bookId,
                folder = imported.folder,
                epub = fileName,
                itemCount = issue.itemCount,
                createdAt = now.toEpochMilli(),
            )
        } finally {
            file.delete()
        }
    }

    private suspend fun fetchFeeds(): List<Pair<NhkNewsSection, List<NhkNewsItem>>> = coroutineScope {
        val results = sections.map { section ->
            async {
                section to try {
                    Result.success(NhkRssParser.parse(feeds.fetch(section.url)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }.awaitAll()
        val succeeded = results.mapNotNull { (section, result) -> result.getOrNull()?.let { section to it } }
        if (succeeded.isEmpty()) {
            val errors = results.mapNotNull { it.second.exceptionOrNull() }
            val first = errors.firstOrNull()
            val offline = errors.isNotEmpty() && errors.all { it is IOException && it !is NewsFeedHttpException }
            throw NewsFetchException(
                if (offline) NewsFailure.Offline else NewsFailure.Feed,
                first?.message ?: "No NHK feed could be read",
                first,
            )
        }
        // Feeds that failed are left out; the issue keeps the sections that arrived.
        succeeded
    }

    private suspend fun removeOldIssues(issues: List<NewsIssueRecord>) {
        val plan = NewsIssuePlanner.retention(issues)
        if (plan.remove.isEmpty()) return
        val removed = plan.remove.filter { record ->
            try {
                library.deleteIssue(record, NewsIssuePlanner.recentlyOpenedGrace) != NewsDeleteOutcome.RecentlyOpened
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.news_cleanup_failed), error)
                false
            }
        }
        if (removed.isEmpty()) return
        val removedKeys = removed.map { it.date to it.bookId }.toSet()
        settings.update { state -> state.copy(issues = state.issues.filterNot { (it.date to it.bookId) in removedKeys }) }
    }
}

/** The library side, through the bookshelf's import owner and the book repository. */
@Singleton
internal class BookshelfNewsLibrary @Inject constructor(
    private val bookshelf: BookshelfRepository,
    private val books: BookRepository,
) : NewsLibrary {
    override suspend fun importIssue(epub: File, shelf: String): ImportedNewsBook {
        bookshelf.createShelf(shelf) // null when it already exists
        val id = bookshelf.importBook(Uri.fromFile(epub), shelf)
        val entry = books.loadBookEntry(id) ?: throw IOException("The imported issue is not in the library")
        return ImportedNewsBook(bookId = entry.metadata.id, folder = entry.root.name, epub = entry.metadata.epub)
    }

    override suspend fun presentBookIds(records: List<NewsIssueRecord>): Set<String> =
        records.mapNotNullTo(mutableSetOf()) { record -> entryFor(record)?.metadata?.id }

    override suspend fun deleteIssue(record: NewsIssueRecord, sparedIfOpenedWithin: Duration): NewsDeleteOutcome {
        val entry = entryFor(record) ?: return NewsDeleteOutcome.AlreadyGone
        // lastAccess is in Apple reference-date seconds, like the repository's clock.
        val openedSecondsAgo = books.currentAppleReferenceDateSeconds() - entry.metadata.lastAccess
        if (openedSecondsAgo < sparedIfOpenedWithin.seconds) return NewsDeleteOutcome.RecentlyOpened
        bookshelf.deleteBook(entry)
        return NewsDeleteOutcome.Deleted
    }

    private suspend fun entryFor(record: NewsIssueRecord): BookEntry? {
        val root = books.loadAllBooks().firstOrNull { it.name == record.folder } ?: return null
        val metadata = books.loadMetadata(root) ?: return null
        return if (metadata.id == record.bookId && metadata.epub == record.epub) BookEntry(root, metadata) else null
    }
}

/** Plain HTTPS GET of a feed, cancelled with the coroutine. */
internal class OkHttpNewsFeedSource(
    private val client: OkHttpClient = defaultClient,
) : NewsFeedSource {
    override suspend fun fetch(url: String): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).get().build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw NewsFeedHttpException(it.code)
                            val body = it.body ?: throw IOException("Empty response")
                            if (body.contentLength() > MAX_FEED_BYTES) throw IOException("Feed too large")
                            body.source().use { source ->
                                source.request(MAX_FEED_BYTES + 1)
                                if (source.buffer.size > MAX_FEED_BYTES) throw IOException("Feed too large")
                                source.buffer.readUtf8()
                            }
                        }
                    }
                    if (continuation.isActive) {
                        result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
                    }
                }
            },
        )
    }

    private companion object {
        const val MAX_FEED_BYTES = 4L * 1024 * 1024

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
