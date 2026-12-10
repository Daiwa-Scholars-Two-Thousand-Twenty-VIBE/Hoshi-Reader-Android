package moe.antimony.hoshi.features.comic

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * Finds the white margins around a scanned page so they can be cropped away: more of a 7-inch
 * screen goes to the art and text. Works on a small luminance sample, so it is cheap per page.
 */
internal object ComicMarginCrop {
    /** Long edge of the sample the detection runs on. */
    const val SAMPLE_EDGE = 256

    /**
     * Content bounds of a [width] x [height] luminance image (0 black .. 255 white), normalized.
     * A row or column counts as content when at least [minInkFraction] of it is darker than
     * [inkThreshold]. Returns the full page when there is little to trim or the page looks blank.
     */
    fun detect(
        luma: IntArray,
        width: Int,
        height: Int,
        inkThreshold: Int = 200,
        minInkFraction: Float = 0.01f,
        padding: Float = 0.01f,
        minTrim: Float = 0.02f,
        maxTrimPerSide: Float = 0.25f,
    ): ComicRegionRect {
        val full = ComicSharpZoom.FullPage
        if (width <= 0 || height <= 0 || luma.size < width * height) return full
        val minRowInk = maxOf(1, (width * minInkFraction).roundToInt())
        val minColInk = maxOf(1, (height * minInkFraction).roundToInt())
        val colInk = IntArray(width)
        var top = -1
        var bottom = -1
        for (y in 0 until height) {
            var rowInk = 0
            val base = y * width
            for (x in 0 until width) {
                if (luma[base + x] < inkThreshold) {
                    rowInk++
                    colInk[x]++
                }
            }
            if (rowInk >= minRowInk) {
                if (top < 0) top = y
                bottom = y
            }
        }
        val left = colInk.indexOfFirst { it >= minColInk }
        val right = colInk.indexOfLast { it >= minColInk }
        if (top < 0 || left < 0) return full

        val region = ComicRegionRect(
            left = (left.toFloat() / width - padding).coerceIn(0f, maxTrimPerSide),
            top = (top.toFloat() / height - padding).coerceIn(0f, maxTrimPerSide),
            right = ((right + 1).toFloat() / width + padding).coerceIn(1f - maxTrimPerSide, 1f),
            bottom = ((bottom + 1).toFloat() / height + padding).coerceIn(1f - maxTrimPerSide, 1f),
        )
        val trimmed = 1f - region.width * region.height
        return if (trimmed < minTrim) full else region
    }

    /** Runs [detect] on a downscaled copy of [bitmap]. */
    fun detect(bitmap: Bitmap): ComicRegionRect {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return ComicSharpZoom.FullPage
        val scale = minOf(1f, SAMPLE_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val sample = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        try {
            sample.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (sample !== bitmap) sample.recycle()
        }
        for (i in pixels.indices) pixels[i] = luminance(pixels[i])
        return detect(pixels, w, h)
    }

    fun luminance(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
