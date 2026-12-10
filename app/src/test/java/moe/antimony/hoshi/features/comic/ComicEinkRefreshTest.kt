package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicEinkRefreshTest {
    private class FakePanel(override val isSupported: Boolean = true) : ComicEinkPanel<String> {
        val calls = mutableListOf<String>()
        override fun beginFastMode() {
            calls += "fast"
        }

        override fun endFastMode() {
            calls += "end"
        }

        override fun qualityRefresh(view: String) {
            calls += "quality"
        }

        override fun fullRefresh(view: String) {
            calls += "full"
        }
    }

    private fun settings(on: Boolean = true, every: Int = 3, fastTurns: Boolean = false) =
        ComicReaderSettings(einkRefreshControl = on, einkFullRefreshEvery = every, einkFastPageTurns = fastTurns)

    @Test
    fun counterFiresEveryNTurnsAndZeroMeansNever() {
        val counter = EinkFullRefreshCounter(3)
        assertEquals(listOf(false, false, true, false, false, true), List(6) { counter.onPageTurn() })
        counter.every = 0
        assertFalse((1..10).any { counter.onPageTurn() })
        counter.every = 1
        assertTrue(counter.onPageTurn())
    }

    @Test
    fun counterResetsWhenTheLimitDropsBelowTheCount() {
        val counter = EinkFullRefreshCounter(5)
        repeat(4) { counter.onPageTurn() }
        counter.every = 2
        assertFalse(counter.onPageTurn())
        assertTrue(counter.onPageTurn())
    }

    @Test
    fun offOrUnsupportedDoesNothing() {
        val unsupported = FakePanel(isSupported = false)
        ComicEinkRefreshController(unsupported).apply {
            configure(settings(on = true))
            onPanZoom()
            onPanZoomSettled("v")
            beforePageTurn()
            repeat(5) { onPageShown("v") }
        }
        assertEquals(emptyList<String>(), unsupported.calls)

        val off = FakePanel()
        ComicEinkRefreshController(off).apply {
            configure(settings(on = false))
            onPanZoom()
            repeat(5) { onPageShown("v") }
        }
        assertEquals(emptyList<String>(), off.calls)
    }

    @Test
    fun panZoomUsesFastModeOnceThenRestoresGreys() {
        val panel = FakePanel()
        val controller = ComicEinkRefreshController(panel)
        controller.configure(settings())
        repeat(10) { controller.onPanZoom() }
        controller.onPanZoomSettled("v")
        controller.onPanZoomSettled("v")
        assertEquals(listOf("fast", "end", "quality"), panel.calls)
    }

    @Test
    fun fullRefreshEveryNthPageTurn() {
        val panel = FakePanel()
        val controller = ComicEinkRefreshController(panel)
        controller.configure(settings(every = 3))
        repeat(6) { controller.onPageShown("v") }
        assertEquals(listOf("full", "full"), panel.calls)
    }

    @Test
    fun fastPageTurnsRedrawInQualityOrFullWhenDue() {
        val panel = FakePanel()
        val controller = ComicEinkRefreshController(panel)
        controller.configure(settings(every = 2, fastTurns = true))
        controller.beforePageTurn()
        controller.beforePageTurn() // second key press before the page shows: no second "fast"
        controller.onPageShown("v")
        controller.beforePageTurn()
        controller.onPageShown("v")
        assertEquals(listOf("fast", "end", "quality", "fast", "end", "full"), panel.calls)
    }

    @Test
    fun turningRefreshControlOffLeavesFastMode() {
        val panel = FakePanel()
        val controller = ComicEinkRefreshController(panel)
        controller.configure(settings())
        controller.onPanZoom()
        controller.configure(settings(on = false))
        assertEquals(listOf("fast", "end"), panel.calls)
    }
}
