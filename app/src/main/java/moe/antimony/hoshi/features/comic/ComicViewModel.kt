package moe.antimony.hoshi.features.comic

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.antimony.hoshi.di.ApplicationScope
import moe.antimony.hoshi.features.reader.ReaderSettings
import moe.antimony.hoshi.features.reader.ReaderSettingsRepository
import moe.antimony.hoshi.features.translation.LlmSentenceTranslator
import moe.antimony.hoshi.features.translation.LlmTranslationResult
import moe.antimony.hoshi.features.translation.OfflineSentenceTranslator
import moe.antimony.hoshi.features.translation.OfflineTranslateOutcome
import moe.antimony.hoshi.features.translation.TranslationCache
import moe.antimony.hoshi.features.translation.TranslationRequest
import moe.antimony.hoshi.features.translation.TranslationSectionState
import moe.antimony.hoshi.features.translation.TranslationSettings
import moe.antimony.hoshi.features.translation.TranslationSettingsRepository

data class ComicLookupSheetState(
    val text: String = "",
    val source: ComicOcrSource = ComicOcrSource.Mokuro,
    val ocrLoading: Boolean = false,
    val ocrError: String? = null,
    val visionOcrLoading: Boolean = false,
    val visionOcrError: String? = null,
    val tappedCharIndex: Int? = null,
    val matchedSpanLength: Int = 0,
    val dictionaryEntries: List<ComicDictionaryEntry> = emptyList(),
    val offlineTranslation: TranslationSectionState<String> = TranslationSectionState.Idle,
    val llmTranslation: TranslationSectionState<LlmTranslationResult> = TranslationSectionState.Idle,
    val precedingContext: List<String> = emptyList(),
    val followingContext: List<String> = emptyList(),
    val cropRegion: ComicRegionRect? = null,
    /** Page the OCR region was cut from (spreads show two). */
    val cropPageIndex: Int? = null,
    /** The bubble or OCR box, cropped as the Anki card's picture. */
    val pictureRegion: ComicRegionRect? = null,
    val picturePageIndex: Int? = null,
)

/** A part of one page decoded at zoom resolution, drawn over the base page. */
data class ComicSharpTile(
    val pageIndex: Int,
    val region: ComicRegionRect,
    val bitmap: Bitmap,
)

/** Which part of a page is on screen and how large the page is drawn, for sharp zoom. */
internal data class ComicTileRequest(
    val pageIndex: Int,
    val visible: ComicRegionRect,
    val pageDisplayWidth: Float,
    val pageDisplayHeight: Float,
    val zoom: Float,
)

/** A page on screen: its bitmap, the auto-crop window, and its Mokuro text boxes. */
data class ComicShownPage(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val crop: ComicRegionRect = ComicSharpZoom.FullPage,
    val mokuroPage: MokuroPage? = null,
)

data class ComicReaderUiState(
    val book: ComicBookEntry? = null,
    /** First page (in reading order) of what is on screen. */
    val currentPage: Int = 0,
    /** One page, or two in a landscape spread, in reading order. */
    val pages: List<ComicShownPage> = emptyList(),
    val spreadMode: Boolean = false,
    val loadingPage: Boolean = false,
    val pageError: String? = null,
    val showMokuroOverlays: Boolean = true,
    val ocrSelectionMode: Boolean = false,
    val chromeVisible: Boolean = false,
    val lookupSheet: ComicLookupSheetState? = null,
    val sharpTiles: List<ComicSharpTile> = emptyList(),
    /** Contrast drawn live; gamma as last committed (baked into decoded bitmaps). */
    val pageTone: ComicPageTone = ComicPageTone(),
    val toneForBookOnly: Boolean = false,
    val displaySheetVisible: Boolean = false,
)

