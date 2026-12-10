package moe.antimony.hoshi.features.study

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class StudySyncUiState(
    val loaded: Boolean = false,
    val settings: StudySyncSettings = StudySyncSettings(),
    val pendingCaptures: Int = 0,
    val busy: Boolean = false,
    /** A problem with the token just pasted (it was not saved). */
    val connectError: StudySyncFailure? = null,
)

@HiltViewModel
internal class StudySyncViewModel @Inject constructor(
    private val settings: StudySyncSettingsRepository,
    private val service: StudySyncService,
    private val scheduler: StudySyncScheduler,
) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val connectError = MutableStateFlow<StudySyncFailure?>(null)

    val uiState: StateFlow<StudySyncUiState> = combine(
        settings.settings,
        settings.pendingCaptures,
        busy,
        connectError,
    ) { current, pending, isBusy, error ->
        StudySyncUiState(loaded = true, settings = current, pendingCaptures = pending.size, busy = isBusy, connectError = error)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StudySyncUiState())

    fun connect(rawToken: String) {
        val token = rawToken.trim()
        if (token.isEmpty() || token.any { it <= ' ' || it >= '\u007f' }) {
            connectError.value = StudySyncFailure.TokenRefused
            return
        }
        launchBusy {
            connectError.value = null
            val login = try {
                StudyGistClient(token).checkToken()
            } catch (error: StudySyncException) {
                connectError.value = error.failure
                return@launchBusy
            }
            settings.saveToken(token, login)
            runSync()
        }
    }

    fun syncNow() = launchBusy { runSync() }

    fun setDaily(enabled: Boolean) {
        viewModelScope.launch {
            settings.update { it.copy(dailySync = enabled) }
            scheduler.setDaily(enabled)
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            scheduler.cancelAll()
            settings.disconnect()
            connectError.value = null
        }
    }

    private suspend fun runSync() {
        try {
            service.syncNow()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: StudySyncException) {
            // Recorded in settings; the screen shows it.
        }
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy.value = false
            }
        }
    }
}

/** Backs the "Send to Captures" buttons in the translation sheet and the manga text panel. */
@HiltViewModel
internal class StudyCaptureViewModel @Inject constructor(
    private val settings: StudySyncSettingsRepository,
    private val service: StudySyncService,
    private val scheduler: StudySyncScheduler,
) : ViewModel() {
    /** The button shows only once Study sync has a token. */
    val available: StateFlow<Boolean> = settings.settings.map { it.connected }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun send(sentence: String, translation: String?, word: String?, source: String, onDone: (Boolean) -> Unit) {
        if (sentence.isBlank()) return
        viewModelScope.launch {
            val ok = try {
                service.capture(sentence, translation, word, source)
                scheduler.syncSoon()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            onDone(ok)
        }
    }
}
