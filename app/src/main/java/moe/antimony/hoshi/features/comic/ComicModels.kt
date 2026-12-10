package moe.antimony.hoshi.features.comic

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ComicFormat {
    Cbz,
    Pdf,
    ImageFolder,
}

@Serializable
enum class ComicReadingDirection {
    Rtl,
    Ltr,
}

@Serializable
enum class ComicFitMode {
    FitPage,
    FitWidth,
}

@Serializable
data class ComicBookEntry(
    val id: String,
    val title: String,
    val format: ComicFormat,
    val fileName: String,
    val coverFileName: String? = null,
    val mokuroFileName: String? = null,
    val pageCount: Int,
    val currentPage: Int = 0,
    val readingDirection: ComicReadingDirection = ComicReadingDirection.Rtl,
    val fitMode: ComicFitMode = ComicFitMode.FitPage,
    val lastAccess: Long = 0L,
    /** Contrast and gamma for this book only; null follows the global comic setting. */
    val pageTone: ComicPageTone? = null,
) {
    val hasMokuro: Boolean get() = !mokuroFileName.isNullOrBlank()
    val progressFraction: Float
        get() = if (pageCount <= 1) 0f else (currentPage.toFloat() / (pageCount - 1).toFloat()).coerceIn(0f, 1f)
}

@Serializable
internal data class ComicLibraryIndex(
    val books: List<ComicBookEntry> = emptyList(),
)

@Serializable
data class MokuroDocument(
    val version: String = "",
    val title: String = "",
    val volume: String = "",
    val pages: List<MokuroPage> = emptyList(),
)

@Serializable
data class MokuroPage(
    @SerialName("img_path")
    val imgPath: String = "",
    @SerialName("img_width")
    val imgWidth: Int = 0,
    @SerialName("img_height")
    val imgHeight: Int = 0,
    val blocks: List<MokuroBlock> = emptyList(),
)

@Serializable
data class MokuroBlock(
    val box: List<Double> = emptyList(),
    val vertical: Boolean = true,
    val lines: List<String> = emptyList(),
) {
    val text: String get() = lines.joinToString("").trim()

    fun normalizedRect(imgWidth: Int, imgHeight: Int): ComicRegionRect? {
        if (box.size < 4 || imgWidth <= 0 || imgHeight <= 0) return null
        val x1 = (box[0] / imgWidth.toDouble()).toFloat().coerceIn(0f, 1f)
        val y1 = (box[1] / imgHeight.toDouble()).toFloat().coerceIn(0f, 1f)
        val x2 = (box[2] / imgWidth.toDouble()).toFloat().coerceIn(0f, 1f)
        val y2 = (box[3] / imgHeight.toDouble()).toFloat().coerceIn(0f, 1f)
        if (x2 <= x1 || y2 <= y1) return null
        return ComicRegionRect(x1, y1, x2, y2)
    }
}

data class ComicRegionRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun isMeaningful(): Boolean = width >= 0.02f && height >= 0.02f

    fun normalized(): ComicRegionRect = ComicRegionRect(
        left = minOf(left, right).coerceIn(0f, 1f),
        top = minOf(top, bottom).coerceIn(0f, 1f),
        right = maxOf(left, right).coerceIn(0f, 1f),
        bottom = maxOf(top, bottom).coerceIn(0f, 1f),
    )
}

enum class ComicOcrSource {
    Mokuro,
    MlKitOffline,
    VisionLlm,
}

data class ComicOcrResult(
    val text: String,
    val source: ComicOcrSource,
    val visionTranslation: String? = null,
    val visionNotes: String? = null,
    val model: String? = null,
)

data class ComicDictionaryEntry(
    val matched: String,
    val expression: String,
    val reading: String,
    val definitions: List<Pair<String, String>>,
)
