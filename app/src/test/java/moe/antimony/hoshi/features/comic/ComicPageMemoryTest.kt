package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Test

class ComicPageMemoryTest {
    @Test
    fun sampleSizeKeepsLongEdgeAtOrAboveTarget() {
        assertEquals(1, ComicRepository.sampleSizeForMaxEdge(1700, 2400, 1800))
        assertEquals(2, ComicRepository.sampleSizeForMaxEdge(2600, 3700, 1800))
        assertEquals(4, ComicRepository.sampleSizeForMaxEdge(5000, 7400, 1800))
        assertEquals(1, ComicRepository.sampleSizeForMaxEdge(0, 0, 1800))
        assertEquals(1, ComicRepository.sampleSizeForMaxEdge(4000, 4000, 0))
    }

    @Test
    fun ocrCropUsesFullResolutionUpToThePageCap() {
        val bubble = ComicRegionRect(0.5f, 0.1f, 0.7f, 0.4f)
        // Small scan: no downscale.
        assertEquals(ComicTileSize(200, 420), ComicRepository.ocrCropSize(bubble, 1000, 1400, 2800))
        // Huge scan (long edge 5600): scaled by 0.5 to match a 2800 px page.
        assertEquals(ComicTileSize(400, 840), ComicRepository.ocrCropSize(bubble, 4000, 5600, 2800))
    }
}