@HiltViewModel
internal class ComicViewModel @Inject constructor(
    private val comicRepository: ComicRepository,
    private val offlineOcrEngine: ComicOfflineOcrEngine,
    private val visionOcrEngine: ComicVisionOcrEngine,
    private val dictionaryLookupService: ComicDictionaryLookupService,
    private val translationSettingsRepository: TranslationSettingsRepository,
    private val offlineTranslator: OfflineSentenceTranslator,
    private val llmTranslator: LlmSentenceTranslator,
    private val translationCache: TranslationCache,
    private val comicSettingsStore: ComicReaderSettingsStore,
    readerSettingsRepository: ReaderSettingsRepository,
    private val statisticsStore: ComicStatisticsStore,
    private val ankiPictures: ComicAnkiPictures,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    /** Hoshi's own reader settings: volume-key and swipe conventions are shared with EPUBs. */
    val hoshiReaderSettings: StateFlow<ReaderSettings?> = readerSettingsRepository.settings
        .map<ReaderSettings, ReaderSettings?> { it }
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val books: StateFlow<List<ComicBookEntry>> = comicRepository.books
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val translationSettings: StateFlow<TranslationSettings> = translationSettingsRepository.settings
        .catch { emit(TranslationSettings()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TranslationSettings())

    private val _libraryBusy = MutableStateFlow(false)
    val libraryBusy: StateFlow<Boolean> = _libraryBusy.asStateFlow()

    private val _libraryError = MutableStateFlow<String?>(null)
    val libraryError: StateFlow<String?> = _libraryError.asStateFlow()

    val comicSettings: StateFlow<ComicReaderSettings> = comicSettingsStore.settings

    private val _readerState = MutableStateFlow(ComicReaderUiState())
    val readerState: StateFlow<ComicReaderUiState> = _readerState.asStateFlow()

    private var activeMokuro: MokuroDocument? = null
    private var activeCbzEntries: List<String> = emptyList()
    // Sized in bytes, not pages: a 1800 px RGB_565 page is about 4.6 MB, so this holds ~5 pages.
    private val pageCache = object : LruCache<Int, Bitmap>(PAGE_CACHE_BYTES) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private val pageLoadGeneration = AtomicLong(0)

    /** Pages found to be wider than tall; they stand alone in spreads. */
    private val widePages = mutableSetOf<Int>()

    /** Auto-crop windows already detected for this book. */
    private val cropCache = HashMap<Int, ComicRegionRect>()

    /** Survives closeBook: set by the screen from orientation and the spreads setting. */
    private var requestedSpreadMode = false
    private val lookupGeneration = AtomicLong(0)

    private var openBookJob: Job? = null
    private var pageJob: Job? = null
    private var prefetchJob: Job? = null
    private var lookupJob: Job? = null
    private var wordLookupJob: Job? = null
    private var aiTranslateJob: Job? = null
    private var visionJob: Job? = null
    private var tileJob: Job? = null
    private val tileGeneration = AtomicLong(0)
    private var decoderPool: ComicPageDecoderPool<ComicPageDecoder>? = null

    /** Gamma baked into every cached page and tile; changing it drops them. */
    @Volatile private var decodedGamma = 1f
    @Volatile private var gammaLut: IntArray? = null

    /** Reading time and characters for Hoshi's statistics; null while no book is open. */
    private var statistics: ComicReadingAccountant? = null
    private var statisticsBook: ComicBookEntry? = null
    private var statisticsTickJob: Job? = null
    private var readerInForeground = true

    init {
        refreshLibrary()
        viewModelScope.launch { runCatching { comicSettingsStore.load() } }
    }

    fun coverFile(entry: ComicBookEntry) = comicRepository.coverFile(entry)

    fun refreshLibrary() {
        viewModelScope.launch {
            runCatching { comicRepository.loadBooks() }
                .onFailure { _libraryError.value = it.message ?: "Failed to load manga & PDF library." }
        }
    }

    fun clearLibraryError() {
        _libraryError.value = null
    }

    fun importFiles(contentResolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _libraryBusy.value = true
            _libraryError.value = null
            try {
                comicRepository.importFilesBatch(contentResolver, uris)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _libraryError.value = error.message ?: "Import failed."
            } finally {
                _libraryBusy.value = false
            }
        }
    }

    fun importFolder(contentResolver: ContentResolver, treeUri: Uri) {
        viewModelScope.launch {
            _libraryBusy.value = true
            _libraryError.value = null
            try {
                comicRepository.importFolderFromTreeUri(contentResolver, treeUri)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _libraryError.value = error.message ?: "Folder import failed."
            } finally {
                _libraryBusy.value = false
            }
        }
    }

    fun attachMokuro(comicId: String, contentResolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            _libraryBusy.value = true
            _libraryError.value = null
            try {
                val updated = comicRepository.attachMokuro(comicId, contentResolver, uri)
                if (_readerState.value.book?.id == comicId) {
                    activeMokuro = comicRepository.loadMokuro(updated)
                    _readerState.update { state ->
                        state.copy(
                            book = updated,
                            pages = state.pages.map { it.copy(mokuroPage = mokuroPageFor(it.pageIndex)) },
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _libraryError.value = error.message ?: "Failed to attach .mokuro file."
            } finally {
                _libraryBusy.value = false
            }
        }
    }

    fun deleteBook(comicId: String) {
        viewModelScope.launch {
            runCatching { comicRepository.deleteBook(comicId) }
                .onFailure { _libraryError.value = it.message ?: "Failed to delete book." }
        }
    }

    fun openBook(comicId: String) {
        if (_readerState.value.book?.id == comicId && _readerState.value.pages.isNotEmpty()) return
        closeBook()
        val gen = pageLoadGeneration.incrementAndGet()
        openBookJob = viewModelScope.launch {
            _readerState.value = ComicReaderUiState(loadingPage = true, spreadMode = requestedSpreadMode)
            val entry = comicRepository.getBook(comicId)
            if (pageLoadGeneration.get() != gen) return@launch
            if (entry == null) {
                _readerState.value = ComicReaderUiState(pageError = "Book not found.", spreadMode = requestedSpreadMode)
                return@launch
            }
            val comicSettings = comicSettingsStore.load()
            val tone = entry.pageTone ?: comicSettings.pageTone
            setDecodedGamma(tone.gamma)
            val mokuro = comicRepository.loadMokuro(entry)
            val entries = comicRepository.pageEntryNames(entry)
            if (pageLoadGeneration.get() != gen) return@launch
            activeMokuro = mokuro
            activeCbzEntries = entries
            startStatistics(entry)
            // Each PDF decoder holds its own PdfRenderer document, so keep fewer of them open.
            val maxOpen = if (entry.format == ComicFormat.Pdf) MAX_OPEN_PDF_DECODERS else MAX_OPEN_PAGE_DECODERS
            decoderPool = ComicPageDecoderPool(maxOpen = maxOpen) { pageIndex ->
                comicRepository.openPageDecoder(entry, pageIndex)
            }
            _readerState.value = ComicReaderUiState(
                book = entry,
                currentPage = entry.currentPage,
                loadingPage = true,
                showMokuroOverlays = entry.hasMokuro,
                pageTone = tone,
                toneForBookOnly = entry.pageTone != null,
                spreadMode = requestedSpreadMode,
            )
            showSpread(entry, spreadFor(entry.currentPage, entry))
        }
    }

    fun closeBook() {
        stopStatistics()
        pageLoadGeneration.incrementAndGet()
        lookupGeneration.incrementAndGet()
        openBookJob?.cancel()
        pageJob?.cancel()
        prefetchJob?.cancel()
        lookupJob?.cancel()
        wordLookupJob?.cancel()
        aiTranslateJob?.cancel()
        visionJob?.cancel()
        tileJob?.cancel()
        tileGeneration.incrementAndGet()
        retireTiles(_readerState.value.sharpTiles)
        decoderPool?.let { pool -> viewModelScope.launch { pool.closeAll() } }
        decoderPool = null
        pageCache.evictAll()
        activeMokuro = null
        activeCbzEntries = emptyList()
        widePages.clear()
        cropCache.clear()
        _readerState.value = ComicReaderUiState(spreadMode = requestedSpreadMode)
    }

    fun goToPage(pageIndex: Int) {
        val state = _readerState.value
        val book = state.book ?: return
        val spread = spreadFor(pageIndex, book)
        if (spread.isEmpty()) return
        if (spread == state.pages.map { it.pageIndex }) return
        dismissLookupSheet()
        showSpread(book, spread)
    }

    fun nextPage() {
        val state = _readerState.value
        val book = state.book ?: return
        val last = state.pages.lastOrNull()?.pageIndex ?: state.currentPage
        if (last < book.pageCount - 1) goToPage(last + 1)
    }

    fun previousPage() {
        val state = _readerState.value
        val first = state.pages.firstOrNull()?.pageIndex ?: state.currentPage
        if (first > 0) goToPage(first - 1)
    }

    /** Two pages side by side (landscape with spreads on) or one. Keeps the first shown page. */
    fun setSpreadMode(enabled: Boolean) {
        requestedSpreadMode = enabled
        val state = _readerState.value
        if (state.spreadMode == enabled) return
        _readerState.update { it.copy(spreadMode = enabled) }
        val book = state.book ?: return
        if (state.pages.isEmpty()) return
        showSpread(book, spreadFor(state.currentPage, book), keepVisible = true)
    }

    fun toggleChrome() {
        _readerState.update { it.copy(chromeVisible = !it.chromeVisible) }
    }

    fun toggleMokuroOverlays() {
        _readerState.update { it.copy(showMokuroOverlays = !it.showMokuroOverlays) }
    }

    fun toggleOcrSelectionMode() {
        _readerState.update {
            val next = !it.ocrSelectionMode
            it.copy(ocrSelectionMode = next, chromeVisible = if (next) false else it.chromeVisible)
        }
    }

    fun toggleReadingDirection() {
        val book = _readerState.value.book ?: return
        val next = if (book.readingDirection == ComicReadingDirection.Rtl) {
            ComicReadingDirection.Ltr
        } else {
            ComicReadingDirection.Rtl
        }
        viewModelScope.launch {
            val updated = comicRepository.updateReaderPreferences(book.id, direction = next) ?: return@launch
            _readerState.update { it.copy(book = updated) }
        }
    }

    fun toggleFitMode() {
        val book = _readerState.value.book ?: return
        val next = if (book.fitMode == ComicFitMode.FitPage) {
            ComicFitMode.FitWidth
        } else {
            ComicFitMode.FitPage
        }
        viewModelScope.launch {
            val updated = comicRepository.updateReaderPreferences(book.id, fitMode = next) ?: return@launch
            _readerState.update { it.copy(book = updated) }
        }
    }

    fun updateComicSettings(transform: (ComicReaderSettings) -> ComicReaderSettings) {
        viewModelScope.launch {
            val before = comicSettingsStore.settings.value
            val after = comicSettingsStore.update(transform)
            if (before.autoCropMargins != after.autoCropMargins) {
                // Crop windows are cheap to re-apply from the cache; no decode needed.
                _readerState.update { state ->
                    state.copy(pages = state.pages.map { it.copy(crop = cropFor(it.pageIndex, it.bitmap, after.autoCropMargins)) })
                }
                clearSharpTiles()
            }
        }
    }

    fun toggleDisplaySheet() {
        _readerState.update { it.copy(displaySheetVisible = !it.displaySheetVisible) }
    }

    fun dismissDisplaySheet() {
        _readerState.update { it.copy(displaySheetVisible = false) }
    }

    /** Live slider preview: contrast shows at once; gamma waits for [commitPageTone]. */
    fun previewPageTone(tone: ComicPageTone) {
        _readerState.update { it.copy(pageTone = tone.clamped()) }
    }

    /** Saves the tone for this book or for all books, and re-decodes pages if gamma changed. */
    fun commitPageTone(tone: ComicPageTone) {
        val state = _readerState.value
        val book = state.book ?: return
        val clamped = tone.clamped()
        _readerState.update { it.copy(pageTone = clamped) }
        viewModelScope.launch {
            if (state.toneForBookOnly) {
                comicRepository.updateBookPageTone(book.id, clamped)?.let { updated ->
                    _readerState.update { it.copy(book = it.book?.copy(pageTone = updated.pageTone)) }
                }
            } else {
                comicSettingsStore.update { it.copy(pageTone = clamped) }
            }
            applyGamma(clamped.gamma)
        }
    }

    fun resetPageTone() = commitPageTone(ComicPageTone())

    /** On: this book keeps its own tone. Off: it follows the tone shared by all books. */
    fun setToneForBookOnly(enabled: Boolean) {
        val state = _readerState.value
        val book = state.book ?: return
        viewModelScope.launch {
            val tone = if (enabled) state.pageTone else comicSettingsStore.load().pageTone
            val updated = comicRepository.updateBookPageTone(book.id, if (enabled) tone else null)
            _readerState.update {
                it.copy(
                    book = it.book?.copy(pageTone = updated?.pageTone),
                    pageTone = tone,
                    toneForBookOnly = enabled,
                )
            }
            applyGamma(tone.gamma)
        }
    }

    private fun setDecodedGamma(gamma: Float) {
        decodedGamma = gamma
        gammaLut = if (ComicPageTone(gamma = gamma).hasGamma) ComicPageToneMath.gammaLut(gamma) else null
    }

    private fun applyGamma(gamma: Float) {
        if (gamma == decodedGamma) return
        setDecodedGamma(gamma)
        pageCache.evictAll()
        val state = _readerState.value
        val book = state.book ?: return
        val spread = state.pages.map { it.pageIndex }.ifEmpty { spreadFor(state.currentPage, book) }
        showSpread(book, spread, keepVisible = true)
    }

    fun openMokuroBlock(pageIndex: Int, blockIndex: Int) {
        statistics?.activity()
        val page = _readerState.value.pages.firstOrNull { it.pageIndex == pageIndex }?.mokuroPage ?: return
        val block = page.blocks.getOrNull(blockIndex) ?: return
        val text = block.text
        if (text.isBlank()) return
        val (before, after) = MokuroParser.surroundingBubbleTexts(page, blockIndex)
        val gen = lookupGeneration.incrementAndGet()
        lookupJob?.cancel()
        visionJob?.cancel()
        _readerState.update {
            it.copy(
                lookupSheet = ComicLookupSheetState(
                    text = text,
                    source = ComicOcrSource.Mokuro,
                    precedingContext = before,
                    followingContext = after,
                    pictureRegion = block.normalizedRect(page.imgWidth, page.imgHeight)?.let { ComicAnkiPictures.pictureRegion(it) },
                    picturePageIndex = pageIndex,
                ),
            )
        }
        runLookupAndTranslations(text, before, after, gen)
    }

    fun runRegionOcr(pageIndex: Int, region: ComicRegionRect) {
        statistics?.activity()
        val state = _readerState.value
        val book = state.book ?: return
        val normalized = region.normalized()
        if (!normalized.isMeaningful()) return
        val gen = lookupGeneration.incrementAndGet()
        lookupJob?.cancel()
        visionJob?.cancel()
        _readerState.update {
            it.copy(
                ocrSelectionMode = false,
                lookupSheet = ComicLookupSheetState(
                    source = ComicOcrSource.MlKitOffline,
                    ocrLoading = true,
                    cropRegion = normalized,
                    cropPageIndex = pageIndex,
                    pictureRegion = normalized,
                    picturePageIndex = pageIndex,
                ),
            )
        }
        lookupJob = viewModelScope.launch {
            var cropped: Bitmap? = null
            try {
                cropped = comicRepository.cropPageForOcr(book, pageIndex, normalized)
                val settings = runCatching { translationSettingsRepository.current() }.getOrDefault(translationSettings.value)
                val willAutoRunVision = settings.hasApiKey && settings.llmEnabled && settings.llmAutoRun
                val jpegBytes = if (willAutoRunVision) {
                    withContext(Dispatchers.Default) { VisionLlmOcrClient.encodeBitmapForVision(cropped) }
                } else {
                    null
                }
                val mlKitText = runCatching { offlineOcrEngine.recognizeJapanese(cropped) }.getOrDefault("")
                if (lookupGeneration.get() != gen) return@launch
                if (mlKitText.isNotBlank()) {
                    _readerState.update { current ->
                        current.copy(
                            lookupSheet = current.lookupSheet?.copy(
                                text = mlKitText,
                                source = ComicOcrSource.MlKitOffline,
                                ocrLoading = false,
                                ocrError = null,
                                llmTranslation = if (!settings.hasApiKey) TranslationSectionState.NotConfigured else TranslationSectionState.Idle,
                            ),
                        )
                    }
                    lookupWordAtOffset(0)
                    if (settings.offlineEnabled) {
                        runOfflineTranslation(mlKitText, settings, gen)
                    }
                } else {
                    _readerState.update { current ->
                        current.copy(
                            lookupSheet = current.lookupSheet?.copy(
                                ocrLoading = false,
                                ocrError = if (willAutoRunVision) null else "No text detected by offline OCR.",
                                llmTranslation = if (!settings.hasApiKey) TranslationSectionState.NotConfigured else TranslationSectionState.Idle,
                            ),
                        )
                    }
                }
                if (jpegBytes != null && willAutoRunVision) {
                    runVisionOcr(jpegBytes, settings, gen)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (lookupGeneration.get() != gen) return@launch
                _readerState.update { current ->
                    current.copy(
                        lookupSheet = current.lookupSheet?.copy(
                            ocrLoading = false,
                            ocrError = error.message ?: "OCR failed.",
                        ),
                    )
                }
            } finally {
                cropped?.recycle()
            }
        }
    }

    fun runVisionOcrOnLastRegion() {
        val state = _readerState.value
        val book = state.book ?: return
        val region = state.lookupSheet?.cropRegion ?: return
        val gen = lookupGeneration.get()
        visionJob?.cancel()
        visionJob = viewModelScope.launch {
            var cropped: Bitmap? = null
            try {
                val settings = runCatching { translationSettingsRepository.current() }.getOrDefault(translationSettings.value)
                if (!settings.hasApiKey) {
                    _readerState.update { current ->
                        current.copy(
                            lookupSheet = current.lookupSheet?.copy(
                                visionOcrLoading = false,
                                llmTranslation = TranslationSectionState.NotConfigured,
                            ),
                        )
                    }
                    return@launch
                }
                _readerState.update { current ->
                    current.copy(
                        lookupSheet = current.lookupSheet?.copy(
                            visionOcrLoading = true,
                            visionOcrError = null,
                        ),
                    )
                }
                val pageIndex = state.lookupSheet.cropPageIndex ?: state.currentPage
                cropped = comicRepository.cropPageForOcr(book, pageIndex, region)
                val jpegBytes = withContext(Dispatchers.Default) { VisionLlmOcrClient.encodeBitmapForVision(cropped) }
                runVisionOcr(jpegBytes, settings, gen)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (lookupGeneration.get() != gen) return@launch
                _readerState.update { current ->
                    current.copy(
                        lookupSheet = current.lookupSheet?.copy(
                            visionOcrLoading = false,
                            visionOcrError = error.message ?: "Vision OCR failed.",
                        ),
                    )
                }
            } finally {
                cropped?.recycle()
            }
        }
    }

    fun lookupWordAtOffset(charOffset: Int) {
        statistics?.activity()
        val sheet = _readerState.value.lookupSheet ?: return
        val text = sheet.text
        if (text.isBlank()) return
        val clamped = charOffset.coerceIn(0, text.lastIndex)
        val gen = lookupGeneration.get()
        wordLookupJob?.cancel()
        wordLookupJob = viewModelScope.launch {
            val lookup = dictionaryLookupService.lookupAtOffset(text, clamped)
            if (lookupGeneration.get() != gen) return@launch
            val matchedLen = lookup.entries.firstOrNull()?.matched?.length ?: 1
            _readerState.update { current ->
                current.copy(
                    lookupSheet = current.lookupSheet?.copy(
                        tappedCharIndex = lookup.effectiveOffset,
                        matchedSpanLength = matchedLen,
                        dictionaryEntries = lookup.entries,
                    ),
                )
            }
        }
    }

    fun requestAiTranslationForSheet(forceRefresh: Boolean = false) {
        val sheet = _readerState.value.lookupSheet ?: return
        if (sheet.text.isBlank()) return
        val gen = lookupGeneration.get()
        aiTranslateJob?.cancel()
        aiTranslateJob = viewModelScope.launch {
            val settings = runCatching { translationSettingsRepository.current() }.getOrDefault(translationSettings.value)
            if (!settings.hasApiKey) {
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.NotConfigured)) }
                return@launch
            }
            _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.Loading)) }
            runLlmTranslation(sheet.text, sheet.precedingContext, sheet.followingContext, settings, gen, forceRefresh)
        }
    }

    /**
     * Opens Hoshi's full Yomitan popup for the sheet's text from [word] (or the tapped word) on,
     * with the bubble as the Anki sentence, the book title and the cropped bubble as the picture.
     */
    fun openFullDictionary(word: String?, onReady: (ComicMiningContext) -> Unit) {
        val state = _readerState.value
        val sheet = state.lookupSheet ?: return
        val book = state.book
        val tapped = sheet.tappedCharIndex
        val offset = when {
            word.isNullOrBlank() -> tapped
            tapped != null && sheet.text.regionMatches(tapped, word, 0, word.length) -> tapped
            else -> sheet.text.indexOf(word).takeIf { it >= 0 } ?: tapped
        }
        statistics?.activity()
        viewModelScope.launch {
            val picture = if (book != null && sheet.pictureRegion != null) {
                runCatching {
                    val crop = comicRepository.cropPageForOcr(book, sheet.picturePageIndex ?: state.currentPage, sheet.pictureRegion)
                    try {
                        ankiPictures.write(crop)
                    } finally {
                        crop.recycle()
                    }
                }.getOrNull()
            } else {
                null
            }
            val mining = ComicLookupExtras.miningContext(sheet.text, offset, book?.title, picture?.absolutePath) ?: return@launch
            onReady(mining)
        }
    }

    fun dismissLookupSheet() {
        lookupGeneration.incrementAndGet()
        lookupJob?.cancel()
        wordLookupJob?.cancel()
        aiTranslateJob?.cancel()
        visionJob?.cancel()
        _readerState.update { it.copy(lookupSheet = null) }
    }

    /**
     * Decodes the visible part of each page at zoom resolution (debounced by the screen). Tiles that
     * already cover the view sharply enough are kept, so small pans cost nothing.
     */
    internal fun requestSharpTiles(requests: List<ComicTileRequest>) {
        val pool = decoderPool ?: return
        if (requests.isEmpty()) {
            clearSharpTiles()
            return
        }
        tileJob?.cancel()
        val gen = tileGeneration.incrementAndGet()
        val current = _readerState.value.sharpTiles
        tileJob = viewModelScope.launch {
            val next = mutableListOf<ComicSharpTile>()
            for (request in requests) {
                val decoder = pool.get(request.pageIndex) ?: continue
                val neededPx = request.pageDisplayWidth * request.zoom
                val existing = current.firstOrNull { it.pageIndex == request.pageIndex && !it.bitmap.isRecycled }
                if (existing != null && ComicSharpZoom.tileCovers(
                        tileRegion = existing.region,
                        tilePixelWidth = existing.bitmap.width,
                        visible = request.visible,
                        neededPixelsPerPageWidth = neededPx,
                        sourcePixelsPerPageWidth = decoder.sourceWidth,
                    )
                ) {
                    next += existing
                    continue
                }
                val region = ComicSharpZoom.expand(request.visible, ComicSharpZoom.MARGIN_FRACTION)
                val size = ComicSharpZoom.tileSize(
                    region = region,
                    pageDisplayWidth = request.pageDisplayWidth,
                    pageDisplayHeight = request.pageDisplayHeight,
                    zoom = request.zoom,
                    sourceWidth = decoder.sourceWidth,
                    sourceHeight = decoder.sourceHeight,
                ) ?: continue
                val bitmap = withContext(Dispatchers.IO) {
                    decoder.decodeRegion(region, size.width, size.height, gammaLut)
                } ?: continue
                if (tileGeneration.get() != gen) {
                    bitmap.recycle()
                    next.filter { tile -> current.none { it === tile } }.forEach { it.bitmap.recycle() }
                    return@launch
                }
                next += ComicSharpTile(request.pageIndex, region, bitmap)
            }
            if (tileGeneration.get() != gen) return@launch
            val previous = _readerState.value.sharpTiles
            if (previous.size == next.size && previous.zip(next).all { (a, b) -> a === b }) return@launch
            _readerState.update { it.copy(sharpTiles = next) }
            retireTiles(previous.filter { old -> next.none { it === old } })
        }
    }

    internal fun clearSharpTiles() {
        tileJob?.cancel()
        tileGeneration.incrementAndGet()
        val previous = _readerState.value.sharpTiles
        if (previous.isEmpty()) return
        _readerState.update { it.copy(sharpTiles = emptyList()) }
        retireTiles(previous)
    }

    /** Recycles tiles once Compose has surely drawn the frame that no longer shows them. */
    private fun retireTiles(tiles: List<ComicSharpTile>) {
        if (tiles.isEmpty()) return
        viewModelScope.launch {
            delay(TILE_RECYCLE_DELAY_MS)
            tiles.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        }
    }

    private fun spreadFor(page: Int, book: ComicBookEntry): List<Int> =
        ComicSpreadPlanner.spreadFor(page, book.pageCount, requestedSpreadMode, widePages)

    private fun mokuroPageFor(pageIndex: Int): MokuroPage? =
        activeMokuro?.let { MokuroParser.findPage(it, pageIndex, activeCbzEntries.getOrNull(pageIndex)) }

    private fun cropFor(pageIndex: Int, bitmap: Bitmap, autoCrop: Boolean): ComicRegionRect {
        if (!autoCrop) return ComicSharpZoom.FullPage
        return cropCache.getOrPut(pageIndex) { ComicMarginCrop.detect(bitmap) }
    }

    /** Renders [pageIndex] (or takes it from the cache), notes whether it is wide, and finds its crop. */
    private suspend fun preparePage(book: ComicBookEntry, pageIndex: Int): Bitmap {
        val bitmap = pageCache.get(pageIndex)?.takeIf { !it.isRecycled }
            ?: comicRepository.renderPage(book, pageIndex, gamma = decodedGamma).also { pageCache.put(pageIndex, it) }
        if (ComicSpreadPlanner.isWide(bitmap.width, bitmap.height)) widePages += pageIndex
        if (comicSettingsStore.settings.value.autoCropMargins && !cropCache.containsKey(pageIndex)) {
            val crop = withContext(Dispatchers.Default) { ComicMarginCrop.detect(bitmap) }
            cropCache[pageIndex] = crop
        }
        return bitmap
    }

    /**
     * Shows [requested] (one page, or a spread in reading order). Cached pages show at once;
     * otherwise the old pages stay up when [keepVisible] (gamma change, rotation).
     */
    private fun showSpread(book: ComicBookEntry, requested: List<Int>, keepVisible: Boolean = false) {
        if (requested.isEmpty()) return
        val gen = pageLoadGeneration.incrementAndGet()
        pageJob?.cancel()
        prefetchJob?.cancel()
        clearSharpTiles()
        val anchor = requested.first()
        val cached = requested.mapNotNull { idx -> pageCache.get(idx)?.takeIf { !it.isRecycled }?.let { idx to it } }.toMap()
        if (cached.size == requested.size) {
            finishSpread(book, requested, cached, gen)
            return
        }
        _readerState.update {
            it.copy(
                book = book.copy(currentPage = anchor),
                currentPage = anchor,
                pages = if (keepVisible) it.pages else emptyList(),
                loadingPage = true,
                pageError = null,
            )
        }
        pageJob = viewModelScope.launch {
            try {
                val bitmaps = LinkedHashMap<Int, Bitmap>()
                for (idx in requested) bitmaps[idx] = preparePage(book, idx)
                if (pageLoadGeneration.get() != gen) return@launch
                finishSpread(book, requested, bitmaps, gen)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (pageLoadGeneration.get() != gen) return@launch
                _readerState.update {
                    it.copy(loadingPage = false, pageError = error.message ?: "Failed to render page.")
                }
            }
        }
    }

    private fun finishSpread(book: ComicBookEntry, requested: List<Int>, bitmaps: Map<Int, Bitmap>, gen: Long) {
        bitmaps.forEach { (idx, bitmap) -> if (ComicSpreadPlanner.isWide(bitmap.width, bitmap.height)) widePages += idx }
        // A page just found to be wide splits the pair: show what the plan now puts with the first page.
        val spread = if (requested.size > 1) {
            spreadFor(requested.first(), book).filter { it in bitmaps }.ifEmpty { requested.take(1) }
        } else {
            requested
        }
        val autoCrop = comicSettingsStore.settings.value.autoCropMargins
        val pages = spread.map { idx ->
            val bitmap = bitmaps.getValue(idx)
            ComicShownPage(
                pageIndex = idx,
                bitmap = bitmap,
                crop = cropFor(idx, bitmap, autoCrop),
                mokuroPage = mokuroPageFor(idx),
            )
        }
        val anchor = spread.first()
        _readerState.update {
            it.copy(
                book = book.copy(currentPage = anchor),
                currentPage = anchor,
                pages = pages,
                loadingPage = false,
                pageError = null,
            )
        }
        viewModelScope.launch { runCatching { comicRepository.updateProgress(book.id, anchor) } }
        statistics?.let { stats ->
            stats.pagesShown(pages.map { it.pageIndex to it.mokuroPage })
            saveStatistics()
        }
        prefetchAfter(book, spread.last(), gen)
    }

    private fun prefetchAfter(book: ComicBookEntry, lastShown: Int, generation: Long) {
        val next = lastShown + 1
        if (next >= book.pageCount) return
        prefetchJob = viewModelScope.launch {
            runCatching {
                // Prepare the first page before planning, so a wide one splits the next spread correctly.
                preparePage(book, next)
                for (idx in spreadFor(next, book)) {
                    if (pageLoadGeneration.get() != generation) return@runCatching
                    preparePage(book, idx)
                }
            }
        }
    }

    private fun runLookupAndTranslations(
        text: String,
        before: List<String>,
        after: List<String>,
        gen: Long,
    ) {
        lookupWordAtOffset(0)
        lookupJob = viewModelScope.launch {
            val settings = runCatching { translationSettingsRepository.current() }.getOrDefault(translationSettings.value)
            if (lookupGeneration.get() != gen) return@launch
            if (settings.offlineEnabled) {
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(offlineTranslation = TranslationSectionState.Loading)) }
                runOfflineTranslation(text, settings, gen)
            }
            if (!settings.hasApiKey) {
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.NotConfigured)) }
            } else if (settings.llmEnabled && settings.llmAutoRun) {
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.Loading)) }
                runLlmTranslation(text, before, after, settings, gen, forceRefresh = false)
            }
        }
    }

    private suspend fun runVisionOcr(
        jpegBytes: ByteArray,
        settings: TranslationSettings,
        gen: Long,
    ) {
        _readerState.update { current ->
            current.copy(
                lookupSheet = current.lookupSheet?.copy(
                    visionOcrLoading = true,
                    visionOcrError = null,
                    llmTranslation = TranslationSectionState.Loading,
                ),
            )
        }
        try {
            val apiKey = translationSettingsRepository.decryptApiKey(settings)
                ?: throw IllegalStateException("API key is not configured.")
            val visionResult = visionOcrEngine.recognizeAndTranslate(
                jpegBytes = jpegBytes,
                provider = settings.llmProvider,
                endpointUrl = settings.effectiveEndpointUrl,
                apiKey = apiKey,
                model = settings.llmModel,
                includeGrammarNotes = settings.includeGrammarNotes,
                targetLanguageCode = settings.targetLanguageCode,
            )
            if (lookupGeneration.get() != gen) return
            val llmState = visionResult.visionTranslation?.let { translated ->
                TranslationSectionState.Success(
                    LlmTranslationResult(
                        translation = translated,
                        notes = visionResult.visionNotes,
                        model = visionResult.model ?: settings.llmModel,
                        fromCache = false,
                    ),
                )
            } ?: TranslationSectionState.Idle
            _readerState.update { current ->
                current.copy(
                    lookupSheet = current.lookupSheet?.copy(
                        text = visionResult.text,
                        source = ComicOcrSource.VisionLlm,
                        ocrLoading = false,
                        ocrError = null,
                        visionOcrLoading = false,
                        visionOcrError = null,
                        llmTranslation = llmState,
                    ),
                )
            }
            lookupWordAtOffset(0)
            if (settings.offlineEnabled) {
                runOfflineTranslation(visionResult.text, settings, gen)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (lookupGeneration.get() != gen) return
            val msg = error.message ?: "Vision OCR failed."
            _readerState.update { current ->
                current.copy(
                    lookupSheet = current.lookupSheet?.copy(
                        visionOcrLoading = false,
                        visionOcrError = msg,
                        llmTranslation = TranslationSectionState.Error(msg),
                    ),
                )
            }
        }
    }

    private suspend fun runOfflineTranslation(
        text: String,
        settings: TranslationSettings,
        gen: Long,
    ) {
        val next = try {
            when (val outcome = offlineTranslator.translateIfDownloaded(text, "ja", settings.targetLanguageCode)) {
                is OfflineTranslateOutcome.Translated -> TranslationSectionState.Success(outcome.text)
                OfflineTranslateOutcome.ModelNotDownloaded -> TranslationSectionState.NeedsModelDownload
                OfflineTranslateOutcome.UnsupportedLanguage -> TranslationSectionState.Error("Offline language unsupported.")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            TranslationSectionState.Error(error.message ?: "Offline translation failed.")
        }
        if (lookupGeneration.get() != gen) return
        _readerState.update { current ->
            current.copy(lookupSheet = current.lookupSheet?.copy(offlineTranslation = next))
        }
    }

    private suspend fun runLlmTranslation(
        text: String,
        before: List<String>,
        after: List<String>,
        settings: TranslationSettings,
        gen: Long,
        forceRefresh: Boolean,
    ) {
        val request = TranslationRequest(
            sentence = text,
            precedingContext = before,
            followingContext = after,
            sourceLanguageId = "ja",
        )
        val cacheKey = TranslationCache.cacheKey(
            request = request,
            provider = settings.llmProvider,
            model = settings.llmModel,
            includeGrammarNotes = settings.includeGrammarNotes,
            includeSurroundingContext = settings.includeSurroundingContext,
            targetLanguageCode = settings.targetLanguageCode,
            endpointUrl = settings.effectiveEndpointUrl,
        )
        if (!forceRefresh) {
            val cached = runCatching { translationCache.get(cacheKey) }.getOrNull()
            if (cached != null) {
                if (lookupGeneration.get() != gen) return
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.Success(cached))) }
                return
            }
        }
        try {
            val apiKey = translationSettingsRepository.decryptApiKey(settings)
            if (apiKey.isNullOrBlank()) {
                if (lookupGeneration.get() != gen) return
                _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.NotConfigured)) }
                return
            }
            val result = llmTranslator.translate(
                request = request,
                provider = settings.llmProvider,
                endpointUrl = settings.effectiveEndpointUrl,
                apiKey = apiKey,
                model = settings.llmModel,
                includeGrammarNotes = settings.includeGrammarNotes,
                includeSurroundingContext = settings.includeSurroundingContext,
                targetLanguageCode = settings.targetLanguageCode,
            )
            translationCache.put(cacheKey, result)
            if (lookupGeneration.get() != gen) return
            _readerState.update { it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.Success(result))) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (lookupGeneration.get() != gen) return
            _readerState.update {
                it.copy(lookupSheet = it.lookupSheet?.copy(llmTranslation = TranslationSectionState.Error(error.message ?: "AI translation failed.")))
            }
        }
    }

    /** The reader screen went to the background (false) or came back (true). */
    fun setReaderForeground(foreground: Boolean) {
        if (readerInForeground == foreground) return
        readerInForeground = foreground
        val stats = statistics ?: return
        if (foreground) {
            stats.resume()
        } else {
            stats.pause()
            saveStatistics()
        }
    }

    private suspend fun startStatistics(entry: ComicBookEntry) {
        val sessions = runCatching { statisticsStore.load(entry.id) }.getOrDefault(emptyMap())
        val resetMinutes = runCatching { statisticsStore.resetMinutes() }.getOrDefault(0)
        val stats = ComicReadingAccountant(sessions, resetMinutes, onRolloverSessions = { saveStatistics() })
        statistics = stats
        statisticsBook = entry
        if (readerInForeground) stats.resume()
        statisticsTickJob?.cancel()
        statisticsTickJob = viewModelScope.launch {
            while (true) {
                delay(STATISTICS_TICK_MS)
                statistics?.checkIdle()
                saveStatistics()
            }
        }
    }

    private fun stopStatistics() {
        statisticsTickJob?.cancel()
        statisticsTickJob = null
        statistics?.pause()
        saveStatistics()
        statistics = null
        statisticsBook = null
    }

    /** Saves new reading activity in the app scope, so closing the reader never loses it. */
    private fun saveStatistics() {
        val stats = statistics ?: return
        val book = statisticsBook ?: return
        val sessions = stats.sessionsToSave() ?: return
        appScope.launch {
            runCatching {
                val cover = withContext(Dispatchers.IO) { comicRepository.coverFile(book) }
                statisticsStore.saveTrackedSessions(book.id, book.title, cover, sessions)
            }.onSuccess { saved -> if (statistics === stats) stats.applySavedSessions(saved) }
        }
    }

    override fun onCleared() {
        stopStatistics()
        pageCache.evictAll()
        super.onCleared()
    }

    private companion object {
        const val MAX_OPEN_PAGE_DECODERS = 4
        const val MAX_OPEN_PDF_DECODERS = 2
        const val PAGE_CACHE_BYTES = 24 * 1024 * 1024
        const val TILE_RECYCLE_DELAY_MS = 1_000L
        const val STATISTICS_TICK_MS = 30_000L
    }
}
