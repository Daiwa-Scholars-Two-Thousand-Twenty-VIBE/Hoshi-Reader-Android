package moe.antimony.hoshi.features.comic

import android.os.Build
import android.util.Log
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalView
import java.lang.reflect.Method
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The e-ink calls the comic reader needs. Every method must be safe to call on any device. */
internal interface ComicEinkPanel<in V> {
    /** True only on a device where the refresh calls were found. */
    val isSupported: Boolean

    /** Switch to a fast, low-quality waveform (DU) until [endFastMode]. */
    fun beginFastMode()

    fun endFastMode()

    /** Grey-quality redraw of the view (GC16, partial): restores tones after fast mode. */
    fun qualityRefresh(view: V)

    /** Full flashing redraw (GC16, full): clears ghosting. */
    fun fullRefresh(view: V)
}

/**
 * Onyx Boox refresh control through the firmware's own hidden methods, found by reflection so
 * there is no SDK dependency and nothing happens on other phones:
 *
 * - `android.view.View.refreshScreen(x, y, w, h, mode)`: one-shot redraw. Used by KOReader's
 *   OnyxEPDController (which lists the Go 7), Readest and Storyteller.
 * - `android.onyx.ViewUpdateHelper.applyTransientUpdate(int)` / `clearTransientUpdate(boolean)`
 *   with the `UI_DU_MODE` constant: what Onyx's own SDK (onyxsdk-device, SDMDevice) calls for
 *   `EpdController.applyTransientUpdate(UpdateMode.DU)`.
 *
 * Untested on a device: written from those sources without a Boox to run on. Off by default.
 */
internal object OnyxEinkPanel : ComicEinkPanel<View> {
    private const val TAG = "ShioriEink"

    /** EINK_WAVEFORM_UPDATE_FULL (32) + EINK_WAVEFORM_MODE_GC16 (2), as in KOReader/Readest. */
    private const val WAVEFORM_FULL_GC16 = 34

    /** EINK_WAVEFORM_UPDATE_PARTIAL (0) + EINK_WAVEFORM_MODE_GC16 (2). */
    private const val WAVEFORM_PARTIAL_GC16 = 2

    val isOnyxDevice: Boolean by lazy {
        Build.MANUFACTURER.equals("onyx", ignoreCase = true) || Build.BRAND.equals("onyx", ignoreCase = true)
    }

    private val refreshScreen: Method? by lazy {
        if (!isOnyxDevice) return@lazy null
        try {
            View::class.java.getMethod(
                "refreshScreen",
                Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE,
            )
        } catch (error: Throwable) {
            Log.d(TAG, "refreshScreen unavailable: $error")
            null
        }
    }

    private class TransientUpdate(val apply: Method, val clear: Method, val duMode: Int)

    private val transientUpdate: TransientUpdate? by lazy {
        if (!isOnyxDevice) return@lazy null
        try {
            val helper = Class.forName("android.onyx.ViewUpdateHelper")
            TransientUpdate(
                apply = helper.getMethod("applyTransientUpdate", Integer.TYPE),
                clear = helper.getMethod("clearTransientUpdate", java.lang.Boolean.TYPE),
                duMode = helper.getField("UI_DU_MODE").getInt(null),
            )
        } catch (error: Throwable) {
            Log.d(TAG, "transient update unavailable: $error")
            null
        }
    }

    override val isSupported: Boolean
        get() = runCatching { refreshScreen != null }.getOrDefault(false)

    override fun beginFastMode() {
        val update = runCatching { transientUpdate }.getOrNull() ?: return
        runCatching { update.apply.invoke(null, update.duMode) }
            .onFailure { Log.d(TAG, "applyTransientUpdate failed: $it") }
    }

    override fun endFastMode() {
        val update = runCatching { transientUpdate }.getOrNull() ?: return
        runCatching { update.clear.invoke(null, true) }
            .onFailure { Log.d(TAG, "clearTransientUpdate failed: $it") }
    }

    override fun qualityRefresh(view: View) = refresh(view, WAVEFORM_PARTIAL_GC16)

    override fun fullRefresh(view: View) = refresh(view, WAVEFORM_FULL_GC16)

    private fun refresh(view: View, mode: Int) {
        val method = runCatching { refreshScreen }.getOrNull() ?: return
        if (view.width <= 0 || view.height <= 0) return
        runCatching { method.invoke(view, 0, 0, view.width, view.height, mode) }
            .onFailure { Log.d(TAG, "refreshScreen failed: $it") }
    }
}

