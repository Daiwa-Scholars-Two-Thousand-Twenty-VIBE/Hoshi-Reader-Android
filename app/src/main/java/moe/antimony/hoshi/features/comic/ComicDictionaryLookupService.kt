package moe.antimony.hoshi.features.comic

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.dictionary.DictionaryRepository
import org.jsoup.Jsoup

internal data class ComicWordLookupResult(
    val effectiveOffset: Int,
    val entries: List<ComicDictionaryEntry>,
)

/** Bridges Comic/OCR text taps directly into Hoshi's offline Yomitan dictionary engine. */
@Singleton
internal class ComicDictionaryLookupService @Inject constructor(
    private val dictionaryRepository: DictionaryRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun lookupAtOffset(text: String, charOffset: Int): ComicWordLookupResult = withContext(io) {
        if (text.isBlank()) return@withContext ComicWordLookupResult(0, emptyList())
        var effectiveOffset = charOffset.coerceIn(0, (text.length - 1).coerceAtLeast(0))
        while (effectiveOffset < text.length && text[effectiveOffset].isWhitespace()) {
            effectiveOffset++
        }
        if (effectiveOffset >= text.length) {
            return@withContext ComicWordLookupResult(charOffset.coerceIn(0, text.lastIndex), emptyList())
        }
        val slice = text.substring(effectiveOffset).take(24).trimEnd()
        if (slice.isEmpty()) return@withContext ComicWordLookupResult(effectiveOffset, emptyList())
        val results = runCatching {
            dictionaryRepository.lookup(text = slice, maxResults = 8, scanLength = 16)
        }.getOrDefault(emptyList())
        val entries = results.map { result ->
            val defs = result.term.glossaries.mapNotNull { entry ->
                val readable = extractReadableGlossary(entry.glossary)
                if (readable.isBlank()) null else entry.dictName to readable
            }
            ComicDictionaryEntry(
                matched = result.matched,
                expression = result.term.expression,
                reading = result.term.reading,
                definitions = defs,
            )
        }
        ComicWordLookupResult(effectiveOffset = effectiveOffset, entries = entries)
    }

    companion object {
        private val json = Json { isLenient = true; ignoreUnknownKeys = true }

        /** Turns Yomitan structured-content JSON or HTML glossary strings into crisp plain text. */
        internal fun extractReadableGlossary(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
                if (parsed != null) {
                    val out = StringBuilder()
                    appendJsonText(parsed, out, isTopLevel = true)
                    val result = out.toString()
                        .replace(Regex("[ \\t]+"), " ")
                        .replace(Regex("\\n{3,}"), "\n\n")
                        .trim()
                    if (result.isNotBlank()) return result
                }
            }
            return if ('<' in trimmed && '>' in trimmed) {
                Jsoup.parseBodyFragment(trimmed).text().trim()
            } else {
                trimmed
            }
        }

        private fun appendJsonText(element: JsonElement, out: StringBuilder, isTopLevel: Boolean = false) {
            when (element) {
                is JsonPrimitive -> {
                    val content = element.contentOrNull ?: return
                    if (content.isNotEmpty()) out.append(content)
                }
                is JsonArray -> {
                    element.forEachIndexed { idx, item ->
                        val beforeLen = out.length
                        appendJsonText(item, out, isTopLevel = false)
                        if (isTopLevel && idx < element.lastIndex && out.length > beforeLen && !out.endsWith("\n") && !out.endsWith(" ")) {
                            out.append("; ")
                        }
                    }
                }
                is JsonObject -> {
                    val tag = (element["tag"] as? JsonPrimitive)?.contentOrNull
                    // Skip ruby reading annotations inside Yomitan structured content to avoid duplicated furigana.
                    if (tag == "rt" || tag == "rp") return
                    val content = element["content"]
                    if (content != null) {
                        appendJsonText(content, out, isTopLevel = false)
                        if (tag in BLOCK_TAGS && !out.endsWith("\n")) out.append('\n')
                    }
                }
            }
        }

        private val BLOCK_TAGS = setOf("li", "p", "div", "tr", "br")
    }
}
