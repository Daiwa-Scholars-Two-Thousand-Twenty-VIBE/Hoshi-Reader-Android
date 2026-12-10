package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPageLayoutTest {
    private val eps = 1e-4f

    private fun assertRect(expected: ComicRegionRect, actual: ComicRegionRect) {
        assertEquals("left", expected.left, actual.left, eps)
        assertEquals("top", expected.top, actual.top, eps)
        assertEquals("right", expected.right, actual.right, eps)
        assertEquals("bottom", expected.bottom, actual.bottom, eps)
    }

    @Test
    fun coverAloneThenPairs() {
        assertEquals(
            listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5)),
            ComicSpreadPlanner.spreads(6),
        )
        assertEquals(listOf(listOf(0)), ComicSpreadPlanner.spreads(1))
        assertEquals(emptyList<List<Int>>(), ComicSpreadPlanner.spreads(0))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), ComicSpreadPlanner.spreads(4, coverAlone = false))
    }

    @Test
    fun widePagesStandAloneAndPairingRestartsAfterThem() {
        // Page 3 is a double-page scan.
        assertEquals(
            listOf(listOf(0), listOf(1, 2), listOf(3), listOf(4, 5), listOf(6)),
            ComicSpreadPlanner.spreads(7, widePages = setOf(3)),
        )
        // Page 2 wide: 1 can't pair with it.
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4)),
            ComicSpreadPlanner.spreads(5, widePages = setOf(2)),
        )
    }

    @Test
    fun spreadForFindsThePairOrSinglePage() {
        assertEquals(listOf(3, 4), ComicSpreadPlanner.spreadFor(4, 10, spreadMode = true))
        assertEquals(listOf(4), ComicSpreadPlanner.spreadFor(4, 10, spreadMode = false))
        assertEquals(listOf(9), ComicSpreadPlanner.spreadFor(99, 10, spreadMode = true))
        assertEquals(listOf(0), ComicSpreadPlanner.spreadFor(-3, 10, spreadMode = true))
        assertTrue(ComicSpreadPlanner.isWide(2000, 1400))
        assertFalse(ComicSpreadPlanner.isWide(1400, 2000))
        assertFalse(ComicSpreadPlanner.isWide(1020, 1000))
    }

    @Test
    fun singlePageLayoutIsTheWholeContent() {
        val layout = ComicPageLayout.build(listOf(ComicLayoutPage(5, 1000, 1500)), rightToLeft = true)
        assertEquals(1, layout.slots.size)
        assertEquals(1000f / 1500f, layout.aspectRatio, eps)
        assertRect(ComicSharpZoom.FullPage, layout.slots.single().contentRect)
        val mapped = layout.contentToPage(ComicRegionRect(0.1f, 0.2f, 0.3f, 0.4f))!!
        assertEquals(5, mapped.pageIndex)
        assertRect(ComicRegionRect(0.1f, 0.2f, 0.3f, 0.4f), mapped.region)
    }

    @Test
    fun rightToLeftSpreadPutsFirstPageOnTheRight() {
        val pages = listOf(ComicLayoutPage(1, 1000, 1500), ComicLayoutPage(2, 1000, 1500))
        val rtl = ComicPageLayout.build(pages, rightToLeft = true)
        assertEquals(listOf(2, 1), rtl.slots.map { it.pageIndex })
        assertEquals(2000f / 1500f, rtl.aspectRatio, eps)
        assertRect(ComicRegionRect(0.5f, 0f, 1f, 1f), rtl.slotFor(1)!!.contentRect)

        val ltr = ComicPageLayout.build(pages, rightToLeft = false)
        assertEquals(listOf(1, 2), ltr.slots.map { it.pageIndex })
    }

    @Test
    fun pagesOfDifferentSizeShareOneHeight() {
        // Page 2 is twice the pixels but the same shape: equal halves.
        val layout = ComicPageLayout.build(
            listOf(ComicLayoutPage(1, 1000, 1500), ComicLayoutPage(2, 2000, 3000)),
            rightToLeft = false,
        )
        assertEquals(0.5f, layout.slotFor(1)!!.contentRect.right, eps)
    }

    @Test
    fun cropMapsBothWays() {
        val crop = ComicRegionRect(0.1f, 0.05f, 0.9f, 0.95f)
        val layout = ComicPageLayout.build(listOf(ComicLayoutPage(0, 1000, 1000, crop)), rightToLeft = false)
        assertEquals(0.8f / 0.9f, layout.aspectRatio, eps)
        val slot = layout.slots.single()
        // A Mokuro box at the page's crop corner sits at the content corner.
        assertRect(ComicRegionRect(0f, 0f, 0.5f, 0.5f), slot.pageToContent(ComicRegionRect(0.1f, 0.05f, 0.5f, 0.5f)))
        // And an OCR drag over the content maps back into page coordinates.
        val back = layout.contentToPage(ComicRegionRect(0f, 0f, 0.5f, 0.5f))!!
        assertRect(ComicRegionRect(0.1f, 0.05f, 0.5f, 0.5f), back.region)
    }

    @Test
    fun ocrBoxAcrossTheGutterPicksThePageItMostlyCovers() {
        val layout = ComicPageLayout.build(
            listOf(ComicLayoutPage(1, 1000, 1500), ComicLayoutPage(2, 1000, 1500)),
            rightToLeft = true, // page 2 left, page 1 right
        )
        val drag = ComicRegionRect(0.4f, 0.1f, 0.55f, 0.2f) // mostly on the left half
        val hit = layout.contentToPage(drag)!!
        assertEquals(2, hit.pageIndex)
        assertRect(ComicRegionRect(0.8f, 0.1f, 1f, 0.2f), hit.region)
        assertNull(ComicPageLayout.build(emptyList(), rightToLeft = true).contentToPage(drag))
    }

    @Test
    fun visibleRegionsSplitAcrossPages() {
        val layout = ComicPageLayout.build(
            listOf(ComicLayoutPage(1, 1000, 1500), ComicLayoutPage(2, 1000, 1500)),
            rightToLeft = false,
        )
        val regions = layout.visiblePageRegions(ComicRegionRect(0.25f, 0.25f, 0.75f, 0.75f))
        assertEquals(listOf(1, 2), regions.map { it.pageIndex })
        assertRect(ComicRegionRect(0.5f, 0.25f, 1f, 0.75f), regions[0].region)
        assertRect(ComicRegionRect(0f, 0.25f, 0.5f, 0.75f), regions[1].region)
        assertEquals(1, layout.visiblePageRegions(ComicRegionRect(0f, 0f, 0.4f, 1f)).size)
    }

    private fun page(width: Int, height: Int, ink: (x: Int, y: Int) -> Boolean): IntArray =
        IntArray(width * height) { i -> if (ink(i % width, i / width)) 20 else 250 }

    @Test
    fun cropFindsTheInkedAreaWithPadding() {
        // 100x100 page, ink from x 10..89, y 20..79.
        val luma = page(100, 100) { x, y -> x in 10..89 && y in 20..79 }
        val crop = ComicMarginCrop.detect(luma, 100, 100, padding = 0f)
        assertRect(ComicRegionRect(0.1f, 0.2f, 0.9f, 0.8f), crop)
        val padded = ComicMarginCrop.detect(luma, 100, 100, padding = 0.02f)
        assertRect(ComicRegionRect(0.08f, 0.18f, 0.92f, 0.82f), padded)
    }

    @Test
    fun cropIgnoresSpecksAndKeepsBlankOrFullPages() {
        // A lone speck in the margin is under 1% of its row and column.
        val luma = page(200, 200) { x, y -> (x in 20..179 && y in 20..179) || (x == 2 && y == 2) }
        val crop = ComicMarginCrop.detect(luma, 200, 200, padding = 0f)
        assertEquals(0.1f, crop.left, eps)
        assertEquals(0.1f, crop.top, eps)

        val blank = page(50, 50) { _, _ -> false }
        assertEquals(ComicSharpZoom.FullPage, ComicMarginCrop.detect(blank, 50, 50))

        val fullBleed = page(50, 50) { _, _ -> true }
        assertEquals(ComicSharpZoom.FullPage, ComicMarginCrop.detect(fullBleed, 50, 50))
    }

    @Test
    fun cropNeverTrimsMoreThanAQuarterPerSide() {
        // A small drawing in the middle of an otherwise blank page.
        val luma = page(100, 100) { x, y -> x in 45..54 && y in 45..54 }
        val crop = ComicMarginCrop.detect(luma, 100, 100, padding = 0f)
        assertRect(ComicRegionRect(0.25f, 0.25f, 0.75f, 0.75f), crop)
    }

    @Test
    fun luminanceWeightsGreenMost() {
        assertEquals(255, ComicMarginCrop.luminance(0xFFFFFFFF.toInt()))
        assertEquals(0, ComicMarginCrop.luminance(0xFF000000.toInt()))
        assertTrue(ComicMarginCrop.luminance(0xFF00FF00.toInt()) > ComicMarginCrop.luminance(0xFFFF0000.toInt()))
        assertNotNull(ComicMarginCrop.detect(IntArray(0), 0, 0))
    }
}
