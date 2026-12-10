package moe.antimony.hoshi.features.comic

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas

/**
 * Draws one page: the screen-size base bitmap, then any sharp-zoom tiles over the regions they
 * cover. Positions are floats in page space, so tiles line up exactly at every zoom level.
 * [contrast] is applied as a ColorMatrix while drawing (see [ComicPageToneMath]).
 */
@Composable
internal fun ComicPageCanvas(
    bitmap: Bitmap,
    tiles: List<ComicSharpTile>,
    modifier: Modifier = Modifier,
    contrast: Float = 1f,
) {
    val paint = remember(contrast) {
        Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
            if (ComicPageTone(contrast = contrast).hasContrast) {
                colorFilter = ColorMatrixColorFilter(ComicPageToneMath.contrastMatrix(contrast))
            }
        }
    }
    val dst = remember { RectF() }
    Canvas(modifier) {
        val canvas = drawContext.canvas.nativeCanvas
        if (!bitmap.isRecycled) {
            dst.set(0f, 0f, size.width, size.height)
            canvas.drawBitmap(bitmap, null, dst, paint)
        }
        tiles.forEach { tile ->
            if (tile.bitmap.isRecycled) return@forEach
            dst.set(
                tile.region.left * size.width,
                tile.region.top * size.height,
                tile.region.right * size.width,
                tile.region.bottom * size.height,
            )
            canvas.drawBitmap(tile.bitmap, null, dst, paint)
        }
    }
}
