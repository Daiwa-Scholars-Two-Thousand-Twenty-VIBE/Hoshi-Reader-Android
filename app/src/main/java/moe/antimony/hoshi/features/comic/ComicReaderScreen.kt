package moe.antimony.hoshi.features.comic

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.dictionary.ProcessTextLookupActivity
import moe.antimony.hoshi.features.reader.ReaderBottomPanel
import moe.antimony.hoshi.features.reader.ReaderSheetCard
import moe.antimony.hoshi.features.reader.ReaderSheetErrorMessage
import moe.antimony.hoshi.features.reader.ReaderSheetTheme
import moe.antimony.hoshi.features.reader.readerSheetStyle
import moe.antimony.hoshi.features.translation.TranslationSectionState
import moe.antimony.hoshi.features.translation.TranslationSettings
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.HoshiOutlinedButton
import moe.antimony.hoshi.ui.theme.LocalHoshiEInkMode
import moe.antimony.hoshi.ui.theme.hoshiContainerBorder
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

@Composable
internal fun ComicReaderScreen(
    comicId: String,
    onClose: () -> Unit,
    onReaderKeyEventHandlerChange: (((KeyEvent) -> Boolean)?) -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: ComicViewModel = hiltViewModel(),
) {
    val state by viewModel.readerState.collectAsStateWithLifecycle()
    val translationSettings by viewModel.translationSettings.collectAsStateWithLifecycle()
    val comicSettings by viewModel.comicSettings.collectAsStateWithLifecycle()
    val eink = rememberComicEinkRefresh(
        settings = comicSettings,
        shownPage = state.currentPage.takeIf { state.pageBitmap != null },
    )
    val turnNext = {
        eink.beforePageTurn()
        viewModel.nextPage()
    }
    val turnPrevious = {
        eink.beforePageTurn()
        viewModel.previousPage()
    }
    val currentState by rememberUpdatedState(state)

    LaunchedEffect(comicId) {
        viewModel.openBook(comicId)
    }

    DisposableEffect(Unit) {
        onDispose {
            onReaderKeyEventHandlerChange(null)
            viewModel.closeBook()
        }
    }

        // Wire Boox physical page-turn and volume keys cleanly.
    DisposableEffect(onReaderKeyEventHandlerChange) {
        onReaderKeyEventHandlerChange { event ->
            if (currentState.lookupSheet != null || currentState.ocrSelectionMode || currentState.displaySheetVisible) {
                return@onReaderKeyEventHandlerChange false
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turnNext()
                    true
                }
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turnPrevious()
                    true
                }
                else -> false
            }
        }
        onDispose { onReaderKeyEventHandlerChange(null) }
    }

    BackHandler {
        when {
            state.lookupSheet != null -> viewModel.dismissLookupSheet()
            state.displaySheetVisible -> viewModel.dismissDisplaySheet()
            state.ocrSelectionMode -> viewModel.toggleOcrSelectionMode()
            else -> onClose()
        }
    }

    var zoom by remember(state.currentPage, state.book?.fitMode) { mutableFloatStateOf(1f) }
    var pan by remember(state.currentPage, state.book?.fitMode) { mutableStateOf(Offset.Zero) }
    var dragStart by remember(state.currentPage, state.ocrSelectionMode) { mutableStateOf<Offset?>(null) }
    var dragEnd by remember(state.currentPage, state.ocrSelectionMode) { mutableStateOf<Offset?>(null) }

    val book = state.book
    val bitmap = state.pageBitmap
    val density = LocalDensity.current
    val eInkMode = LocalHoshiEInkMode.current
    val overlayOutline = comicOverlayOutlineColor()

    ReaderSheetTheme {
        ComicEInkScope {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(Color.White),
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                    val containerHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

                    val imageBounds = remember(bitmap, containerWidthPx, containerHeightPx, book?.fitMode) {
                        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
                            ImageDisplayRect(0f, 0f, containerWidthPx, containerHeightPx)
                        } else {
                            computeImageDisplayRect(
                                imageWidth = bitmap.width.toFloat(),
                                imageHeight = bitmap.height.toFloat(),
                                containerWidth = containerWidthPx,
                                containerHeight = containerHeightPx,
                                fitWidth = book?.fitMode == ComicFitMode.FitWidth,
                            )
                        }
                    }

                    // Start FitWidth tall pages aligned at the top edge instead of vertically centered.
                    LaunchedEffect(state.currentPage, book?.fitMode, imageBounds) {
                        if (zoom <= 1.02f) {
                            val initialTopPan = ((imageBounds.height - containerHeightPx) / 2f).coerceAtLeast(0f)
                            pan = Offset(0f, initialTopPan)
                        }
                    }

                    // Sharp zoom: once the gesture settles, decode the visible part at screen resolution.
                    LaunchedEffect(bitmap, zoom, pan, imageBounds, state.currentPage) {
                        val base = bitmap
                        if (base == null || base.isRecycled ||
                            !ComicSharpZoom.needsSharpTile(zoom, base.width, imageBounds.width)
                        ) {
                            viewModel.clearSharpTiles()
                            return@LaunchedEffect
                        }
                        delay(ComicSharpZoom.DEBOUNCE_MS)
                        val visible = ComicSharpZoom.visibleRegion(
                            imageBounds = imageBounds,
                            containerWidth = containerWidthPx,
                            containerHeight = containerHeightPx,
                            zoom = zoom,
                            panX = pan.x,
                            panY = pan.y,
                        ) ?: return@LaunchedEffect
                        viewModel.requestSharpTiles(
                            listOf(
                                ComicTileRequest(
                                    pageIndex = state.currentPage,
                                    visible = visible,
                                    pageDisplayWidth = imageBounds.width,
                                    pageDisplayHeight = imageBounds.height,
                                    zoom = zoom,
                                ),
                            ),
                        )
                    }

                    // Main page canvas
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(state.ocrSelectionMode, book?.readingDirection, zoom, imageBounds) {
                                if (state.ocrSelectionMode) return@pointerInput
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (zoom > 1.05f) {
                                            zoom = 1f
                                            val initialTopPan = ((imageBounds.height - containerHeightPx) / 2f).coerceAtLeast(0f)
                                            pan = Offset(0f, initialTopPan)
                                        } else {
                                            zoom = 2f
                                        }
                                    },
                                    onTap = { offset ->
                                        if (zoom > 1.05f) {
                                            viewModel.toggleChrome()
                                            return@detectTapGestures
                                        }
                                        val fractionX = offset.x / size.width.coerceAtLeast(1)
                                        val isRtl = book?.readingDirection != ComicReadingDirection.Ltr
                                        when {
                                            fractionX < 0.28f -> if (isRtl) turnNext() else turnPrevious()
                                            fractionX > 0.72f -> if (isRtl) turnPrevious() else turnNext()
                                            else -> viewModel.toggleChrome()
                                        }
                                    },
                                )
                            }
                            .pointerInput(state.ocrSelectionMode, imageBounds, containerWidthPx, containerHeightPx) {
                                if (state.ocrSelectionMode) return@pointerInput
                                detectTransformGestures { _, panChange, zoomChange, _ ->
                                    eink.onPanZoom()
                                    val nextZoom = (zoom * zoomChange).coerceIn(1f, 3.5f)
                                    zoom = nextZoom
                                    val maxX = ((imageBounds.width * nextZoom - containerWidthPx) / 2f).coerceAtLeast(0f)
                                    val maxY = ((imageBounds.height * nextZoom - containerHeightPx) / 2f).coerceAtLeast(0f)
                                    pan = Offset(
                                        x = (pan.x + panChange.x).coerceIn(-maxX, maxX),
                                        y = (pan.y + panChange.y).coerceIn(-maxY, maxY),
                                    )
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.pageError != null) {
                            Box(Modifier.padding(24.dp)) {
                                ReaderSheetErrorMessage(state.pageError ?: "")
                            }
                        } else if (bitmap != null && !bitmap.isRecycled) {
                            val drawnWidthDp = with(density) { imageBounds.width.toDp() }
                            val drawnHeightDp = with(density) { imageBounds.height.toDp() }
                            Box(
                                modifier = Modifier
                                    .requiredSize(width = drawnWidthDp, height = drawnHeightDp)
                                    .graphicsLayer(
                                        scaleX = zoom,
                                        scaleY = zoom,
                                        translationX = pan.x,
                                        translationY = pan.y,
                                    ),
                            ) {
                                ComicPageCanvas(
                                    bitmap = bitmap,
                                    tiles = state.sharpTiles.filter { it.pageIndex == state.currentPage },
                                    modifier = Modifier.fillMaxSize(),
                                    contrast = state.pageTone.contrast,
                                )
                                // Mokuro interactive speech-bubble overlays stay locked to the page across pan and zoom.
                                val mokuroPage = state.mokuroPage
                                if (mokuroPage != null && state.showMokuroOverlays && !state.ocrSelectionMode) {
                                    val imgW = if (mokuroPage.imgWidth > 0) mokuroPage.imgWidth else bitmap.width
                                    val imgH = if (mokuroPage.imgHeight > 0) mokuroPage.imgHeight else bitmap.height
                                    mokuroPage.blocks.forEachIndexed { idx, block ->
                                        val rect = block.normalizedRect(imgW, imgH) ?: return@forEachIndexed
                                        val leftPx = rect.left * imageBounds.width
                                        val topPx = rect.top * imageBounds.height
                                        val wDp = with(density) { (rect.width * imageBounds.width).toDp() }
                                        val hDp = with(density) { (rect.height * imageBounds.height).toDp() }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                                                .size(width = wDp.coerceAtLeast(16.dp), height = hDp.coerceAtLeast(16.dp))
                                                .border(1.dp, overlayOutline, RoundedCornerShape(3.dp))
                                                .clickable { viewModel.openMokuroBlock(idx) },
                                        )
                                    }
                                }
                            }
                        } else if (state.loadingPage) {
                            ComicBusyIndicator()
                        }
                    }

                    // Drag-a-box OCR selection overlay (inverts zoom & pan so zoomed-in crops hit the exact text)
                    if (state.ocrSelectionMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(imageBounds, zoom, pan, containerWidthPx, containerHeightPx) {
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            dragStart = start
                                            dragEnd = start
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            dragEnd = change.position
                                        },
                                        onDragCancel = {
                                            dragStart = null
                                            dragEnd = null
                                        },
                                        onDragEnd = {
                                            val s = dragStart
                                            val e = dragEnd
                                            dragStart = null
                                            dragEnd = null
                                            if (s != null && e != null && imageBounds.width > 1f && imageBounds.height > 1f) {
                                                val region = mapScreenBoxToNormalizedRegion(
                                                    startX = s.x,
                                                    startY = s.y,
                                                    endX = e.x,
                                                    endY = e.y,
                                                    imageBounds = imageBounds,
                                                    containerWidth = containerWidthPx,
                                                    containerHeight = containerHeightPx,
                                                    zoom = zoom,
                                                    panX = pan.x,
                                                    panY = pan.y,
                                                )
                                                if (region.isMeaningful()) {
                                                    viewModel.runRegionOcr(region)
                                                }
                                            }
                                        },
                                    )
                                },
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val s = dragStart
                                val e = dragEnd
                                if (s != null && e != null) {
                                    val topLeft = Offset(minOf(s.x, e.x), minOf(s.y, e.y))
                                    val boxSize = Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                                    if (!eInkMode) {
                                        drawRect(
                                            color = Color.White.copy(alpha = 0.25f),
                                            topLeft = topLeft,
                                            size = boxSize,
                                        )
                                    }
                                    drawRect(
                                        color = Color.White,
                                        topLeft = topLeft,
                                        size = boxSize,
                                        style = Stroke(width = 6f),
                                    )
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = topLeft,
                                        size = boxSize,
                                        style = Stroke(width = 3f),
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 12.dp),
                                shape = RoundedCornerShape(24.dp),
                                color = hoshiSurfaces.overlay,
                                border = hoshiContainerBorder(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = stringResource(R.string.comic_ocr_drag_hint),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    TextButton(onClick = viewModel::toggleOcrSelectionMode) {
                                        Text(stringResource(R.string.action_cancel))
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating compact OCR button when chrome is hidden so OCR is always 1 tap away on Boox
                if (!state.chromeVisible && !state.ocrSelectionMode && state.lookupSheet == null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(16.dp),
                        shape = RoundedCornerShape(24.dp),
                        color = hoshiSurfaces.overlay,
                        border = hoshiContainerBorder(),
                    ) {
                        IconButton(onClick = viewModel::toggleOcrSelectionMode) {
                            Icon(
                                imageVector = Icons.Rounded.CropFree,
                                contentDescription = stringResource(R.string.comic_ocr_region_action),
                            )
                        }
                    }
                }

                // Top and bottom reader chrome
                if (state.chromeVisible && !state.ocrSelectionMode) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(),
                        color = hoshiSurfaces.overlay,
                        border = hoshiContainerBorder(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onClose) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                            Text(
                                text = book?.title.orEmpty(),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = viewModel::toggleOcrSelectionMode) {
                                Icon(
                                    imageVector = Icons.Rounded.CropFree,
                                    contentDescription = stringResource(R.string.comic_ocr_region_action),
                                )
                            }
                            if (book?.hasMokuro == true) {
                                IconButton(onClick = viewModel::toggleMokuroOverlays) {
                                    Icon(
                                        imageVector = if (state.showMokuroOverlays) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
                                        contentDescription = stringResource(R.string.comic_toggle_mokuro),
                                    )
                                }
                            }
                            IconButton(onClick = viewModel::toggleFitMode) {
                                Icon(
                                    imageVector = Icons.Rounded.FitScreen,
                                    contentDescription = stringResource(R.string.comic_toggle_fit),
                                )
                            }
                            IconButton(onClick = viewModel::toggleDisplaySheet) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = stringResource(R.string.comic_display_title),
                                )
                            }
                            IconButton(onClick = viewModel::toggleReadingDirection) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapHoriz,
                                    contentDescription = stringResource(R.string.comic_toggle_direction),
                                )
                            }
                        }
                    }

                    if (book != null && book.pageCount > 1) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                            color = hoshiSurfaces.overlay,
                            border = hoshiContainerBorder(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                            ) {
                                var sliderPage by remember(state.currentPage) { mutableFloatStateOf(state.currentPage.toFloat()) }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(R.string.comic_page_progress, sliderPage.roundToInt() + 1, book.pageCount),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        text = if (book.readingDirection == ComicReadingDirection.Rtl) "RTL" else "LTR",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                                Slider(
                                    value = sliderPage,
                                    onValueChange = { sliderPage = it },
                                    onValueChangeFinished = {
                                        eink.beforePageTurn()
                                        viewModel.goToPage(sliderPage.roundToInt())
                                    },
                                    valueRange = 0f..(book.pageCount - 1).toFloat(),
                                )
                            }
                        }
                    }
                }

                // Lookup + Yomitan + Translation bottom sheet
                if (state.displaySheetVisible) {
                    ComicDisplaySheet(
                        state = state,
                        settings = comicSettings,
                        showEinkRefresh = OnyxEinkPanel.isSupported || comicSettings.einkRefreshControl,
                        onSettingsChange = viewModel::updateComicSettings,
                        onPreviewTone = viewModel::previewPageTone,
                        onCommitTone = viewModel::commitPageTone,
                        onToneForBookOnly = viewModel::setToneForBookOnly,
                        onResetTone = viewModel::resetPageTone,
                        onDismiss = viewModel::dismissDisplaySheet,
                    )
                }

                state.lookupSheet?.let { sheet ->
                    ComicLookupSheet(
                        sheet = sheet,
                        settings = translationSettings,
                        onTapCharOffset = viewModel::lookupWordAtOffset,
                        onRunVisionOcr = viewModel::runVisionOcrOnLastRegion,
                        onRequestAiTranslation = viewModel::requestAiTranslationForSheet,
                        onDismiss = viewModel::dismissLookupSheet,
                    )
                }
            }
        }
    }
}