/** Counts page turns and says when a full refresh is due. [every] 0 turns it off. */
internal class EinkFullRefreshCounter(every: Int) {
    var every: Int = every.coerceAtLeast(0)
        set(value) {
            field = value.coerceAtLeast(0)
            if (turns >= field) turns = 0
        }
    private var turns = 0

    fun onPageTurn(): Boolean {
        if (every <= 0) return false
        turns++
        if (turns >= every) {
            turns = 0
            return true
        }
        return false
    }

    fun reset() {
        turns = 0
    }
}

/** What the reader does on the panel, decided from settings and events. Pure enough to unit test. */
internal class ComicEinkRefreshController<V>(
    private val panel: ComicEinkPanel<V>,
) {
    private val counter = EinkFullRefreshCounter(0)
    private var enabled = false
    private var fastPageTurns = false
    private var gestureFast = false
    private var pageTurnFast = false

    fun configure(settings: ComicReaderSettings) {
        enabled = settings.einkRefreshControl && panel.isSupported
        fastPageTurns = settings.einkFastPageTurns
        counter.every = settings.einkFullRefreshEvery
        if (!enabled) {
            if (gestureFast || pageTurnFast) panel.endFastMode()
            gestureFast = false
            pageTurnFast = false
        }
    }

    /** Called on every pan / zoom change. */
    fun onPanZoom() {
        if (!enabled || gestureFast) return
        if (!pageTurnFast) panel.beginFastMode()
        gestureFast = true
    }

    /** Called once the pan / zoom gesture has settled. */
    fun onPanZoomSettled(view: V) {
        if (!gestureFast) return
        gestureFast = false
        if (!pageTurnFast) {
            panel.endFastMode()
            panel.qualityRefresh(view)
        }
    }

    /** Called just before the reader asks for another page. */
    fun beforePageTurn() {
        if (!enabled || !fastPageTurns || pageTurnFast) return
        if (!gestureFast) panel.beginFastMode()
        pageTurnFast = true
    }

    /** Called once a different page is drawn. */
    fun onPageShown(view: V) {
        if (!enabled) return
        val fullDue = counter.onPageTurn()
        if (pageTurnFast) {
            pageTurnFast = false
            if (!gestureFast) panel.endFastMode()
            if (fullDue) panel.fullRefresh(view) else panel.qualityRefresh(view)
        } else if (fullDue) {
            panel.fullRefresh(view)
        }
    }
}

/** Screen-side hooks for [ComicEinkRefreshController]. All calls are no-ops when refresh control is off. */
internal class ComicEinkRefreshHandle(
    private val controller: ComicEinkRefreshController<View>,
    private val scope: CoroutineScope,
    private val view: View,
) {
    private var settleJob: Job? = null

    fun onPanZoom() {
        controller.onPanZoom()
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(SETTLE_MS)
            controller.onPanZoomSettled(view)
        }
    }

    fun beforePageTurn() = controller.beforePageTurn()

    internal fun onPageShown() = controller.onPageShown(view)

    companion object {
        const val SETTLE_MS = 300L

        /** Lets the new page reach the panel before asking for a quality or full redraw. */
        const val PAGE_DRAW_DELAY_MS = 150L
    }
}

/**
 * Wires Onyx refresh control into the reader. [shownPage] is the page index now drawn; a change
 * counts as a page turn. Returns hooks for gestures and page turns.
 */
@Composable
internal fun rememberComicEinkRefresh(
    settings: ComicReaderSettings,
    shownPage: Int?,
    panel: ComicEinkPanel<View> = OnyxEinkPanel,
): ComicEinkRefreshHandle {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val controller = remember(panel) { ComicEinkRefreshController(panel) }
    SideEffect { controller.configure(settings) }
    val handle = remember(controller, scope, view) { ComicEinkRefreshHandle(controller, scope, view) }
    val lastShown = remember { intArrayOf(-1) }
    LaunchedEffect(shownPage) {
        val page = shownPage ?: return@LaunchedEffect
        val previous = lastShown[0]
        lastShown[0] = page
        if (previous < 0 || previous == page) return@LaunchedEffect
        delay(ComicEinkRefreshHandle.PAGE_DRAW_DELAY_MS)
        handle.onPageShown()
    }
    return handle
}
