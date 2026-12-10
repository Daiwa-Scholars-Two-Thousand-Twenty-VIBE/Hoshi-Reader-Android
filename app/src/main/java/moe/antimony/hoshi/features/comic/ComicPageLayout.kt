package moe.antimony.hoshi.features.comic

/**
 * Which pages are shown together in two-page mode. The cover stands alone, then pages pair up in
 * reading order; a wide page (a double-page scan) always stands alone and the pairing restarts
 * after it.
 */
internal object ComicSpreadPlanner {
    fun spreads(pageCount: Int, widePages: Set<Int> = emptySet(), coverAlone: Boolean = true): List<List<Int>> {
        if (pageCount <= 0) return emptyList()
        val result = mutableListOf<List<Int>>()
        var i = 0
        if (coverAlone) {
            result += listOf(0)
            i = 1
        }
        while (i < pageCount) {
            val pairable = i !in widePages && i + 1 < pageCount && (i + 1) !in widePages
            if (pairable) {
                result += listOf(i, i + 1)
                i += 2
            } else {
                result += listOf(i)
                i += 1
            }
        }
        return result
    }

    /** Pages shown with [page]: just [page] when spreads are off. */
    fun spreadFor(
        page: Int,
        pageCount: Int,
        spreadMode: Boolean,
        widePages: Set<Int> = emptySet(),
    ): List<Int> {
        if (pageCount <= 0) return emptyList()
        val clamped = page.coerceIn(0, pageCount - 1)
        if (!spreadMode) return listOf(clamped)
        return spreads(pageCount, widePages).first { clamped in it }
    }

    /** True for a page wider than tall (with 5% slack for scanner skew). */
    fun isWide(width: Int, height: Int): Boolean = width > height * 1.05f
}

/** A page to lay out, with its pixel size and the part of it to show (auto-crop). */
internal data class ComicLayoutPage(
    val pageIndex: Int,
    val width: Int,
    val height: Int,
    val crop: ComicRegionRect = ComicSharpZoom.FullPage,
)

/** Where one page sits in the laid-out content, both normalized to the content's 0..1 box. */
internal data class ComicLayoutSlot(
    val pageIndex: Int,
    val contentRect: ComicRegionRect,
    val crop: ComicRegionRect,
) {
    /** Maps a normalized region of the original page into content coordinates (not clipped). */
    fun pageToContent(region: ComicRegionRect): ComicRegionRect {
        val sx = contentRect.width / crop.width.coerceAtLeast(MIN_SPAN)
        val sy = contentRect.height / crop.height.coerceAtLeast(MIN_SPAN)
        return ComicRegionRect(
            left = contentRect.left + (region.left - crop.left) * sx,
            top = contentRect.top + (region.top - crop.top) * sy,
            right = contentRect.left + (region.right - crop.left) * sx,
            bottom = contentRect.top + (region.bottom - crop.top) * sy,
        )
    }

    /** Maps a content region inside this slot back to the original page's normalized coordinates. */
    fun contentToPage(region: ComicRegionRect): ComicRegionRect {
        val sx = crop.width / contentRect.width.coerceAtLeast(MIN_SPAN)
        val sy = crop.height / contentRect.height.coerceAtLeast(MIN_SPAN)
        return ComicRegionRect(
            left = (crop.left + (region.left - contentRect.left) * sx).coerceIn(0f, 1f),
            top = (crop.top + (region.top - contentRect.top) * sy).coerceIn(0f, 1f),
            right = (crop.left + (region.right - contentRect.left) * sx).coerceIn(0f, 1f),
            bottom = (crop.top + (region.bottom - contentRect.top) * sy).coerceIn(0f, 1f),
        )
    }

    private companion object {
        const val MIN_SPAN = 1e-4f
    }
}

/** A normalized region of one original page. */
internal data class ComicPageRegion(val pageIndex: Int, val region: ComicRegionRect)

/**
 * One or two pages side by side, each scaled to the same height. [aspectRatio] is the content's
 * width / height. Everything the reader draws or maps (Mokuro boxes, OCR boxes, sharp-zoom tiles)
 * goes through the slots, so auto-crop and spreads share one coordinate system.
 */
internal data class ComicPageLayout(
    val slots: List<ComicLayoutSlot>,
    val aspectRatio: Float,
) {
    fun slotFor(pageIndex: Int): ComicLayoutSlot? = slots.firstOrNull { it.pageIndex == pageIndex }

    /** The page a content region mostly covers, and the region on that page. */
    fun contentToPage(region: ComicRegionRect): ComicPageRegion? {
        val n = region.normalized()
        val best = slots
            .mapNotNull { slot -> ComicSharpZoom.intersect(slot.contentRect, n)?.let { slot to it } }
            .maxByOrNull { (_, overlap) -> overlap.width * overlap.height }
            ?: return null
        val (slot, overlap) = best
        return ComicPageRegion(slot.pageIndex, slot.contentToPage(overlap))
    }

    /** The visible part of every page that is at least partly inside [visibleContent]. */
    fun visiblePageRegions(visibleContent: ComicRegionRect): List<ComicPageRegion> =
        slots.mapNotNull { slot ->
            ComicSharpZoom.intersect(slot.contentRect, visibleContent)?.let { overlap ->
                ComicPageRegion(slot.pageIndex, slot.contentToPage(overlap))
            }
        }

    companion object {
        /**
         * Lays out [pages] given in reading order. Right-to-left books put the first page on the
         * right. Cropped size decides each page's width share.
         */
        fun build(pages: List<ComicLayoutPage>, rightToLeft: Boolean): ComicPageLayout {
            val valid = pages.filter { it.width > 0 && it.height > 0 }
            if (valid.isEmpty()) return ComicPageLayout(emptyList(), 1f)
            val visual = if (rightToLeft) valid.reversed() else valid
            // Each page scaled to height 1: its width is its cropped aspect ratio.
            val widths = visual.map { page ->
                val crop = page.crop.normalized()
                (page.width * crop.width) / (page.height * crop.height).coerceAtLeast(1e-4f)
            }
            val total = widths.sum().coerceAtLeast(1e-4f)
            var x = 0f
            val slots = visual.mapIndexed { i, page ->
                val left = x / total
                x += widths[i]
                val right = if (i == visual.lastIndex) 1f else x / total
                ComicLayoutSlot(
                    pageIndex = page.pageIndex,
                    contentRect = ComicRegionRect(left, 0f, right, 1f),
                    crop = page.crop.normalized(),
                )
            }
            return ComicPageLayout(slots, total)
        }
    }
}
