package moe.antimony.hoshi.features.news

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class NewsUiState(
    val loaded: Boolean = false,
    val settings: NewsSettings = NewsSettings(),
    val running: Boolean = false,
    /** Outcome of the last "Get today's news" tap in this process. */
    val manualResult: NewsRefreshResult? = null,
) {
    val latestIssue: NewsIssueRecord? get() = settings.issues.maxByOrNull { it.date }
}

@HiltViewModel
internal class NewsViewModel @Inject constructor(
    private val settings: NewsSettingsRepository,
    private val service: NhkNewsService,
    private val scheduler: NewsScheduler,
) : ViewModel() {
    val uiState: StateFlow<NewsUiState> = combine(
        settings.settings,
        service.running,
        service.lastManualResult,
    ) { current, running, manual ->
        NewsUiState(loaded = true, settings = current, running = running, manualResult = manual)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NewsUiState())

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settings.update { it.copy(enabled = enabled) }
            scheduler.applySetting()
            if (enabled) scheduler.onAppForeground()
        }
    }

    fun getTodaysNews() {
        if (uiState.value.running) return
        service.requestManualRefresh()
    }
}
