package moe.antimony.hoshi.features.translation

import moe.antimony.hoshi.features.tts.TtsSentence

internal data class SurroundingSentenceContext(
    val preceding: List<String>,
    val following: List<String>,
    /** The fixed chapter block around the sentence (see [TranslationContextExtractor.passageBlock]); may be empty. */
    val passage: String = "",
)

/**
 * Extracts up to [maxBefore] preceding and [maxAfter] following sentences around the tapped sentence,
 * plus a wider chapter passage for the AI.
 */
internal object TranslationContextExtractor {
    private const val MAX_CONTEXT_SENTENCE_CHARS = 300

    /**
     * Target size of one passage block. Japanese runs about one token per character, so a block is
     * roughly 1,000 to 2,000 tokens: above Claude's 512-token minimum for prompt caching on current
     * models, and cheap to send.
     */
    internal const val PASSAGE_BLOCK_CHARS = 1800

    fun extract(
        chapterSentences: List<TtsSentence>,
        targetSentence: String,
        normalizedOffset: Int?,
        maxBefore: Int = 2,
        maxAfter: Int = 1,
    ): SurroundingSentenceContext {
        if (chapterSentences.isEmpty()) return SurroundingSentenceContext(emptyList(), emptyList())
        val trimmedTarget = targetSentence.trim()
        val matchIndex = findSentenceIndex(chapterSentences, trimmedTarget, normalizedOffset)
            ?: return SurroundingSentenceContext(emptyList(), emptyList())
        val beforeStart = (matchIndex - maxBefore).coerceAtLeast(0)
        val afterEnd = (matchIndex + maxAfter).coerceAtMost(chapterSentences.lastIndex)
        val preceding = (beforeStart until matchIndex)
            .map { chapterSentences[it].text.trim().take(MAX_CONTEXT_SENTENCE_CHARS) }
            .filter { it.isNotEmpty() }
        val following = ((matchIndex + 1)..afterEnd)
            .map { chapterSentences[it].text.trim().take(MAX_CONTEXT_SENTENCE_CHARS) }
            .filter { it.isNotEmpty() }
        val passage = passageBlock(chapterSentences, matchIndex)
            .takeIf { it.size > preceding.size + following.size + 1 }
            ?.joinToString("\n")
            .orEmpty()
        return SurroundingSentenceContext(preceding = preceding, following = following, passage = passage)
    }

    /**
     * Splits the chapter into fixed blocks of about [PASSAGE_BLOCK_CHARS] characters, always from the
     * chapter start, and returns the block holding [index]. Every sentence in the same block gets
     * byte-identical passage text, which is what lets the provider reuse its prompt cache when the
     * reader looks up several sentences on the same pages.
     */
    internal fun passageBlock(chapterSentences: List<TtsSentence>, index: Int): List<String> {
        if (index !in chapterSentences.indices) return emptyList()
        val texts = chapterSentences.map { it.text.trim().take(MAX_CONTEXT_SENTENCE_CHARS) }
        var blockStart = 0
        var blockChars = 0
        for (i in texts.indices) {
            val length = texts[i].length
            if (i > blockStart && blockChars + length > PASSAGE_BLOCK_CHARS) {
                if (index < i) return texts.subList(blockStart, i).filter { it.isNotEmpty() }
                blockStart = i
                blockChars = 0
            }
            blockChars += length
        }
        return texts.subList(blockStart, texts.size).filter { it.isNotEmpty() }
    }

    private fun findSentenceIndex(
        sentences: List<TtsSentence>,
        trimmedTarget: String,
        normalizedOffset: Int?,
    ): Int? {
        if (normalizedOffset != null) {
            val bySpan = sentences.indexOfFirst { sentence ->
                sentence.length > 0 && normalizedOffset >= sentence.start && normalizedOffset < sentence.start + sentence.length
            }
            if (bySpan >= 0) return bySpan
            val byNext = sentences.indexOfFirst { sentence ->
                sentence.start + sentence.length > normalizedOffset
            }
            if (byNext >= 0) return byNext
        }
        if (trimmedTarget.isBlank()) return null
        val exact = sentences.indexOfFirst { it.text.trim() == trimmedTarget }
        if (exact >= 0) return exact
        val contains = sentences.indexOfFirst {
            val text = it.text.trim()
            text.isNotEmpty() && (text.contains(trimmedTarget) || trimmedTarget.contains(text))
        }
        return contains.takeIf { it >= 0 }
    }
}
