package moe.antimony.hoshi.features.comic

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * Contrast and gamma for manga pages, so faint grey scans read well on e-ink.
 *
 * Contrast is linear, so it is a ColorMatrix applied while drawing: sliding it is instant.
 * Gamma is not linear and no ColorMatrix can express it, so it is a lookup table applied once to
 * each decoded bitmap; changing it re-decodes the visible pages.
 */
@Serializable
data class ComicPageTone(
    val contrast: Float = 1f,
    val gamma: Float = 1f,
) {
    val hasContrast: Boolean get() = abs(contrast - 1f) >= 0.01f
    val hasGamma: Boolean get() = abs(gamma - 1f) >= 0.01f

    fun clamped(): ComicPageTone = ComicPageTone(
        contrast = contrast.coerceIn(CONTRAST_MIN, CONTRAST_MAX),
        gamma = gamma.coerceIn(GAMMA_MIN, GAMMA_MAX),
    )

    companion object {
        const val CONTRAST_MIN = 0.5f
        const val CONTRAST_MAX = 2.5f
        const val GAMMA_MIN = 0.4f
        const val GAMMA_MAX = 2.5f
    }
}

internal object ComicPageToneMath {
    /**
     * Android ColorMatrix (4x5, offsets in 0..255) that scales each channel around mid grey.
     * Contrast 1 is the identity.
     */
    fun contrastMatrix(contrast: Float): FloatArray {
        val c = contrast
        val t = 127.5f * (1f - c)
        return floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** out = 255 * (in / 255) ^ gamma. Gamma above 1 darkens greys; black and white stay put. */
    fun gammaLut(gamma: Float): IntArray = IntArray(256) { value ->
        (255.0 * (value / 255.0).pow(gamma.toDouble())).roundToInt().coerceIn(0, 255)
    }

    /** Applies [lut] to the RGB channels of ARGB pixels in place; alpha is kept. */
    fun applyLut(pixels: IntArray, count: Int, lut: IntArray) {
        for (i in 0 until count) {
            val p = pixels[i]
            val r = lut[(p ushr 16) and 0xFF]
            val g = lut[(p ushr 8) and 0xFF]
            val b = lut[p and 0xFF]
            pixels[i] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }

    /**
     * Applies [lut] to a mutable bitmap band by band, so the scratch buffer stays near 256 KB
     * whatever the page size. Returns false (bitmap untouched) if it is immutable.
     */
    fun applyLut(bitmap: Bitmap, lut: IntArray): Boolean {
        if (!bitmap.isMutable || bitmap.isRecycled) return false
        val width = bitmap.width
        val height = bitmap.height
        val bandRows = (65_536 / width.coerceAtLeast(1)).coerceAtLeast(1)
        val buffer = IntArray(width * bandRows)
        var y = 0
        while (y < height) {
            val rows = minOf(bandRows, height - y)
            bitmap.getPixels(buffer, 0, width, 0, y, width, rows)
            applyLut(buffer, width * rows, lut)
            bitmap.setPixels(buffer, 0, width, 0, y, width, rows)
            y += rows
        }
        return true
    }
}
