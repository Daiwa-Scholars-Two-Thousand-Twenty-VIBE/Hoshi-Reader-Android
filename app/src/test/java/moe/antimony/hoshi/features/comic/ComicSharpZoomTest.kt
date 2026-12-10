package moe.antimony.hoshi.features.comic

import java.io.Closeable
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicSharpZoomTest {
    private val eps = 1e-4f

    @Test
    fun needsTileOnlyPastMinZoomAndWhenBaseIsTooSmall() {
        // 1000 px base drawn 1000 px wide: sharp at 1x, blurry at 2x.
        assertFalse(ComicSharpZoom.needsSharpTile(zoom = 1f, basePixelWidth = 1000, displayedWidthPx = 1000f))
        assertFalse(ComicSharpZoom.needsSharpTile(zoom = 1.2f, basePixelWidth = 1000, displayedWidthPx = 1000f))
        assertTrue(ComicSharpZoom.needsSharpTile(zoom = 2f, basePixelWidth = 1000, displayedWidthPx = 1000f))
        // A base with plenty of pixels never needs a tile.
        assertFalse(ComicSharpZoom.needsSharpTile(zoom = 2f, basePixelWidth = 2400, displayedWidthPx = 1000f))
    }

    @Test
    fun visibleRegionAtTwoTimesCenteredIsTheMiddleQuarter() {
        val bounds = ImageDisplayRect(0f, 0f, 1000f, 1400f)
        val region = ComicSharpZoom.visibleRegion(bounds, 1000f, 1400f, zoom = 2f, panX = 0f, panY = 0f)
        assertNotNull(region)
        region!!
        assertEquals(0.25f, region.left, eps)
        assertEquals(0.25f, region.top, eps)
        assertEquals(0.75f, region.right, eps)
        assertEquals(0.75f, region.bottom, eps)
    }

    @Test
    fun visibleRegionFollowsPanAndMatchesOcrMapping() {
        // Letterboxed page: 800 wide inside a 1000 wide container.
        val bounds = ImageDisplayRect(100f, 0f, 800f, 1400f)
        val zoom = 2f
        val panX = 400f // content moved right: we see the left part of the page
        val region = ComicSharpZoom.visibleRegion(bounds, 1000f, 1400f, zoom, panX, 0f)!!
        val viaOcr = mapScreenBoxToNormalizedRegion(0f, 0f, 1000f, 1400f, bounds, 1000f, 1400f, zoom, panX, 0f)
        assertEquals(viaOcr, region)
        assertEquals(0f, region.left, eps)
        assertTrue(region.right < 0.6f)
    }

    @Test
    fun expandClipsToPage() {
        val expanded = ComicSharpZoom.expand(ComicRegionRect(0.05f, 0.4f, 0.45f, 0.6f), 0.25f)
        assertEquals(0f, expanded.left, eps)
        assertEquals(0.35f, expanded.top, eps)
        assertEquals(0.55f, expanded.right, eps)
        assertEquals(0.65f, expanded.bottom, eps)
    }

    @Test
    fun tileSizeIsScreenSizeCappedBySourceAndMemory() {
        val half = ComicRegionRect(0f, 0f, 0.5f, 0.5f)
        // Screen needs 0.5 * 1000 * 2 = 1000 px; source has 0.5 * 3000 = 1500 px.
        assertEquals(
            ComicTileSize(1000, 1400),
            ComicSharpZoom.tileSize(half, 1000f, 1400f, 2f, sourceWidth = 3000, sourceHeight = 4200),
        )
        // Source only has 0.5 * 1200 = 600 px: never upscale past the source.
        assertEquals(
            ComicTileSize(600, 840),
            ComicSharpZoom.tileSize(half, 1000f, 1400f, 2f, sourceWidth = 1200, sourceHeight = 1680),
        )
        // Memory cap keeps the aspect ratio.
        val capped = ComicSharpZoom.tileSize(
            ComicSharpZoom.FullPage, 2000f, 2000f, 3f, 10_000, 10_000, maxPixels = 1_000_000,
        )!!
        assertEquals(1000, capped.width)
        assertEquals(1000, capped.height)
        assertNull(ComicSharpZoom.tileSize(half, 1000f, 1400f, 2f, 0, 0))
    }

    @Test
    fun tileSizeRespectsMaxEdge() {
        val tall = ComicSharpZoom.tileSize(
            ComicRegionRect(0f, 0f, 0.1f, 1f), 1000f, 10_000f, 3f, 100_000, 100_000,
            maxPixels = Int.MAX_VALUE, maxEdge = 4096,
        )!!
        assertEquals(4096, tall.height)
        assertTrue(tall.width <= 4096)
    }

    @Test
    fun sampleSizeNeverDropsBelowRequestedSize() {
        assertEquals(1, ComicSharpZoom.sampleSize(1000, 1000, 800, 800))
        assertEquals(2, ComicSharpZoom.sampleSize(2000, 2000, 800, 800))
        assertEquals(4, ComicSharpZoom.sampleSize(4000, 4000, 1000, 1000))
        assertEquals(2, ComicSharpZoom.sampleSize(4000, 2000, 1000, 1000))
        assertEquals(1, ComicSharpZoom.sampleSize(10, 10, 0, 0))
    }

    @Test
    fun sourceRectRoundsOutwardAndStaysInside() {
        val rect = ComicSharpZoom.sourceRect(ComicRegionRect(0.333f, 0.5f, 0.667f, 1f), 1000, 1500)
        assertEquals(ComicSourceRect(333, 750, 667, 1500), rect)
        val tiny = ComicSharpZoom.sourceRect(ComicRegionRect(1f, 1f, 1f, 1f), 100, 100)
        assertEquals(1, tiny.width)
        assertEquals(1, tiny.height)
        assertTrue(tiny.right <= 100)
    }

    @Test
    fun existingTileCoversSmallPansAtSameZoom() {
        val tile = ComicRegionRect(0.2f, 0.2f, 0.8f, 0.8f)
        val visible = ComicRegionRect(0.3f, 0.3f, 0.7f, 0.7f)
        // Tile is 1200 px over 0.6 of the page = 2000 px per page width; screen needs 2000.
        assertTrue(ComicSharpZoom.tileCovers(tile, 1200, visible, 2000f, 4000))
        // Zoomed further: screen needs 3000 px per page width.
        assertFalse(ComicSharpZoom.tileCovers(tile, 1200, visible, 3000f, 4000))
        // ...unless the source has no more pixels than the tile already shows.
        assertTrue(ComicSharpZoom.tileCovers(tile, 1200, visible, 3000f, 2000))
        // Panned outside the tile.
        assertFalse(ComicSharpZoom.tileCovers(tile, 1200, ComicRegionRect(0.5f, 0.5f, 0.9f, 0.9f), 2000f, 4000))
    }

    @Test
    fun intersectReturnsNullWithoutOverlap() {
        assertNull(ComicSharpZoom.intersect(ComicRegionRect(0f, 0f, 0.5f, 1f), ComicRegionRect(0.5f, 0f, 1f, 1f)))
        assertEquals(
            ComicRegionRect(0.25f, 0f, 0.5f, 1f),
            ComicSharpZoom.intersect(ComicRegionRect(0f, 0f, 0.5f, 1f), ComicRegionRect(0.25f, 0f, 1f, 1f)),
        )
    }

    private class FakeDecoder(val page: Int, val closedPages: MutableList<Int>) : Closeable {
        override fun close() {
            closedPages += page
        }
    }

    @Test
    fun decoderPoolClosesLeastRecentlyUsedAndRemembersFailures() = runTest {
        val closed = mutableListOf<Int>()
        val opened = mutableListOf<Int>()
        val pool = ComicPageDecoderPool(maxOpen = 2) { page ->
            opened += page
            if (page == 9) null else FakeDecoder(page, closed)
        }
        assertNotNull(pool.get(0))
        assertNotNull(pool.get(1))
        pool.get(0) // 0 is now most recent
        pool.get(2) // evicts 1
        assertEquals(listOf(1), closed)
        assertEquals(listOf(0, 2), pool.openPages())

        assertNull(pool.get(9))
        assertNull(pool.get(9))
        assertEquals(1, opened.count { it == 9 })

        pool.closeAll()
        assertTrue(closed.containsAll(listOf(0, 1, 2)))
        assertNull(pool.get(3))
    }
}
