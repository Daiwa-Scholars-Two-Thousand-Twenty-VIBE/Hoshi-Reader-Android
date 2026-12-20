package moe.antimony.hoshi.features.news

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.antimony.hoshi.R
import moe.antimony.hoshi.di.ApplicationScope
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.ui.ErrorDiagnosticEvents
import moe.antimony.hoshi.ui.UiText

/**
 * When the daily issue is fetched:
 * - a daily WorkManager job aimed at [NewsIssuePlanner.dailyFetchTime], run once a network is available;
 * - when the app comes to the foreground and today's issue is missing (queued until a network is available);
 * - the manual action on the settings screen ([NhkNewsService.requestManualRefresh]).
 */
@Singleton
internal class NewsScheduler @Inject constructor(
    private val workManager: Lazy<WorkManager>,
    private val settings: NewsSettingsRepository,
    private val service: Lazy<NhkNewsService>,
    @param:ApplicationScope private val appScope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Called once from application start. */
    fun register(lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle) {
        appScope.launch(io) { applySetting() }
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    onAppForeground()
                }
            },
        )
    }

    /** Schedules or cancels the daily job to match the setting. */
    suspend fun applySetting() {
        if (settings.current().enabled) scheduleDaily() else cancelAll()
    }

    /** Daily job, next run at the coming [NewsIssuePlanner.dailyFetchTime]. Replaces the schedule without stopping a running job. */
    fun scheduleDaily(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val request = PeriodicWorkRequestBuilder<NewsWorker>(1, TimeUnit.DAYS)
            .setConstraints(networkConstraints())
            .setNextScheduleTimeOverride(NewsIssuePlanner.nextDailyFetch(now, zone).toEpochMilli())
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_DELAY_MINUTES, TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_TRIGGER to NewsTrigger.Scheduled.name))
            .build()
        workManager.get().enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancelAll() {
        workManager.get().cancelUniqueWork(DAILY)
        workManager.get().cancelUniqueWork(SOON)
    }

    /** Opening the app fetches today's issue if it is missing, quietly and only once a network is there. */
    fun onAppForeground() {
        appScope.launch(io) {
            try {
                if (service.get().autoFetchNeeded(NewsTrigger.AppOpen)) enqueueSoon()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.news_fetch_failed), error)
            }
        }
    }

    private fun enqueueSoon() {
        val request = OneTimeWorkRequestBuilder<NewsWorker>()
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_DELAY_MINUTES, TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_TRIGGER to NewsTrigger.AppOpen.name))
            .build()
        workManager.get().enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, request)
    }

    private fun networkConstraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val DAILY = "shiori-nhk-news-daily"
        const val SOON = "shiori-nhk-news-soon"
        const val KEY_TRIGGER = "trigger"

        /** A failed fetch (network or feed trouble) tries again after 10, 20 and 30 minutes. */
        private const val RETRY_DELAY_MINUTES = 10L
    }
}

@HiltWorker
internal class NewsWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val service: NhkNewsService,
    private val scheduler: NewsScheduler,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val trigger = inputData.getString(NewsScheduler.KEY_TRIGGER)
            ?.let { name -> NewsTrigger.entries.firstOrNull { it.name == name } }
            ?: NewsTrigger.Scheduled
        val retry = newsWorkerShouldRetry(service.refresh(trigger), runAttemptCount)
        // A retry keeps WorkManager's backoff; otherwise aim the next daily run at tomorrow morning again.
        if (trigger == NewsTrigger.Scheduled && !retry) scheduler.applySetting()
        return if (retry) Result.retry() else Result.success()
    }
}

/** Network and feed trouble get a few retries; a missing story list, a taken title or a library error does not. */
internal fun newsWorkerShouldRetry(result: NewsRefreshResult, runAttemptCount: Int): Boolean =
    result is NewsRefreshResult.Failed &&
        (result.failure == NewsFailure.Offline || result.failure == NewsFailure.Feed) &&
        runAttemptCount < MAX_NEWS_RETRIES

private const val MAX_NEWS_RETRIES = 3

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NewsStartupEntryPoint {
    fun newsScheduler(): NewsScheduler
}

/** One-line hook for `HoshiApplication.onCreate`. */
internal object NewsStartup {
    fun register(application: Application) {
        EntryPointAccessors.fromApplication(application, NewsStartupEntryPoint::class.java).newsScheduler().register()
    }
}
