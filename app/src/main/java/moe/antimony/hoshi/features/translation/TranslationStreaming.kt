package moe.antimony.hoshi.features.translation

/** One Server-Sent Event: the optional `event:` name and the joined `data:` lines. */
internal data class SseEvent(
    val event: String?,
    val data: String,
)

/**
 * Incremental Server-Sent Events parser (WHATWG event-stream rules, minus `id`/`retry`, which we ignore).
 *
 * Feed it text in arbitrary pieces; it buffers partial lines, accepts LF, CRLF and CR line endings
 * (including a CRLF split across two pieces), skips `:` comment lines (keep-alives such as OpenRouter's
 * `: OPENROUTER PROCESSING`), joins multi-line `data:` fields with `\n`, and dispatches on a blank line.
 */
internal class SseEventParser {
    private val line = StringBuilder()
    private val data = StringBuilder()
    private var hasData = false
    private var eventName: String? = null
    private var lastWasCarriageReturn = false

    fun feed(chunk: String): List<SseEvent> {
        val out = ArrayList<SseEvent>(2)
        for (char in chunk) {
            when (char) {
                '\n' -> {
                    if (lastWasCarriageReturn) {
                        lastWasCarriageReturn = false
                    } else {
                        processLine(out)
                    }
                }
                '\r' -> {
                    processLine(out)
                    lastWasCarriageReturn = true
                }
                else -> {
                    lastWasCarriageReturn = false
                    line.append(char)
                }
            }
        }
        return out
    }

    /** Flushes a trailing line without a newline and dispatches any pending event (stream closed). */
    fun finish(): List<SseEvent> {
        val out = ArrayList<SseEvent>(1)
        if (line.isNotEmpty()) processLine(out)
        dispatch(out)
        return out
    }

    private fun processLine(out: MutableList<SseEvent>) {
        val current = line.toString()
        line.setLength(0)
        if (current.isEmpty()) {
            dispatch(out)
            return
        }
        if (current.startsWith(':')) return
        val colon = current.indexOf(':')
        val field = if (colon < 0) current else current.substring(0, colon)
        var value = if (colon < 0) "" else current.substring(colon + 1)
        if (value.startsWith(' ')) value = value.substring(1)
        when (field) {
            "event" -> eventName = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
    }

    private fun dispatch(out: MutableList<SseEvent>) {
        if (hasData) {
            out += SseEvent(event = eventName, data = data.toString())
        }
        data.setLength(0)
        hasData = false
        eventName = null
    }
}

internal data class ParsedTranslationOutput(
    val translation: String,
    val notes: String?,
)

/**
 * Parses the model's tagged answer:
 *
 * ```
 * <translation>
 * ...
 * </translation>
 * <notes>
 * ...
 * </notes>
 * ```
 *
 * Plain tags instead of JSON so a half-finished answer is still readable: while streaming, the translation
 * is shown as soon as its first words arrive and the notes fill in afterwards. Older JSON answers
 * (`{"translation": ..., "notes": ...}`) and untagged plain text are still accepted once complete.
 */
internal object TranslationOutputParser {
    private const val TRANSLATION_OPEN = "<translation>"
    private const val TRANSLATION_CLOSE = "</translation>"
    private const val NOTES_OPEN = "<notes>"
    private const val NOTES_CLOSE = "</notes>"

    fun parse(raw: String, complete: Boolean, includeNotes: Boolean): ParsedTranslationOutput {
        val text = if (complete) OpenAiCompatibleLlmTranslator.stripCodeFence(raw) else raw
        val translationStart = text.indexOf(TRANSLATION_OPEN)
        if (translationStart < 0) {
            return parseUntagged(text, complete, includeNotes)
        }
        val translation = section(text, translationStart + TRANSLATION_OPEN.length, TRANSLATION_CLOSE, complete)
        val notes = if (includeNotes) {
            val notesStart = text.indexOf(NOTES_OPEN, startIndex = translationStart)
            if (notesStart >= 0) {
                section(text, notesStart + NOTES_OPEN.length, NOTES_CLOSE, complete).takeIf { it.isNotBlank() }
            } else {
                null
            }
        } else {
            null
        }
        return ParsedTranslationOutput(translation = translation, notes = notes)
    }

    private fun section(text: String, contentStart: Int, closeTag: String, complete: Boolean): String {
        val close = text.indexOf(closeTag, startIndex = contentStart)
        val body = if (close >= 0) {
            text.substring(contentStart, close)
        } else {
            val open = text.substring(contentStart)
            if (complete) open else trimPartialTag(open)
        }
        return body.trim()
    }

    private fun parseUntagged(text: String, complete: Boolean, includeNotes: Boolean): ParsedTranslationOutput {
        if (complete) {
            val (translation, notes) = OpenAiCompatibleLlmTranslator.parseStructuredTranslationText(text, includeNotes)
            return ParsedTranslationOutput(translation, notes)
        }
        val trimmed = text.trimStart()
        // Wait while the answer could still turn into a tag, JSON or a code fence.
        if (trimmed.isEmpty() || trimmed.startsWith('<') || trimmed.startsWith('{') || trimmed.startsWith('`')) {
            return ParsedTranslationOutput(translation = "", notes = null)
        }
        return ParsedTranslationOutput(translation = trimPartialTag(text).trim(), notes = null)
    }

    /** Drops a trailing `<`, `</`, `</transl`... that may be the start of a closing or opening tag. */
    internal fun trimPartialTag(text: String): String {
        val lastOpen = text.lastIndexOf('<')
        if (lastOpen < 0) return text
        val tail = text.substring(lastOpen)
        if (tail.contains('>')) return text
        val candidates = listOf(TRANSLATION_CLOSE, NOTES_OPEN, NOTES_CLOSE, TRANSLATION_OPEN)
        return if (candidates.any { it.startsWith(tail) }) text.substring(0, lastOpen) else text
    }
}