@Composable
private fun ComicLookupSheet(
    sheet: ComicLookupSheetState,
    settings: TranslationSettings,
    onTapCharOffset: (Int) -> Unit,
    onRunVisionOcr: () -> Unit,
    onRequestAiTranslation: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sourceLabel = when (sheet.source) {
        ComicOcrSource.Mokuro -> stringResource(R.string.comic_source_mokuro)
        ComicOcrSource.MlKitOffline -> stringResource(R.string.comic_source_mlkit)
        ComicOcrSource.VisionLlm -> stringResource(R.string.comic_source_vision_ai)
    }

    ReaderBottomPanel(
        sheetStyle = readerSheetStyle(),
        onDismiss = onDismiss,
        allowHalfHeight = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sourceLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (sheet.text.isNotBlank()) {
                IconButton(onClick = { copyComicText(context, sheet.text) }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.translation_copy))
                }
                IconButton(
                    onClick = {
                        val lookupText = sheet.dictionaryEntries.firstOrNull()?.matched?.takeIf { it.isNotBlank() }
                            ?: sheet.text
                        launchHoshiYomitanOverlay(context, lookupText)
                    },
                ) {
                    Icon(Icons.Rounded.MenuBook, contentDescription = stringResource(R.string.comic_open_full_dictionary))
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_back))
            }
        }
        HorizontalDivider(color = hoshiSurfaces.divider)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(vertical = 8.dp),
        ) {
            // Extracted Japanese text (tap any character to look up in Hoshi's Yomitan dictionary)
            ReaderSheetCard {
                Text(
                    text = stringResource(R.string.comic_tap_word_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = hoshiSurfaces.muted,
                )
                Spacer(Modifier.height(6.dp))
                when {
                    sheet.ocrLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ComicBusyIndicator(size = 18.dp, strokeWidth = 2.dp)
                            Text(stringResource(R.string.comic_ocr_running), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    sheet.text.isNotBlank() -> {
                        val annotated = remember(sheet.text, sheet.tappedCharIndex, sheet.matchedSpanLength) {
                            buildAnnotatedString {
                                append(sheet.text)
                                val start = sheet.tappedCharIndex
                                if (start != null && start in sheet.text.indices) {
                                    val end = (start + sheet.matchedSpanLength.coerceAtLeast(1)).coerceAtMost(sheet.text.length)
                                    addStyle(
                                        SpanStyle(
                                            fontWeight = FontWeight.Bold,
                                            textDecoration = TextDecoration.Underline,
                                        ),
                                        start,
                                        end,
                                    )
                                }
                            }
                        }
                        var layoutResult by remember(sheet.text) { mutableStateOf<TextLayoutResult?>(null) }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.titleMedium,
                            onTextLayout = { layoutResult = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .pointerInput(sheet.text) {
                                    detectTapGestures { pos ->
                                        val offset = layoutResult?.getOffsetForPosition(pos) ?: return@detectTapGestures
                                        onTapCharOffset(offset)
                                    }
                                },
                        )
                    }
                    sheet.ocrError != null -> {
                        ReaderSheetErrorMessage(sheet.ocrError)
                    }
                }
                if (sheet.cropRegion != null) {
                    Spacer(Modifier.height(10.dp))
                    HoshiOutlinedButton(
                        onClick = onRunVisionOcr,
                        enabled = !sheet.visionOcrLoading && settings.hasApiKey,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (sheet.visionOcrLoading) {
                            ComicBusyIndicator(size = 16.dp, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.comic_vision_ocr_running))
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.comic_vision_ocr_action))
                        }
                    }
                    sheet.visionOcrError?.let { err ->
                        Spacer(Modifier.height(6.dp))
                        ReaderSheetErrorMessage(err)
                    }
                }
            }

            // Inline Yomitan Dictionary matches for the tapped word
            if (sheet.dictionaryEntries.isNotEmpty()) {
                ReaderSheetCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.comic_yomitan_section_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                val target = sheet.dictionaryEntries.firstOrNull()?.matched ?: sheet.text
                                launchHoshiYomitanOverlay(context, target)
                            },
                        ) {
                            Text(stringResource(R.string.comic_open_full_dictionary))
                        }
                    }
                    sheet.dictionaryEntries.take(4).forEachIndexed { idx, entry ->
                        if (idx > 0) {
                            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = hoshiSurfaces.divider)
                        }
                        val header = if (entry.reading.isNotBlank() && entry.reading != entry.expression) {
                            "${entry.expression} 【${entry.reading}】"
                        } else {
                            entry.expression
                        }
                        Text(
                            text = header,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        entry.definitions.take(2).forEach { (dictName, def) ->
                            Text(
                                text = "[$dictName] $def",
                                style = MaterialTheme.typography.bodySmall,
                                color = hoshiSurfaces.muted,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // AI Translation + Grammar Notes
            if (sheet.text.isNotBlank()) {
                ReaderSheetCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.translation_ai_section_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (sheet.llmTranslation is TranslationSectionState.Success) {
                            IconButton(
                                onClick = { onRequestAiTranslation(true) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.translation_refresh),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    when (val llm = sheet.llmTranslation) {
                        TranslationSectionState.Idle -> {
                            HoshiButton(
                                onClick = { onRequestAiTranslation(false) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.translation_translate_with_ai))
                            }
                        }
                        TranslationSectionState.Loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ComicBusyIndicator(size = 18.dp, strokeWidth = 2.dp)
                                Text(stringResource(R.string.translation_loading_ai), color = hoshiSurfaces.muted)
                            }
                        }
                        is TranslationSectionState.Success -> {
                            SelectionContainer {
                                Column {
                                    Text(llm.value.translation, style = MaterialTheme.typography.bodyLarge)
                                    llm.value.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = hoshiSurfaces.divider)
                                        Text(
                                            text = stringResource(R.string.translation_grammar_notes_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = hoshiSurfaces.muted,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(notes, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                        TranslationSectionState.NotConfigured -> {
                            Text(
                                text = stringResource(R.string.translation_ai_not_configured_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = hoshiSurfaces.muted,
                            )
                        }
                        TranslationSectionState.NeedsModelDownload -> Unit
                        is TranslationSectionState.Error -> {
                            ReaderSheetErrorMessage(llm.message)
                            TextButton(onClick = { onRequestAiTranslation(true) }) {
                                Text(stringResource(R.string.settings_retry))
                            }
                        }
                    }
                }
            }

            // Offline ML Kit Translation
            if (settings.offlineEnabled && sheet.offlineTranslation != TranslationSectionState.Idle) {
                ReaderSheetCard {
                    Text(
                        text = stringResource(R.string.translation_offline_section_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    when (val offline = sheet.offlineTranslation) {
                        TranslationSectionState.Loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ComicBusyIndicator(size = 16.dp, strokeWidth = 2.dp)
                                Text(stringResource(R.string.translation_loading_offline), color = hoshiSurfaces.muted)
                            }
                        }
                        is TranslationSectionState.Success -> {
                            SelectionContainer {
                                Text(offline.value, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        TranslationSectionState.NeedsModelDownload -> {
                            Text(
                                text = stringResource(R.string.translation_offline_model_missing_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = hoshiSurfaces.muted,
                            )
                        }
                        is TranslationSectionState.Error -> ReaderSheetErrorMessage(offline.message)
                        else -> Unit
                    }
                }
            }
        }
    }
}

internal data class ImageDisplayRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

internal fun computeImageDisplayRect(
    imageWidth: Float,
    imageHeight: Float,
    containerWidth: Float,
    containerHeight: Float,
    fitWidth: Boolean,
): ImageDisplayRect {
    if (imageWidth <= 0f || imageHeight <= 0f || containerWidth <= 0f || containerHeight <= 0f) {
        return ImageDisplayRect(0f, 0f, containerWidth, containerHeight)
    }
    val scale = if (fitWidth) {
        containerWidth / imageWidth
    } else {
        minOf(containerWidth / imageWidth, containerHeight / imageHeight)
    }
    val drawnW = imageWidth * scale
    val drawnH = imageHeight * scale
    return ImageDisplayRect(
        left = (containerWidth - drawnW) / 2f,
        top = (containerHeight - drawnH) / 2f,
        width = drawnW,
        height = drawnH,
    )
}

internal fun mapScreenBoxToNormalizedRegion(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    imageBounds: ImageDisplayRect,
    containerWidth: Float,
    containerHeight: Float,
    zoom: Float,
    panX: Float,
    panY: Float,
): ComicRegionRect {
    val safeZoom = zoom.coerceAtLeast(0.01f)
    val cx = containerWidth / 2f
    val cy = containerHeight / 2f
    val x1 = (minOf(startX, endX) - cx - panX) / safeZoom + cx
    val y1 = (minOf(startY, endY) - cy - panY) / safeZoom + cy
    val x2 = (maxOf(startX, endX) - cx - panX) / safeZoom + cx
    val y2 = (maxOf(startY, endY) - cy - panY) / safeZoom + cy
    val w = imageBounds.width.coerceAtLeast(1f)
    val h = imageBounds.height.coerceAtLeast(1f)
    return ComicRegionRect(
        left = ((x1 - imageBounds.left) / w).coerceIn(0f, 1f),
        top = ((y1 - imageBounds.top) / h).coerceIn(0f, 1f),
        right = ((x2 - imageBounds.left) / w).coerceIn(0f, 1f),
        bottom = ((y2 - imageBounds.top) / h).coerceIn(0f, 1f),
    )
}

private fun copyComicText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Comic OCR Text", text))
}

private fun launchHoshiYomitanOverlay(context: Context, text: String) {
    val intent = Intent(context, ProcessTextLookupActivity::class.java).apply {
        action = Intent.ACTION_PROCESS_TEXT
        type = "text/plain"
        putExtra(Intent.EXTRA_PROCESS_TEXT, text)
    }
    runCatching { context.startActivity(intent) }
}
