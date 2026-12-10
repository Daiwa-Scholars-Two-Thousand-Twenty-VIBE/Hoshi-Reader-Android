package moe.antimony.hoshi.features.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Decodes any part of one page at a chosen resolution, for sharp zoom and OCR crops.
 * Implementations are safe to [close] while another thread is decoding: the decode then returns null.
 */
internal interface ComicPageDecoder : Closeable {
    /** Full-resolution page size in pixels (for PDF: points scaled by [PdfPageRegionDecoder.MAX_SCALE]). */
    val sourceWidth: Int
    val sourceHeight: Int

    /**
     * Decodes normalized [region] at about [outWidth] x [outHeight]. Image pages may come back up to
     * 2x larger, because sampling only works in powers of two. [gammaLut] (see [ComicPageToneMath])
     * is baked into the result when given.
     */
    fun decodeRegion(region: ComicRegionRect, outWidth: Int, outHeight: Int, gammaLut: IntArray? = null): Bitmap?
}

/** JPEG / PNG / WebP page on disk. BMP and other formats return null from [open]. */
internal class ImageFileRegionDecoder private constructor(
    private val decoder: BitmapRegionDecoder,
) : ComicPageDecoder {
    override val sourceWidth: Int = decoder.width
    override val sourceHeight: Int = decoder.height
    private val lock = Any()
    private var closed = false

    override fun decodeRegion(region: ComicRegionRect, outWidth: Int, outHeight: Int, gammaLut: IntArray?): Bitmap? {
        val src = ComicSharpZoom.sourceRect(region, sourceWidth, sourceHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = ComicSharpZoom.sampleSize(src.width, src.height, outWidth, outHeight)
            inPreferredConfig = Bitmap.Config.RGB_565
            inMutable = gammaLut != null
        }
        val bitmap = synchronized(lock) {
            if (closed || decoder.isRecycled) return null
            runCatching { decoder.decodeRegion(Rect(src.left, src.top, src.right, src.bottom), options) }.getOrNull()
        } ?: return null
        gammaLut?.let { ComicPageToneMath.applyLut(bitmap, it) }
        return bitmap
    }

    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                decoder.recycle()
            }
        }
    }

    companion object {
        fun open(file: File): ImageFileRegionDecoder? {
            if (!file.isFile) return null
            val decoder = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(file.absolutePath)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(file.absolutePath, false)
                }
            }.getOrNull() ?: return null
            if (decoder.width <= 0 || decoder.height <= 0) {
                decoder.recycle()
                return null
            }
            return ImageFileRegionDecoder(decoder)
        }
    }
}

/** One PDF page rendered region by region; vector pages stay sharp at any zoom up to [MAX_SCALE]. */
internal class PdfPageRegionDecoder private constructor(
    private val fd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val pageIndex: Int,
    private val pageWidthPt: Int,
    private val pageHeightPt: Int,
) : ComicPageDecoder {
    override val sourceWidth: Int = (pageWidthPt * MAX_SCALE).roundToInt()
    override val sourceHeight: Int = (pageHeightPt * MAX_SCALE).roundToInt()
    private val lock = Any()
    private var closed = false

    override fun decodeRegion(region: ComicRegionRect, outWidth: Int, outHeight: Int, gammaLut: IntArray?): Bitmap? {
        val n = region.normalized()
        if (n.width <= 0f || n.height <= 0f || outWidth <= 0 || outHeight <= 0) return null
        return synchronized(lock) {
            if (closed) return null
            // PdfRenderer only renders into ARGB_8888; keep that bitmap short-lived.
            val argb = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            try {
                Canvas(argb).drawColor(Color.WHITE)
                val scaleX = outWidth / (n.width * pageWidthPt)
                val scaleY = outHeight / (n.height * pageHeightPt)
                val matrix = Matrix().apply {
                    setScale(scaleX, scaleY)
                    postTranslate(-n.left * pageWidthPt * scaleX, -n.top * pageHeightPt * scaleY)
                }
                renderer.openPage(pageIndex).use { page ->
                    page.render(argb, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                gammaLut?.let { ComicPageToneMath.applyLut(argb, it) }
                argb.copy(Bitmap.Config.RGB_565, false)
            } catch (_: Exception) {
                null
            } finally {
                argb.recycle()
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                runCatching { renderer.close() }
                runCatching { fd.close() }
            }
        }
    }

    companion object {
        /** 4x PDF points is 288 dpi: enough for small furigana without huge tiles. */
        const val MAX_SCALE = 4f

        fun open(file: File, pageIndex: Int): PdfPageRegionDecoder? {
            if (!file.isFile) return null
            val fd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
                ?: return null
            return try {
                val renderer = PdfRenderer(fd)
                if (pageIndex !in 0 until renderer.pageCount) {
                    renderer.close()
                    fd.close()
                    return null
                }
                val (w, h) = renderer.openPage(pageIndex).use { it.width to it.height }
                PdfPageRegionDecoder(fd, renderer, pageIndex, w.coerceAtLeast(1), h.coerceAtLeast(1))
            } catch (_: Exception) {
                runCatching { fd.close() }
                null
            }
        }
    }
}

/**
 * Keeps at most [maxOpen] page decoders open for the book being read and closes the least recently
 * used. A page that failed to open is remembered as null so it is not retried on every pan.
 */
internal class ComicPageDecoderPool<T : Closeable>(
    private val maxOpen: Int = 4,
    private val open: suspend (pageIndex: Int) -> T?,
) {
    private val mutex = Mutex()
    private val decoders = LinkedHashMap<Int, T?>(8, 0.75f, true)
    private var closed = false

    suspend fun get(pageIndex: Int): T? = mutex.withLock {
        if (closed) return@withLock null
        if (decoders.containsKey(pageIndex)) return@withLock decoders[pageIndex]
        val decoder = open(pageIndex)
        decoders[pageIndex] = decoder
        while (decoders.size > maxOpen) {
            val eldest = decoders.entries.first()
            decoders.remove(eldest.key)
            eldest.value?.let { runCatching { it.close() } }
        }
        decoder
    }

    suspend fun closeAll() = mutex.withLock {
        closed = true
        decoders.values.forEach { decoder -> decoder?.let { runCatching { it.close() } } }
        decoders.clear()
    }

    /** Open page indexes, least recently used first. For tests. */
    suspend fun openPages(): List<Int> = mutex.withLock { decoders.keys.toList() }
}
