package moe.antimony.hoshi.features.comic

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import kotlin.math.abs
import moe.antimony.hoshi.features.reader.ReaderHardwareKeyAction
import moe.antimony.hoshi.features.reader.ReaderNavigationDirection
import moe.antimony.hoshi.features.reader.ReaderSettings
import moe.antimony.hoshi.features.reader.ReaderSwipeDirection
import moe.antimony.hoshi.features.reader.ReaderSwipeGestureTracker
import moe.antimony.hoshi.features.reader.readerHardwareKeyEventForKeyEvent
import moe.antimony.hoshi.features.reader.readerNavigationDirectionForSwipe

/**
 * Page-turn input for the comic reader, following Hoshi's EPUB reader conventions so both readers
 * behave the same on a Boox:
 * - Page Up / Page Down keys always turn pages.
 * - Volume keys turn pages only when Hoshi's "Volume keys turn pages" is on, honoring "Reverse
 *   volume key direction". Otherwise they are left to the system.
 * - Horizontal swipes turn pages past Hoshi's page swipe threshold, the way vertical text does
 *   (swipe right = forward) for right-to-left manga, and the way horizontal text does for LTR.
 */
internal data class ComicKeyResult(
    val consumed: Boolean,
    val direction: ReaderNavigationDirection? = null,
)

internal fun comicKeyResult(
    keyCode: Int,
    action: Int,
    repeatCount: Int,
    settings: ReaderSettings?,
): ComicKeyResult {
    val result = readerHardwareKeyEventForKeyEvent(
        keyCode = keyCode,
        action = action,
        repeatCount = repeatCount,
        settings = settings ?: ReaderSettings(),
        sasayakiEnabled = false,
        hasSasayakiAudio = false,
    )
    val direction = (result.action as? ReaderHardwareKeyAction.ReaderNavigation)?.direction
    return ComicKeyResult(consumed = result.consumed, direction = direction)
}

internal fun comicSwipeDirection(swipe: ReaderSwipeDirection, rightToLeft: Boolean): ReaderNavigationDirection =
    readerNavigationDirectionForSwipe(isVerticalWriting = rightToLeft, swipeDirection = swipe)

/** Edge tap zones (a comic-only option; Hoshi's EPUB reader turns pages by swipe only). */
internal fun comicTapZoneDirection(fractionX: Float, rightToLeft: Boolean): ReaderNavigationDirection? = when {
    fractionX < EDGE_TAP_FRACTION -> if (rightToLeft) ReaderNavigationDirection.Forward else ReaderNavigationDirection.Backward
    fractionX > 1f - EDGE_TAP_FRACTION -> if (rightToLeft) ReaderNavigationDirection.Backward else ReaderNavigationDirection.Forward
    else -> null
}

private const val EDGE_TAP_FRACTION = 0.28f

/**
 * Watches single-finger gestures without consuming them (taps, pans and pinches still reach the
 * other detectors) and reports a page swipe. Mostly-vertical drags never count, so Fit Width
 * scrolling is safe.
 */
internal suspend fun PointerInputScope.detectComicPageSwipes(
    thresholdPx: Float,
    onSwipe: (ReaderSwipeDirection) -> Unit,
) {
    if (thresholdPx <= 0f) return
    val tracker = ReaderSwipeGestureTracker(minDistance = thresholdPx)
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        tracker.onDown(down.position.x, down.position.y, down.uptimeMillis)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.size > 1) {
                tracker.onAdditionalPointerDown()
                break
            }
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                tracker.onUp(change.position.x, change.position.y, change.uptimeMillis)
                break
            }
            val result = tracker.onMove(change.position.x, change.position.y, change.uptimeMillis)
            val dx = change.position.x - down.position.x
            val dy = change.position.y - down.position.y
            if (abs(dx) <= abs(dy)) continue
            when (result) {
                ReaderSwipeGestureTracker.Result.LeftSwipe -> onSwipe(ReaderSwipeDirection.Left)
                ReaderSwipeGestureTracker.Result.RightSwipe -> onSwipe(ReaderSwipeDirection.Right)
                else -> Unit
            }
        }
    }
}
