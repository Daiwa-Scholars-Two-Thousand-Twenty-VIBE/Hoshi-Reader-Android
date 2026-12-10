package moe.antimony.hoshi.features.comic

import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas

/**
 * Draws the laid-out pages: for each slot, the screen-size base bitmap shifted and scaled so its
 * crop window fills the slot, then any sharp-zoom tiles over the regions they cover. Positions
 * are floats in content space, so tiles and crops line up exactly at every zoom level.
 * [contrast] is applied as a ColorMatrix while drawing (see [ComicPageToneMath]).
 */
@Composable
internal fun ComicPageCanvas(
    layout: ComicPageLayout,
    pages: List<ComicShownPage>,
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
        val w = size.width
        val h = size.height
        layout.slots.forEach { slot ->
            val page = pages.firstOrNull { it.pageIndex == slot.pageIndex } ?: return@forEach
            val clip = slot.contentRect
            canvas.save()
            canvas.clipRect(clip.left * w, clip.top * h, clip.right * w, clip.bottom * h)
            if (!page.bitmap.isRecycled) {
                dst.setContent(slot.pageToContent(ComicSharpZoom.FullPage), w, h)
                canvas.drawBitmap(page.bitmap, null, dst, paint)
            }
            tiles.forEach { tile ->
                if (tile.pageIndex != slot.pageIndex || tile.bitmap.isRecycled) return@forEach
                dst.setContent(slot.pageToContent(tile.region), w, h)
                canvas.drawBitmap(tile.bitmap, null, dst, paint)
            }
            canvas.restore()
        }
    }
}

private fun RectF.setContent(region: ComicRegionRect, width: Float, height: Float) {
    set(region.left * width, region.top * height, region.right * width, region.bottom * height)
}
