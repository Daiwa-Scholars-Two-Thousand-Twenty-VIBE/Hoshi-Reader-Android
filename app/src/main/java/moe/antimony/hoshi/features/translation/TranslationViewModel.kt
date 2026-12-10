package moe.antimony.hoshi.features.translation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.antimony.hoshi.R
import moe.antimony.hoshi.epub.EpubBook
import moe.antimony.hoshi.features.reader.ReaderSelectionData
import moe.antimony.hoshi.features.settings.SettingsLoadState
import moe.antimony.hoshi.features.tts.TtsBookRepository
import moe.antimony.hoshi.ui.UiText
import moe.antimony.hoshi.ui.withErrorDetails

@HiltViewModel
class TranslationViewModel @Inject constructor(
    private val settingsRepository: TranslationSettingsRepository,
    private val offlineTranslator: OfflineSentenceTranslator,
    private val llmTranslator: LlmSentenceTranslator,
    private val cache: TranslationCache,
    private val bookTextRepository: TtsBookRepository,
) : ViewModel() {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val settingsLoadState: StateFlow<SettingsLoadState<TranslationSettings>> =
        settingsRepository.settingsReloads
            .flatMapLatest {
                settingsRepository.settings
                    .map<TranslationSettings, SettingsLoadState<TranslationSettings>> { SettingsLoadState.Loaded(it) }
                    .catch { error ->
                        emit(SettingsLoadState.Failed(UiText.Resource(R.string.translation_settings_load_failed).withErrorDetails(error)))
                    }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsLoadState.Loading)

    val settings: StateFlow<TranslationSettings> = settingsRepository.settings
        .catch { emit(TranslationSettings()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TranslationSettings())

    private val _sheetState = MutableStateFlow(SentenceTranslationUiState())
    val sheetState: StateFlow<SentenceTranslationUiState> = _sheetState.asStateFlow()

    private val _offlineModelStatus = MutableStateFlow(OfflineModelStatus.Unknown)
    val offlineModelStatus: StateFlow<OfflineModelStatus> = _offlineModelStatus.asStateFlow()

    private val _offlineModelError = MutableStateFlow<String?>(null)
    val offlineModelError: StateFlow<String?> = _offlineModelError.asStateFlow()

    private val _cacheCount = MutableStateFlow(0)
    val cacheCount: StateFlow<Int> = _cacheCount.asStateFlow()

    private val _connectionTestState = MutableStateFlow<TranslationSectionState<String>>(TranslationSectionState.Idle)
    val connectionTestState: StateFlow<TranslationSectionState<String>> = _connectionTestState.asStateFlow()

    private val _settingsError = MutableStateFlow<String?>(null)
    val settingsError: StateFlow<String?> = _settingsError.asStateFlow()

    private val requestGeneration = AtomicLong(0)
    private val userRequestedLlmGeneration = AtomicLong(-1L)
    private val llmRun = AtomicLong(0)
    private var contextJob: Job? = null
    private var offlineJob: Job? = null
    private var llmJob: Job? = null
    private var downloadJob: Job? = null
    private var testJob: Job? = null

    fun retrySettingsLoad() {
        settingsRepository.retryLoad()
    }

    fun openTranslationForReader(
        book: EpubBook,
        chapterIndex: Int,
        selection: ReaderSelectionData,
        sourceLanguageId: String,
    ) {
        val sentence = selection.sentence.trim()
        if (sentence.isEmpty()) return
        val baseRequest = TranslationRequest(
            sentence = sentence,
            selectedWord = selection.text.trim(),
            sourceLanguageId = sourceLanguageId,
        )
        val generation = requestGeneration.incrementAndGet()
        contextJob?.cancel()
        offlineJob?.cancel()
        llmJob?.cancel()
        _sheetState.value = SentenceTranslationUiState.opened(
            request = baseRequest,
            tryFirst = settings.value.tryFirst,
            offlineModelDownloading = _offlineModelStatus.value == OfflineModelStatus.Downloading,
        )
        contextJob = viewModelScope.launch {
            val currentSettings = runCatching { settingsRepository.current() }.getOrDefault(settings.value)
            if (requestGeneration.get() != generation) return@launch
            _sheetState.update { state ->
                state.withTryFirst(currentSettings.tryFirst).copy(
                    offlineState = if (currentSettings.offlineEnabled) TranslationSectionState.Loading else TranslationSectionState.Idle,
                    llmState = when {
                        !currentSettings.hasApiKey -> TranslationSectionState.NotConfigured
                        currentSettings.llmEnabled && currentSettings.llmAutoRun -> TranslationSectionState.Loading
                        else -> TranslationSectionState.Idle
                    },
                )
            }
            if (currentSettings.offlineEnabled) {
                runOfflineTranslation(baseRequest, currentSettings, generation)
            }
            val shouldExtractContext = currentSettings.includeSurroundingContext &&
                chapterIndex in book.chapters.indices
            val enriched = if (!shouldExtractContext) {
                baseRequest
            } else {
                try {
                    val sentences = bookTextRepository.chapter(book, chapterIndex)
                    val surrounding = TranslationContextExtractor.extract(
                        chapterSentences = sentences,
                        targetSentence = sentence,
                        normalizedOffset = selection.normalizedOffset,
                    )
                    baseRequest.copy(
                        precedingContext = surrounding.preceding,
                        followingContext = surrounding.following,
                        chapterPassage = surrounding.passage,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    baseRequest
                }
            }
            if (requestGeneration.get() != generation) return@launch
            _sheetState.update { state ->
                if (state.request != null) state.copy(request = enriched) else state
            }
            dispatchInitialLlm(enriched, currentSettings, generation)
        }
    }

    fun openTranslation(request: TranslationRequest) {
        val cleaned = request.copy(
            sentence = request.sentence.trim(),
            selectedWord = request.selectedWord.trim(),
        )
        if (cleaned.sentence.isEmpty()) return
        val generation = requestGeneration.incrementAndGet()
        contextJob?.cancel()
        offlineJob?.cancel()
        llmJob?.cancel()
        _sheetState.value = SentenceTranslationUiState.opened(
            request = cleaned,
            tryFirst = settings.value.tryFirst,
            offlineModelDownloading = _offlineModelStatus.value == OfflineModelStatus.Downloading,
        )
        contextJob = viewModelScope.launch {
            val currentSettings = runCatching { settingsRepository.current() }.getOrDefault(settings.value)
            if (requestGeneration.get() != generation) return@launch
            _sheetState.update { state ->
                state.withTryFirst(currentSettings.tryFirst).copy(
                    offlineState = if (currentSettings.offlineEnabled) TranslationSectionState.Loading else TranslationSectionState.Idle,
                    llmState = when {
                        !currentSettings.hasApiKey -> TranslationSectionState.NotConfigured
                        currentSettings.llmEnabled && currentSettings.llmAutoRun -> TranslationSectionState.Loading
                        else -> TranslationSectionState.Idle
                    },
                )
            }
            if (currentSettings.offlineEnabled) {
                runOfflineTranslation(cleaned, currentSettings, generation)
            }
            dispatchInitialLlm(cleaned, currentSettings, generation)
        }
    }

    private fun dispatchInitialLlm(
        request: TranslationRequest,
        currentSettings: TranslationSettings,
        generation: Long,
    ) {
        if (!currentSettings.hasApiKey) return
        if (userRequestedLlmGeneration.get() == generation) return
        if (currentSettings.llmEnabled && currentSettings.llmAutoRun) {
            runLlmTranslation(request, currentSettings, generation, forceRefresh = false)
        } else {
            loadCachedLlmOnly(request, currentSettings, generation)
        }
    }

    fun dismissTranslation() {
        requestGeneration.incrementAndGet()
        contextJob?.cancel()
        offlineJob?.cancel()
        llmJob?.cancel()
        _sheetState.value = SentenceTranslationUiState()
    }

    fun revealTranslation() {
        _sheetState.update { it.reveal() }
    }

    fun toggleContextVisible() {
        _sheetState.update { it.copy(showContext = !it.showContext) }
    }

    fun requestLlmTranslation(forceRefresh: Boolean = false) {
        if (_sheetState.value.request == null) return
        val generation = requestGeneration.get()
        userRequestedLlmGeneration.set(generation)
        val pendingContext = contextJob
        llmJob?.cancel()
        _sheetState.update { it.copy(llmState = TranslationSectionState.Loading) }
        llmJob = viewModelScope.launch {
            pendingContext?.join()
            if (requestGeneration.get() != generation) return@launch
            val latestRequest = _sheetState.value.request ?: return@launch
            val currentSettings = runCatching { settingsRepository.current() }.getOrDefault(settings.value)
            if (!currentSettings.hasApiKey) {
                _sheetState.update { it.copy(llmState = TranslationSectionState.NotConfigured) }
                return@launch
            }
            executeLlmTranslation(latestRequest, currentSettings, generation, forceRefresh = forceRefresh)
        }
    }

    fun downloadOfflineModelForActiveRequest(sourceLanguageId: String = "ja") {
        val targetLang = settings.value.targetLanguageCode
        downloadJob?.cancel()
        _offlineModelError.value = null
        _offlineModelStatus.value = OfflineModelStatus.Downloading
        _sheetState.update { it.copy(offlineModelDownloading = true) }
        downloadJob = viewModelScope.launch {
            try {
                offlineTranslator.downloadModel(sourceLanguageId, targetLang)
                _offlineModelStatus.value = OfflineModelStatus.Downloaded
                _sheetState.update { it.copy(offlineModelDownloading = false) }
                val activeRequest = _sheetState.value.request
                val activeGeneration = requestGeneration.get()
                if (activeRequest != null && settings.value.offlineEnabled) {
                    _sheetState.update { it.copy(offlineState = TranslationSectionState.Loading) }
                    runOfflineTranslation(activeRequest, settings.value, activeGeneration)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _offlineModelStatus.value = OfflineModelStatus.Error
                val message = error.message ?: "Failed to download offline translation model."
                _offlineModelError.value = message
                _sheetState.update {
                    it.copy(
                        offlineModelDownloading = false,
                        offlineState = if (it.request != null) TranslationSectionState.Error(message) else it.offlineState,
                    )
                }
            }
        }
    }

    fun refreshSettingsMetadata(sourceLanguageId: String = "ja") {
        viewModelScope.launch {
            _cacheCount.value = runCatching { cache.size() }.getOrDefault(0)
            if (_offlineModelStatus.value != OfflineModelStatus.Downloading) {
                val targetLang = settings.value.targetLanguageCode
                _offlineModelStatus.value = runCatching {
                    if (offlineTranslator.isModelDownloaded(sourceLanguageId, targetLang)) {
                        OfflineModelStatus.Downloaded
                    } else {
                        OfflineModelStatus.NotDownloaded
                    }
                }.getOrDefault(OfflineModelStatus.Error)
            }
        }
    }

    fun deleteOfflineModel(sourceLanguageId: String = "ja") {
        downloadJob?.cancel()
        _offlineModelError.value = null
        viewModelScope.launch {
            try {
                offlineTranslator.deleteModel(sourceLanguageId)
                _offlineModelStatus.value = OfflineModelStatus.NotDownloaded
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _offlineModelError.value = error.message ?: "Failed to delete offline model."
            }
        }
    }

    fun updateSettings(transform: (TranslationSettings) -> TranslationSettings) {
        _settingsError.value = null
        viewModelScope.launch {
            try {
                settingsRepository.update(transform)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _settingsError.value = error.message ?: "Failed to save translation settings."
            }
        }
    }

    fun saveEndpointUrl(rawUrl: String) {
        _settingsError.value = null
        viewModelScope.launch {
            try {
                val validated = validateTranslationEndpointUrl(rawUrl)
                settingsRepository.update { it.copy(llmEndpointUrl = validated) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _settingsError.value = error.message ?: "Invalid endpoint URL."
            }
        }
    }

    fun switchProvider(provider: LlmProvider) {
        _settingsError.value = null
        _connectionTestState.value = TranslationSectionState.Idle
        viewModelScope.launch {
            try {
                settingsRepository.update { existing ->
                    if (existing.llmProvider == provider) {
                        existing
                    } else {
                        existing.copy(
                            llmProvider = provider,
                            llmModel = TranslationSettings.defaultModelFor(provider),
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _settingsError.value = error.message ?: "Failed to update provider."
            }
        }
    }

    fun saveApiKey(draft: String, remove: Boolean = false, provider: LlmProvider? = null) {
        _settingsError.value = null
        _connectionTestState.value = TranslationSectionState.Idle
        viewModelScope.launch {
            try {
                settingsRepository.updateApiKey(draft, remove, provider)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _settingsError.value = error.message ?: "Failed to update API key."
            }
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            cache.clear()
            _cacheCount.value = 0
        }
    }

    fun testLlmConnection(pendingModel: String? = null, pendingEndpoint: String? = null) {
        testJob?.cancel()
        _connectionTestState.value = TranslationSectionState.Loading
        testJob = viewModelScope.launch {
            try {
                var current = settingsRepository.current()
                val normalizedModel = pendingModel?.trim()?.takeIf { it.isNotBlank() }
                val normalizedEndpoint = if (current.llmProvider == LlmProvider.Custom) {
                    pendingEndpoint?.trim()?.takeIf { it.isNotBlank() }?.let(::validateTranslationEndpointUrl)
                } else {
                    null
                }
                if ((normalizedModel != null && normalizedModel != current.llmModel) ||
                    (normalizedEndpoint != null && normalizedEndpoint != current.llmEndpointUrl)
                ) {
                    current = settingsRepository.update { existing ->
                        existing.copy(
                            llmModel = normalizedModel ?: existing.llmModel,
                            llmEndpointUrl = normalizedEndpoint ?: existing.llmEndpointUrl,
                        )
                    }
                }
                val apiKey = settingsRepository.decryptApiKey(current)
                    ?: throw TranslationException(TranslationFailure.Configuration, message = "Save an API key first.")
                val result = llmTranslator.translate(
                    request = TranslationRequest(sentence = "おはようございます。", sourceLanguageId = "ja"),
                    provider = current.llmProvider,
                    endpointUrl = current.effectiveEndpointUrl,
                    apiKey = apiKey,
                    model = current.llmModel,
                    includeGrammarNotes = false,
                    includeSurroundingContext = false,
                    targetLanguageCode = current.targetLanguageCode,
                )
                _connectionTestState.value = TranslationSectionState.Success(result.translation)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _connectionTestState.value = TranslationSectionState.Error(
                    message = error.message ?: "Connection failed.",
                    failure = (error as? TranslationException)?.failure,
                )
            }
        }
    }

    private fun runOfflineTranslation(
        request: TranslationRequest,
        currentSettings: TranslationSettings,
        generation: Long,
    ) {
        offlineJob = viewModelScope.launch {
            try {
                val outcome = offlineTranslator.translateIfDownloaded(
                    sentence = request.sentence,
                    sourceLanguageId = request.sourceLanguageId,
                    targetLanguageCode = currentSettings.targetLanguageCode,
                )
                if (requestGeneration.get() != generation) return@launch
                val nextState = when (outcome) {
                    is OfflineTranslateOutcome.Translated -> {
                        _offlineModelStatus.value = OfflineModelStatus.Downloaded
                        TranslationSectionState.Success(outcome.text)
                    }
                    OfflineTranslateOutcome.ModelNotDownloaded -> {
                        if (_offlineModelStatus.value != OfflineModelStatus.Downloading) {
                            _offlineModelStatus.value = OfflineModelStatus.NotDownloaded
                        }
                        TranslationSectionState.NeedsModelDownload
                    }
                    OfflineTranslateOutcome.UnsupportedLanguage ->
                        TranslationSectionState.Error("Offline translation is not supported for this language.")
                }
                _sheetState.update { it.copy(offlineState = nextState) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestGeneration.get() != generation) return@launch
                _sheetState.update {
                    it.copy(offlineState = TranslationSectionState.Error(error.message ?: "Offline translation failed."))
                }
            }
        }
    }

    private fun loadCachedLlmOnly(
        request: TranslationRequest,
        currentSettings: TranslationSettings,
        generation: Long,
    ) {
        llmJob = viewModelScope.launch {
            val key = TranslationCache.cacheKey(
                request = request,
                provider = currentSettings.llmProvider,
                model = currentSettings.llmModel,
                includeGrammarNotes = currentSettings.includeGrammarNotes,
                includeSurroundingContext = currentSettings.includeSurroundingContext,
                targetLanguageCode = currentSettings.targetLanguageCode,
                endpointUrl = currentSettings.effectiveEndpointUrl,
                explainInSimpleJapanese = currentSettings.explainInSimpleJapanese,
            )
            val cached = runCatching { cache.get(key) }.getOrNull() ?: return@launch
            if (requestGeneration.get() != generation) return@launch
            _sheetState.update { it.copy(llmState = TranslationSectionState.Success(cached)) }
        }
    }

    private fun runLlmTranslation(
        request: TranslationRequest,
        currentSettings: TranslationSettings,
        generation: Long,
        forceRefresh: Boolean,
    ) {
        llmJob = viewModelScope.launch {
            executeLlmTranslation(request, currentSettings, generation, forceRefresh)
        }
    }

    private suspend fun executeLlmTranslation(
        request: TranslationRequest,
        currentSettings: TranslationSettings,
        generation: Long,
        forceRefresh: Boolean,
    ) {
        val run = llmRun.incrementAndGet()
        try {
            val cacheKey = TranslationCache.cacheKey(
                request = request,
                provider = currentSettings.llmProvider,
                model = currentSettings.llmModel,
                includeGrammarNotes = currentSettings.includeGrammarNotes,
                includeSurroundingContext = currentSettings.includeSurroundingContext,
                targetLanguageCode = currentSettings.targetLanguageCode,
                endpointUrl = currentSettings.effectiveEndpointUrl,
                explainInSimpleJapanese = currentSettings.explainInSimpleJapanese,
            )
            if (!forceRefresh) {
                val cached = runCatching { cache.get(cacheKey) }.getOrNull()
                if (cached != null) {
                    if (requestGeneration.get() != generation) return
                    _sheetState.update { it.copy(llmState = TranslationSectionState.Success(cached)) }
                    return
                }
            }
            val apiKey = settingsRepository.decryptApiKey(currentSettings)
            if (apiKey.isNullOrBlank()) {
                if (requestGeneration.get() != generation) return
                _sheetState.update { it.copy(llmState = TranslationSectionState.NotConfigured) }
                return
            }
            val result = llmTranslator.translate(
                request = request,
                provider = currentSettings.llmProvider,
                endpointUrl = currentSettings.effectiveEndpointUrl,
                apiKey = apiKey,
                model = currentSettings.llmModel,
                includeGrammarNotes = currentSettings.includeGrammarNotes,
                includeSurroundingContext = currentSettings.includeSurroundingContext,
                targetLanguageCode = currentSettings.targetLanguageCode,
                explainInSimpleJapanese = currentSettings.explainInSimpleJapanese,
                onPartial = { partial ->
                    // Partial text arrives on a network thread; drop it once this run is superseded.
                    if (requestGeneration.get() == generation && llmRun.get() == run) {
                        _sheetState.update { state ->
                            if (requestGeneration.get() == generation && llmRun.get() == run) {
                                state.copy(llmState = TranslationSectionState.Success(partial))
                            } else {
                                state
                            }
                        }
                    }
                },
            )
            // Only the final, complete answer is cached; partial results never reach the cache.
            cache.put(cacheKey, result)
            _cacheCount.value = runCatching { cache.size() }.getOrDefault(_cacheCount.value)
            if (requestGeneration.get() != generation) return
            _sheetState.update { it.copy(llmState = TranslationSectionState.Success(result)) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (requestGeneration.get() != generation) return
            _sheetState.update {
                it.copy(
                    llmState = TranslationSectionState.Error(
                        message = error.message ?: "AI translation failed.",
                        failure = (error as? TranslationException)?.failure,
                    ),
                )
            }
        }
    }
}
