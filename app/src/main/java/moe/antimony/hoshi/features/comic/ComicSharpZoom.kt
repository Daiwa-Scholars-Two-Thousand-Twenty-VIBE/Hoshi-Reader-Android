package moe.antimony.hoshi.features.comic

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Pixel size of a decoded region. */
internal data class ComicTileSize(val width: Int, val height: Int)

/** Integer source rectangle, right/bottom exclusive. */
internal data class ComicSourceRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Pure math behind sharp zoom. The base page is decoded once at about screen size; when the reader
 * zooms past [MIN_ZOOM] the visible part of the page is decoded again at the resolution the screen
 * actually needs and drawn over the base page.
 */
internal object ComicSharpZoom {
    const val MIN_ZOOM = 1.25f
    const val DEBOUNCE_MS = 180L

    /** Extra page area decoded around the viewport so small pans stay sharp. */
    const val MARGIN_FRACTION = 0.12f

    /** About 8 MB at RGB_565; bounds tile memory whatever the zoom or page size. */
    const val MAX_TILE_PIXELS = 4_000_000

    /** Stays under the smallest common GPU texture limit. */
    const val MAX_TILE_EDGE = 4096

    val FullPage = ComicRegionRect(0f, 0f, 1f, 1f)

    /** True when the base bitmap has fewer pixels than the zoomed page covers on screen. */
    fun needsSharpTile(zoom: Float, basePixelWidth: Int, displayedWidthPx: Float): Boolean =
        zoom >= MIN_ZOOM && basePixelWidth > 0 && basePixelWidth < displayedWidthPx * zoom * 0.95f

    /** Normalized part of the displayed image that is inside the container, or null when none is. */
    fun visibleRegion(
        imageBounds: ImageDisplayRect,
        containerWidth: Float,
        containerHeight: Float,
        zoom: Float,
        panX: Float,
        panY: Float,
    ): ComicRegionRect? {
        val region = mapScreenBoxToNormalizedRegion(
            startX = 0f,
            startY = 0f,
            endX = containerWidth,
            endY = containerHeight,
            imageBounds = imageBounds,
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            zoom = zoom,
            panX = panX,
            panY = panY,
        )
        return region.takeIf { it.width > 0f && it.height > 0f }
    }

    fun expand(region: ComicRegionRect, fraction: Float): ComicRegionRect {
        val dx = region.width * fraction
        val dy = region.height * fraction
        return ComicRegionRect(
            left = (region.left - dx).coerceIn(0f, 1f),
            top = (region.top - dy).coerceIn(0f, 1f),
            right = (region.right + dx).coerceIn(0f, 1f),
            bottom = (region.bottom + dy).coerceIn(0f, 1f),
        )
    }

    fun intersect(a: ComicRegionRect, b: ComicRegionRect): ComicRegionRect? {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        return if (right > left && bottom > top) ComicRegionRect(left, top, right, bottom) else null
    }

    fun contains(outer: ComicRegionRect, inner: ComicRegionRect, epsilon: Float = 1e-4f): Boolean =
        inner.left >= outer.left - epsilon &&
            inner.top >= outer.top - epsilon &&
            inner.right <= outer.right + epsilon &&
            inner.bottom <= outer.bottom + epsilon

    /**
     * Output size for decoding [region]: its on-screen size, never more than the source has, and
     * scaled down to [maxPixels] / [maxEdge].
     */
    fun tileSize(
        region: ComicRegionRect,
        pageDisplayWidth: Float,
        pageDisplayHeight: Float,
        zoom: Float,
        sourceWidth: Int,
        sourceHeight: Int,
        maxPixels: Int = MAX_TILE_PIXELS,
        maxEdge: Int = MAX_TILE_EDGE,
    ): ComicTileSize? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || region.width <= 0f || region.height <= 0f) return null
        var w = minOf(region.width * pageDisplayWidth * zoom, region.width * sourceWidth)
        var h = minOf(region.height * pageDisplayHeight * zoom, region.height * sourceHeight)
        if (w < 1f || h < 1f) return null
        val pixels = w * h
        if (pixels > maxPixels) {
            val scale = sqrt(maxPixels / pixels)
            w *= scale
            h *= scale
        }
        val edgeScale = minOf(1f, maxEdge / w, maxEdge / h)
        w *= edgeScale
        h *= edgeScale
        return ComicTileSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))
    }

    /** Pixel rectangle of [region] in a source of [sourceWidth] x [sourceHeight], at least 1 px. */
    fun sourceRect(region: ComicRegionRect, sourceWidth: Int, sourceHeight: Int): ComicSourceRect {
        val n = region.normalized()
        val left = floor(n.left * sourceWidth).toInt().coerceIn(0, (sourceWidth - 1).coerceAtLeast(0))
        val top = floor(n.top * sourceHeight).toInt().coerceIn(0, (sourceHeight - 1).coerceAtLeast(0))
        val right = kotlin.math.ceil(n.right * sourceWidth).toInt().coerceIn(left + 1, sourceWidth.coerceAtLeast(left + 1))
        val bottom = kotlin.math.ceil(n.bottom * sourceHeight).toInt().coerceIn(top + 1, sourceHeight.coerceAtLeast(top + 1))
        return ComicSourceRect(left, top, right, bottom)
    }

    /** Largest power-of-two sample size that still yields at least [outWidth] x [outHeight]. */
    fun sampleSize(sourceRegionWidth: Int, sourceRegionHeight: Int, outWidth: Int, outHeight: Int): Int {
        if (outWidth <= 0 || outHeight <= 0) return 1
        var sample = 1
        while (
            sourceRegionWidth / (sample * 2) >= outWidth &&
            sourceRegionHeight / (sample * 2) >= outHeight
        ) {
            sample *= 2
        }
        return sample
    }

    /**
     * True when an existing tile of [tileRegion] decoded [tilePixelWidth] px wide already shows
     * [visible] at no less than 90% of [neededPixelsPerPageWidth] (page-width pixels on screen).
     */
    fun tileCovers(
        tileRegion: ComicRegionRect,
        tilePixelWidth: Int,
        visible: ComicRegionRect,
        neededPixelsPerPageWidth: Float,
        sourcePixelsPerPageWidth: Int,
    ): Boolean {
        if (!contains(tileRegion, visible) || tileRegion.width <= 0f) return false
        val tilePixelsPerPageWidth = tilePixelWidth / tileRegion.width
        val target = minOf(neededPixelsPerPageWidth, sourcePixelsPerPageWidth.toFloat())
        return tilePixelsPerPageWidth >= target * 0.9f
    }
}
