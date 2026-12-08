package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MokuroAndNaturalSortTest {
    @Test
    fun parsesMokuroJsonAndMatchesPagesByFilenameStemAndIndex() {
        val raw = """
            {
              "version": "0.1.8",
              "title": "よつばと！",
              "volume": "vol01",
              "pages": [
                {
                  "img_path": "vol01/001.jpg",
                  "img_width": 1000,
                  "img_height": 1500,
                  "blocks": [
                    {"box": [100, 150, 300, 450], "vertical": true, "lines": ["おはよう", "ございます"]},
                    {"box": [400, 150, 600, 450], "vertical": true, "lines": ["今日もいい天気だね"]},
                    {"box": [700, 150, 900, 450], "vertical": true, "lines": ["出かけよう！"]}
                  ]
                },
                {
                  "img_path": "vol01/002.png",
                  "img_width": 1000,
                  "img_height": 1500,
                  "blocks": [
                    {"box": [50, 50, 250, 250], "vertical": true, "lines": ["行こう"]}
                  ]
                }
              ]
            }
        """.trimIndent()

        val doc = MokuroParser.parse(raw)
        assertEquals("よつばと！", doc.title)
        assertEquals(2, doc.pages.size)

        // Exact basename match
        val page0 = MokuroParser.findPage(doc, pageIndex = 1, cbzEntryName = "nested/001.jpg")
        assertNotNull(page0)
        assertEquals("vol01/001.jpg", page0?.imgPath)

        // Stem fallback when CBZ uses webp while Mokuro recorded png
        val page1 = MokuroParser.findPage(doc, pageIndex = 0, cbzEntryName = "ch1/002.webp")
        assertNotNull(page1)
        assertEquals("vol01/002.png", page1?.imgPath)

        // Index fallback when filenames differ completely
        val pageByIndex = MokuroParser.findPage(doc, pageIndex = 1, cbzEntryName = "scan_b.jpg")
        assertEquals("vol01/002.png", pageByIndex?.imgPath)

        // Normalized block rect & surrounding context
        val block0 = page0!!.blocks[0]
        assertEquals("おはようございます", block0.text)
        val rect = block0.normalizedRect(1000, 1500)!!
        assertEquals(0.1f, rect.left, 0.001f)
        assertEquals(0.1f, rect.top, 0.001f)
        assertEquals(0.3f, rect.right, 0.001f)
        assertEquals(0.3f, rect.bottom, 0.001f)

        val (before, after) = MokuroParser.surroundingBubbleTexts(page0, blockIndex = 1)
        assertEquals(listOf("おはようございます"), before)
        assertEquals(listOf("出かけよう！"), after)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyMokuroPages() {
        MokuroParser.parse("""{"version":"0.1.8","pages":[]}""")
    }

    @Test
    fun naturalSortOrdersCbzPagesNumerically() {
        val unsorted = listOf(
            "ch1/page10.jpg",
            "ch1/page2.jpg",
            "ch1/page1.jpg",
            "ch1/page100.jpg",
            "ch1/page03.jpg",
            "ch1/page20.jpg",
        )
        val sorted = unsorted.sortedWith(NaturalSortComparator)
        assertEquals(
            listOf(
                "ch1/page1.jpg",
                "ch1/page2.jpg",
                "ch1/page03.jpg",
                "ch1/page10.jpg",
                "ch1/page20.jpg",
                "ch1/page100.jpg",
            ),
            sorted,
        )
    }

    @Test
    fun regionRectNormalizationAndDisplayBoundsWorkForFitPageAndFitWidth() {
        val raw = ComicRegionRect(left = 0.8f, top = 0.9f, right = 0.2f, bottom = 0.3f).normalized()
        assertEquals(0.2f, raw.left, 0.001f)
        assertEquals(0.3f, raw.top, 0.001f)
        assertEquals(0.8f, raw.right, 0.001f)
        assertEquals(0.9f, raw.bottom, 0.001f)
        assertTrue(raw.isMeaningful())
        assertFalse(ComicRegionRect(0.1f, 0.1f, 0.105f, 0.105f).isMeaningful())

        val invalidBlock = MokuroBlock(box = listOf(100.0, 100.0, 50.0, 200.0))
        assertNull(invalidBlock.normalizedRect(1000, 1000))

        // Portrait manga page (800x1200) inside 1000x1000 square viewport
        val fitPage = computeImageDisplayRect(800f, 1200f, 1000f, 1000f, fitWidth = false)
        assertEquals(1000f, fitPage.height, 0.5f)
        assertEquals(666.67f, fitPage.width, 0.5f)
        assertEquals(166.67f, fitPage.left, 0.5f)
        assertEquals(0f, fitPage.top, 0.5f)

        val fitWidth = computeImageDisplayRect(800f, 1200f, 1000f, 1000f, fitWidth = true)
        assertEquals(1000f, fitWidth.width, 0.5f)
        assertEquals(1500f, fitWidth.height, 0.5f)
        assertEquals(0f, fitWidth.left, 0.5f)
        assertEquals(-250f, fitWidth.top, 0.5f)

        // Zoomed + panned OCR box projection: 2x zoom centered on 1000x1000 viewport with pan (100, -50).
        // Image is 1000x1000 (fills viewport). Screen box (600, 450) -> (800, 650):
        // x1 = (600 - 500 - 100)/2 + 500 = 500 -> 0.50; x2 = (800 - 500 - 100)/2 + 500 = 600 -> 0.60
        // y1 = (450 - 500 - (-50))/2 + 500 = 500 -> 0.50; y2 = (650 - 500 - (-50))/2 + 500 = 600 -> 0.60
        val squareBounds = ImageDisplayRect(0f, 0f, 1000f, 1000f)
        val zoomedRegion = mapScreenBoxToNormalizedRegion(
            startX = 600f,
            startY = 450f,
            endX = 800f,
            endY = 650f,
            imageBounds = squareBounds,
            containerWidth = 1000f,
            containerHeight = 1000f,
            zoom = 2f,
            panX = 100f,
            panY = -50f,
        )
        assertEquals(0.5f, zoomedRegion.left, 0.001f)
        assertEquals(0.5f, zoomedRegion.top, 0.001f)
        assertEquals(0.6f, zoomedRegion.right, 0.001f)
        assertEquals(0.6f, zoomedRegion.bottom, 0.001f)
    }

    @Test
    fun mokuroMatchesRelativePathBeforeBasenameAcrossNestedChapters() {
        val raw = """
            {
              "version": "0.1.8",
              "pages": [
                {"img_path": "ch1/001.jpg", "img_width": 800, "img_height": 1200, "blocks": [{"box":[0,0,10,10],"lines":["一章"]}]},
                {"img_path": "ch2/001.jpg", "img_width": 800, "img_height": 1200, "blocks": [{"box":[0,0,10,10],"lines":["二章"]}]}
              ]
            }
        """.trimIndent()
        val doc = MokuroParser.parse(raw)
        val ch2Page = MokuroParser.findPage(doc, pageIndex = 0, cbzEntryName = "vol01/ch2/001.jpg")
        assertEquals("二章", ch2Page?.blocks?.firstOrNull()?.text)
    }
}
