package moe.antimony.hoshi.features.comic

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.di.CacheDir
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.features.dictionary.LookupPopupItem
import moe.antimony.hoshi.features.dictionary.ProcessTextLookupActivity

/**
 * What the comic reader hands Hoshi's Yomitan popup so a card mined there gets the manga
 * context: the bubble (or OCR) text as the sentence, the book title as `{document-title}`, and
 * the cropped bubble as the picture (`{book-cover}`, which Hoshi's Lapis/Kiku/Senren defaults
 * map to the Picture field). Cards then go through Hoshi's own Anki pipeline, card formats and
 * field mapping, to AnkiDroid or AnkiConnect.
 */
internal data class ComicMiningContext(
    val sentence: String,
    val sentenceOffset: Int,
    val documentTitle: String?,
    val picturePath: String?,
) {
    /** The text the popup looks up: the sentence from the tapped character on. */
    val query: String get() = sentence.substring(sentenceOffset).trimEnd()
}

internal object ComicLookupExtras {
    private const val Prefix = "moe.antimony.hoshi.shiori.comic."
    const val ExtraSentence = Prefix + "SENTENCE"
    const val ExtraSentenceOffset = Prefix + "SENTENCE_OFFSET"
    const val ExtraDocumentTitle = Prefix + "DOCUMENT_TITLE"
    const val ExtraPicturePath = Prefix + "PICTURE_PATH"

    /** The tapped character, moved past leading spaces; null when nothing is left to look up. */
    fun miningContext(sentence: String, tappedOffset: Int?, documentTitle: String?, picturePath: String?): ComicMiningContext? {
        if (sentence.isBlank()) return null
        var offset = (tappedOffset ?: 0).coerceIn(0, sentence.length)
        while (offset < sentence.length && sentence[offset].isWhitespace()) offset++
        if (offset >= sentence.length) return null
        return ComicMiningContext(sentence, offset, documentTitle?.takeIf { it.isNotBlank() }, picturePath)
    }

    fun lookupIntent(context: Context, mining: ComicMiningContext): Intent =
        Intent(context, ProcessTextLookupActivity::class.java).apply {
            action = Intent.ACTION_PROCESS_TEXT
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, mining.query)
            putExtra(ExtraSentence, mining.sentence)
            putExtra(ExtraSentenceOffset, mining.sentenceOffset)
            mining.documentTitle?.let { putExtra(ExtraDocumentTitle, it) }
            mining.picturePath?.let { putExtra(ExtraPicturePath, it) }
        }

    /**
     * Reads the extras back. The popup activity is exported, so a picture path is accepted only
     * inside this app's own crop folder ([pictureDir]); anything else is dropped.
     */
    fun fromIntent(intent: Intent?, pictureDir: File): ComicMiningContext? {
        intent ?: return null
        return fromExtras(
            sentence = intent.getStringExtra(ExtraSentence),
            offset = intent.getIntExtra(ExtraSentenceOffset, -1),
            documentTitle = intent.getStringExtra(ExtraDocumentTitle),
            picturePath = intent.getStringExtra(ExtraPicturePath),
            pictureDir = pictureDir,
        )
    }

    internal fun fromExtras(
        sentence: String?,
        offset: Int,
        documentTitle: String?,
        picturePath: String?,
        pictureDir: File,
    ): ComicMiningContext? {
        val text = sentence?.takeIf { it.isNotBlank() } ?: return null
        if (offset !in text.indices) return null
        val picture = picturePath?.let { File(it) }?.takeIf { isInside(it, pictureDir) }
        return ComicMiningContext(text, offset, documentTitle?.takeIf { it.isNotBlank() }, picture?.absolutePath)
    }

    /**
     * Gives the popup's first entry the manga context. The popup looked up [query]; when it is
     * the sentence from [ComicMiningContext.sentenceOffset] on, the sentence and offset are used
     * (so the card's sentence is the whole bubble with the word in bold); the title and picture
     * are used either way.
     */
    fun applyTo(popup: LookupPopupItem, mining: ComicMiningContext?, query: String): LookupPopupItem {
        mining ?: return popup
        val state = popup.state
        val matches = query.isNotEmpty() && mining.sentence.regionMatches(mining.sentenceOffset, query, 0, query.length)
        val anki = state.ankiContext.copy(
            sentence = if (matches) mining.sentence else state.ankiContext.sentence,
            sentenceOffset = if (matches) mining.sentenceOffset else state.ankiContext.sentenceOffset,
            documentTitle = mining.documentTitle ?: state.ankiContext.documentTitle,
            coverPath = mining.picturePath ?: state.ankiContext.coverPath,
        )
        val selection = if (matches) {
            state.selection.copy(sentence = mining.sentence, sentenceOffset = mining.sentenceOffset)
        } else {
            state.selection
        }
        return popup.copy(state = state.copy(selection = selection, ankiContext = anki))
    }

    private fun isInside(file: File, dir: File): Boolean = runCatching {
        val parent = dir.canonicalFile
        val canonical = file.canonicalFile
        canonical.isFile && canonical.path.startsWith(parent.path + File.separator)
    }.getOrDefault(false)
}

/** For upstream's ProcessTextLookupActivity: the manga context its intent carries, if any. */
@Composable
internal fun rememberComicMiningContext(): ComicMiningContext? {
    val context = LocalContext.current
    return remember(context) {
        val activity = context as? Activity
        ComicLookupExtras.fromIntent(activity?.intent, ComicAnkiPictures.directory(context.cacheDir))
    }
}

/** Crops of manga bubbles for Anki pictures, kept in the cache (the newest few only). */
@Singleton
internal class ComicAnkiPictures @Inject constructor(
    @param:CacheDir private val cacheDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun write(bitmap: Bitmap): File = withContext(io) {
        val dir = directory(cacheDir).apply { mkdirs() }
        val scale = minOf(1f, MaxEdgePx.toFloat() / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
        } else {
            bitmap
        }
        val file = File(dir, "comic-${UUID.randomUUID()}.jpg")
        try {
            FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, JpegQuality, it) }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        dir.listFiles()?.filter { it.isFile && it != file }?.sortedByDescending { it.lastModified() }
            ?.drop(KeepFiles - 1)?.forEach { it.delete() }
        file
    }

    companion object {
        private const val MaxEdgePx = 720
        private const val JpegQuality = 85
        private const val KeepFiles = 20

        fun directory(cacheDir: File): File = File(cacheDir, "shiori-anki")

        /** A bubble's box plus a small margin, so the picture is not cut at the letters. */
        fun pictureRegion(box: ComicRegionRect, margin: Float = 0.015f): ComicRegionRect = ComicRegionRect(
            left = (box.left - margin).coerceIn(0f, 1f),
            top = (box.top - margin).coerceIn(0f, 1f),
            right = (box.right + margin).coerceIn(0f, 1f),
            bottom = (box.bottom + margin).coerceIn(0f, 1f),
        )
    }
}
