package moe.antimony.hoshi.features.study

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.antimony.hoshi.epub.BookStatisticsStore
import moe.antimony.hoshi.epub.ReadingSessions
import moe.antimony.hoshi.epub.StatisticsDay
import moe.antimony.hoshi.features.comic.ComicStatisticsStore

/** Hoshi's reading statistics (novels, and manga once they record there) as dated sessions. */
internal fun interface ReadingSessionsSource {
    suspend fun sessions(): List<DatedSession>
}

@Singleton
internal class HoshiReadingSessionsSource @Inject constructor(
    private val statisticsStore: BookStatisticsStore,
    private val comicStatistics: ComicStatisticsStore,
) : ReadingSessionsSource {
    override suspend fun sessions(): List<DatedSession> {
        val books = statisticsStore.loadSnapshot().books.flatMap { book ->
            book.days.flatMap { day ->
                day.sessions.mapNotNull { (id, record) -> record.value?.let { DatedSession(day.date, id, it) } }
            }
        }
        // Manga sessions live in Shiori's own store, grouped into days with Hoshi's reset time.
        val comics = runCatching {
            val resetMinutes = comicStatistics.resetMinutes()
            comicStatistics.loadAll().flatMap { book -> comicDatedSessions(book.sessions, resetMinutes) }
        }.getOrDefault(emptyList())
        return books + comics
    }
}

/** Comic sessions as dated sessions; ids are prefixed so they can never collide with EPUB session ids. */
internal fun comicDatedSessions(sessions: ReadingSessions, resetMinutes: Int, zone: ZoneId = ZoneId.systemDefault()): List<DatedSession> =
    sessions.mapNotNull { (id, record) ->
        record.value?.let { DatedSession(StatisticsDay.date(it.startedAt, resetMinutes, zone), "comic:$id", it) }
    }

/** Runs syncs one at a time and records the outcome for the settings screen. */
@Singleton
internal class StudySyncService internal constructor(
    private val settings: StudySyncSettingsRepository,
    private val sessionsSource: ReadingSessionsSource,
    private val apiFor: (String) -> StudyGistApi,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
) {
    @Inject
    constructor(settings: StudySyncSettingsRepository, sessionsSource: HoshiReadingSessionsSource) : this(
        settings,
        sessionsSource,
        { token -> StudyGistClientApi(StudyGistClient(token)) },
        System::currentTimeMillis,
        ZoneId::systemDefault,
    )

    private val mutex = Mutex()

    /** Throws [StudySyncException] on failure, after recording it. */
    suspend fun syncNow(): StudySyncResult = mutex.withLock {
        try {
            val token = settings.token()
                ?: throw StudySyncException(StudySyncFailure.NotConfigured, "Paste a GitHub token first")
            val current = settings.current()
            val today = LocalDate.now(zone())
            val days = readingLogDays(sessionsSource.sessions(), since = today.minusDays(UPLOAD_WINDOW_DAYS))
            val pending = settings.pendingCaptures.first()
            val result = StudySyncEngine.sync(
                apiFor(token),
                StudySyncInput(
                    knownGistId = current.gistId,
                    deviceId = settings.deviceId(),
                    deviceName = settings.deviceName(),
                    days = days,
                    pending = pending,
                    now = clock(),
                ),
            )
            settings.removePending(result.deliveredCaptureIds)
            settings.update {
                it.copy(
                    gistId = result.gistId,
                    lastSyncAt = clock(),
                    lastError = "",
                    lastErrorKind = null,
                    lastTodayMinutes = days[today.toString()]?.min ?: 0.0,
                    capturesSent = it.capturesSent + result.deliveredCaptureIds.size,
                )
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = (error as? StudySyncException) ?: StudySyncException(StudySyncFailure.Server, error.message ?: "Sync failed", error)
            settings.update {
                it.copy(
                    lastError = failure.message.orEmpty(),
                    lastErrorKind = failure.failure,
                    gistId = if (failure.failure == StudySyncFailure.GistNotFound) "" else it.gistId,
                )
            }
            throw failure
        }
    }

    /** Queues a sentence for Captures. It reaches the gist on the next sync (started now when connected). */
    suspend fun capture(sentence: String, translation: String?, word: String?, source: String): ShioriCapture {
        val now = clock()
        val capture = ShioriCapture(
            id = UUID.randomUUID().toString(),
            ja = sentence.trim(),
            en = translation?.trim()?.takeIf { it.isNotBlank() },
            word = word?.trim()?.takeIf { it.isNotBlank() && sentence.contains(it.trim()) },
            source = source.trim(),
            date = LocalDate.now(zone()).toString(),
            ts = now,
            device = settings.deviceId(),
        )
        settings.enqueueCapture(capture)
        return capture
    }

    companion object {
        /** Days of history sent each sync. Older days already in the gist are kept. */
        const val UPLOAD_WINDOW_DAYS = 120L
    }
}

@Singleton
internal class StudySyncScheduler @Inject constructor(
    private val workManager: Lazy<WorkManager>,
) {
    /** Daily background sync on or off. WorkManager keeps the schedule across restarts. */
    fun setDaily(enabled: Boolean) {
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<StudySyncWorker>(1, TimeUnit.DAYS)
                .setConstraints(networkConstraints())
                .build()
            workManager.get().enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, request)
        } else {
            workManager.get().cancelUniqueWork(DAILY)
        }
    }

    /** One sync as soon as there is a network, for example after "Send to Captures". */
    fun syncSoon() {
        val request = OneTimeWorkRequestBuilder<StudySyncWorker>()
            .setConstraints(networkConstraints())
            .build()
        workManager.get().enqueueUniqueWork(SOON, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun cancelAll() {
        workManager.get().cancelUniqueWork(DAILY)
        workManager.get().cancelUniqueWork(SOON)
    }

    private fun networkConstraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val DAILY = "shiori-study-sync-daily"
        const val SOON = "shiori-study-sync-soon"
    }
}

@HiltWorker
internal class StudySyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val settings: StudySyncSettingsRepository,
    private val service: StudySyncService,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (!settings.current().connected) return Result.success()
        return try {
            service.syncNow()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: StudySyncException) {
            studySyncWorkerResult(error.failure, runAttemptCount)
        }
    }
}

/** Network trouble is retried a few times; a refused token, a missing gist or a damaged file is not. */
internal fun studySyncWorkerResult(failure: StudySyncFailure, runAttemptCount: Int): androidx.work.ListenableWorker.Result =
    when (failure) {
        StudySyncFailure.Offline, StudySyncFailure.Server ->
            if (runAttemptCount < 3) androidx.work.ListenableWorker.Result.retry() else androidx.work.ListenableWorker.Result.failure()
        else -> androidx.work.ListenableWorker.Result.failure()
    }
