package moe.antimony.hoshi.features.news

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** One feed item: a headline and its lead paragraph. */
internal data class NhkNewsItem(
    val title: String,
    val link: String,
    /** The feed's guid, or the link when the feed gives none. Used to drop the same story in two feeds. */
    val key: String,
    /** Lead paragraph(s), already unescaped. Blank lines in the feed separate paragraphs. */
    val lead: String,
    val publishedAt: Instant,
)

internal object NhkRssParser {
    /**
     * Items of an RSS 2.0 document. Items without a headline, a link or a readable date are skipped,
     * so one odd item never sinks the whole feed. Throws [NewsFeedFormatException] when the document
     * is not an RSS channel at all.
     */
    fun parse(xml: String): List<NhkNewsItem> {
        val document = Jsoup.parse(xml, "", Parser.xmlParser())
        val channel = document.selectFirst("rss > channel")
            ?: throw NewsFeedFormatException("Not an RSS 2.0 feed")
        return channel.children().filter { it.tagName() == "item" }.mapNotNull(::item)
    }

    private fun item(element: Element): NhkNewsItem? {
        val title = element.childText("title")?.let(::singleLine)?.takeIf { it.isNotBlank() } ?: return null
        val link = element.childText("link")?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: return null
        val published = element.childText("pubDate")?.let(::parseDate) ?: return null
        val guid = element.childText("guid")?.trim()?.takeIf { it.isNotBlank() }
        return NhkNewsItem(
            title = title,
            link = link,
            key = guid ?: link,
            lead = element.childText("description")?.let(::paragraphs).orEmpty(),
            publishedAt = published,
        )
    }

    private fun Element.childText(tag: String): String? =
        children().firstOrNull { it.tagName() == tag }?.wholeText()

    internal fun parseDate(raw: String): Instant? =
        runCatching { OffsetDateTime.parse(raw.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()

    private fun singleLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    /** Keeps the feed's paragraph breaks (blank lines) and folds every other run of whitespace. */
    private fun paragraphs(text: String): String =
        text.split(Regex("\\n\\s*\\n"))
            .map(::singleLine)
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}

internal class NewsFeedFormatException(message: String) : Exception(message)
