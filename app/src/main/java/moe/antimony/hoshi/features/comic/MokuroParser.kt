package moe.antimony.hoshi.features.comic

import java.util.Locale
import kotlinx.serialization.json.Json

internal object MokuroParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(rawJson: String): MokuroDocument {
        val doc = json.decodeFromString<MokuroDocument>(rawJson)
        require(doc.pages.isNotEmpty()) { "Mokuro file contains no pages." }
        return doc
    }

    /** Matches a Mokuro page by normalized relative path first, then unique basename/stem, falling back to zero-based page index. */
    fun findPage(
        document: MokuroDocument,
        pageIndex: Int,
        cbzEntryName: String? = null,
    ): MokuroPage? {
        if (!cbzEntryName.isNullOrBlank()) {
            val targetRel = normalizePath(cbzEntryName)
            val byExactPath = document.pages.firstOrNull { normalizePath(it.imgPath) == targetRel }
            if (byExactPath != null) return byExactPath
            val byPathSuffix = document.pages.firstOrNull { page ->
                val p = normalizePath(page.imgPath)
                p.endsWith("/$targetRel") || targetRel.endsWith("/$p")
            }
            if (byPathSuffix != null) return byPathSuffix
            val targetName = basename(cbzEntryName)
            val byNameMatches = document.pages.filter { basename(it.imgPath) == targetName }
            if (byNameMatches.size == 1) return byNameMatches.first()
            val targetStem = targetName.substringBeforeLast('.')
            val byStemMatches = document.pages.filter { basename(it.imgPath).substringBeforeLast('.') == targetStem }
            if (byStemMatches.size == 1) return byStemMatches.first()
        }
        return document.pages.getOrNull(pageIndex)
    }

    /** Returns neighboring speech-bubble texts on the same page for LLM translation context. */
    fun surroundingBubbleTexts(page: MokuroPage, blockIndex: Int): Pair<List<String>, List<String>> {
        val before = (maxOf(0, blockIndex - 2) until blockIndex)
            .mapNotNull { page.blocks.getOrNull(it)?.text?.takeIf(String::isNotBlank) }
        val after = ((blockIndex + 1)..minOf(page.blocks.lastIndex, blockIndex + 1))
            .mapNotNull { page.blocks.getOrNull(it)?.text?.takeIf(String::isNotBlank) }
        return before to after
    }

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)

    private fun basename(path: String): String =
        path.replace('\\', '/').substringAfterLast('/').lowercase(Locale.ROOT)
}

/** Natural alphanumeric comparator so page2.jpg sorts before page10.jpg in CBZ archives. */
internal object NaturalSortComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        while (ia < a.length && ib < b.length) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = ia
                while (ia < a.length && a[ia].isDigit()) ia++
                val startB = ib
                while (ib < b.length && b[ib].isDigit()) ib++
                val numA = a.substring(startA, ia).trimStart('0')
                val numB = b.substring(startB, ib).trimStart('0')
                if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                // Tie-break by raw digit length (e.g. "01" vs "1")
                val rawLenCmp = (ia - startA).compareTo(ib - startB)
                if (rawLenCmp != 0) return rawLenCmp
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                ia++
                ib++
            }
        }
        return (a.length - ia).compareTo(b.length - ib)
    }
}
