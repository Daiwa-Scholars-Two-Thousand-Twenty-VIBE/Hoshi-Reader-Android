package moe.antimony.hoshi.features.translation

import moe.antimony.hoshi.features.tts.TtsSentence

internal data class SurroundingSentenceContext(
    val preceding: List<String>,
    val following: List<String>,
)

/** Extracts up to [maxBefore] preceding and [maxAfter] following sentences around the tapped sentence. */
internal object TranslationContextExtractor {
    private const val MAX_CONTEXT_SENTENCE_CHARS = 300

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
        return SurroundingSentenceContext(preceding = preceding, following = following)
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
