package moe.antimony.hoshi.features.comic

import android.view.KeyEvent
import moe.antimony.hoshi.features.reader.ReaderNavigationDirection.Backward
import moe.antimony.hoshi.features.reader.ReaderNavigationDirection.Forward
import moe.antimony.hoshi.features.reader.ReaderSettings
import moe.antimony.hoshi.features.reader.ReaderSwipeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicReaderInputTest {
    private val down = KeyEvent.ACTION_DOWN
    private val up = KeyEvent.ACTION_UP

    @Test
    fun pageKeysAlwaysTurnPagesOnFirstDownOnly() {
        assertEquals(ComicKeyResult(true, Forward), comicKeyResult(KeyEvent.KEYCODE_PAGE_DOWN, down, 0, null))
        assertEquals(ComicKeyResult(true, Backward), comicKeyResult(KeyEvent.KEYCODE_PAGE_UP, down, 0, ReaderSettings()))
        // Held key repeats and key-up do nothing (Hoshi leaves them unconsumed).
        assertNull(comicKeyResult(KeyEvent.KEYCODE_PAGE_DOWN, down, 1, null).direction)
        assertNull(comicKeyResult(KeyEvent.KEYCODE_PAGE_DOWN, up, 0, null).direction)
    }

    @Test
    fun volumeKeysFollowHoshisSetting() {
        val off = comicKeyResult(KeyEvent.KEYCODE_VOLUME_DOWN, down, 0, ReaderSettings(volumeKeysTurnPages = false))
        assertFalse(off.consumed)
        assertNull(off.direction)

        val on = ReaderSettings(volumeKeysTurnPages = true)
        assertEquals(ComicKeyResult(true, Forward), comicKeyResult(KeyEvent.KEYCODE_VOLUME_DOWN, down, 0, on))
        assertEquals(ComicKeyResult(true, Backward), comicKeyResult(KeyEvent.KEYCODE_VOLUME_UP, down, 0, on))
        // Key-up is swallowed so the volume panel does not appear, but does not turn again.
        assertEquals(ComicKeyResult(true, null), comicKeyResult(KeyEvent.KEYCODE_VOLUME_DOWN, up, 0, on))

        val reversed = on.copy(reverseVolumeKeyDirection = true)
        assertEquals(Backward, comicKeyResult(KeyEvent.KEYCODE_VOLUME_DOWN, down, 0, reversed).direction)
    }

    @Test
    fun otherKeysPassThrough() {
        assertFalse(comicKeyResult(KeyEvent.KEYCODE_A, down, 0, null).consumed)
    }

    @Test
    fun swipesFollowTheBooksDirectionLikeVerticalText() {
        // Right-to-left manga: swiping right (finger moves left to right) goes forward.
        assertEquals(Forward, comicSwipeDirection(ReaderSwipeDirection.Right, rightToLeft = true))
        assertEquals(Backward, comicSwipeDirection(ReaderSwipeDirection.Left, rightToLeft = true))
        assertEquals(Forward, comicSwipeDirection(ReaderSwipeDirection.Left, rightToLeft = false))
        assertEquals(Backward, comicSwipeDirection(ReaderSwipeDirection.Right, rightToLeft = false))
    }

    @Test
    fun edgeTapsTurnTowardsTheReadingDirection() {
        assertEquals(Forward, comicTapZoneDirection(0.1f, rightToLeft = true))
        assertEquals(Backward, comicTapZoneDirection(0.9f, rightToLeft = true))
        assertEquals(Backward, comicTapZoneDirection(0.1f, rightToLeft = false))
        assertEquals(Forward, comicTapZoneDirection(0.9f, rightToLeft = false))
        assertNull(comicTapZoneDirection(0.5f, rightToLeft = true))
        assertTrue(comicTapZoneDirection(0.27f, rightToLeft = true) != null)
    }
}
