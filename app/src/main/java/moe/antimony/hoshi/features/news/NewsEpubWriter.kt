package moe.antimony.hoshi.features.news

import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One day's issue, ready to write. */
internal data class NewsIssue(
    val date: LocalDate,
    val generatedAt: Instant,
    val zone: ZoneId,
    val sections: List<NewsIssueSection>,
) {
    val title: String get() = NewsIssuePlanner.title(date)
    val itemCount: Int get() = sections.sumOf { it.items.size }
}

/**
 * Writes an issue as a small EPUB 3: a title page, then one chapter per section with each story's
 * headline, time, lead and a link to the full article. No writing mode or page direction is set,
 * so the reader's own vertical/horizontal setting applies.
 */
internal object NewsEpubWriter {
    const val MIMETYPE = "application/epub+zip"
    private const val OEBPS = "OEBPS"

    fun write(issue: NewsIssue, output: OutputStream) {
        val zip = ZipOutputStream(output)
        zip.storedEntry("mimetype", MIMETYPE.toByteArray(Charsets.US_ASCII))
        zip.deflatedEntry("META-INF/container.xml", CONTAINER_XML)
        zip.deflatedEntry("$OEBPS/content.opf", packageDocument(issue))
        zip.deflatedEntry("$OEBPS/nav.xhtml", navDocument(issue))
        zip.deflatedEntry("$OEBPS/style.css", STYLE_CSS)
        zip.deflatedEntry("$OEBPS/title.xhtml", titlePage(issue))
        issue.sections.forEachIndexed { index, section ->
            zip.deflatedEntry("$OEBPS/${sectionHref(index)}", sectionPage(issue, index, section))
        }
        zip.finish()
        zip.flush()
    }

    internal fun sectionHref(index: Int) = "section-${index + 1}.xhtml"

    private fun articleId(sectionIndex: Int, itemIndex: Int) = "s${sectionIndex + 1}-${itemIndex + 1}"

    private fun packageDocument(issue: NewsIssue): String = buildString {
        val modified = DateTimeFormatter.ISO_INSTANT.format(issue.generatedAt.truncatedTo(ChronoUnit.SECONDS))
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id" xml:lang="ja">""")
        appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
        appendLine("""    <dc:identifier id="book-id">urn:shiori:nhk-news:${issue.date}</dc:identifier>""")
        appendLine("""    <dc:title>${escape(issue.title)}</dc:title>""")
        appendLine("""    <dc:creator id="creator">NHK</dc:creator>""")
        appendLine("""    <meta refines="#creator" property="role" scheme="marc:relators">aut</meta>""")
        appendLine("""    <dc:publisher>NHK</dc:publisher>""")
        appendLine("""    <dc:language>ja</dc:language>""")
        appendLine("""    <dc:date>${issue.date}</dc:date>""")
        appendLine("""    <dc:source>https://news.web.nhk/newsweb/</dc:source>""")
        appendLine("""    <meta property="dcterms:modified">$modified</meta>""")
        appendLine("""  </metadata>""")
        appendLine("""  <manifest>""")
        appendLine("""    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
        appendLine("""    <item id="style" href="style.css" media-type="text/css"/>""")
        appendLine("""    <item id="title" href="title.xhtml" media-type="application/xhtml+xml"/>""")
        issue.sections.indices.forEach { index ->
            appendLine("""    <item id="section-${index + 1}" href="${sectionHref(index)}" media-type="application/xhtml+xml"/>""")
        }
        appendLine("""  </manifest>""")
        appendLine("""  <spine>""")
        appendLine("""    <itemref idref="title"/>""")
        issue.sections.indices.forEach { index -> appendLine("""    <itemref idref="section-${index + 1}"/>""") }
        appendLine("""  </spine>""")
        appendLine("""</package>""")
    }

    private fun navDocument(issue: NewsIssue): String = xhtml(title = "目次", epub = true) {
        appendLine("""<nav epub:type="toc" id="toc">""")
        appendLine("""<h1>目次</h1>""")
        appendLine("""<ol>""")
        appendLine("""<li><a href="title.xhtml">${escape(issue.title)}</a></li>""")
        issue.sections.forEachIndexed { sectionIndex, section ->
            appendLine("""<li><a href="${sectionHref(sectionIndex)}">${escape(section.section.label)}</a>""")
            appendLine("""<ol>""")
            section.items.forEachIndexed { itemIndex, item ->
                appendLine("""<li><a href="${sectionHref(sectionIndex)}#${articleId(sectionIndex, itemIndex)}">${escape(item.title)}</a></li>""")
            }
            appendLine("""</ol>""")
            appendLine("""</li>""")
        }
        appendLine("""</ol>""")
        appendLine("""</nav>""")
    }

    private fun titlePage(issue: NewsIssue): String = xhtml(title = issue.title) {
        appendLine("""<h1>${escape(issue.title)}</h1>""")
        appendLine("""<p class="meta">${escape(timeLabel(issue.generatedAt, issue.zone))}更新・${issue.itemCount}件</p>""")
        val summary = issue.sections.joinToString("・") { "${it.section.label}${it.items.size}件" }
        appendLine("""<p class="meta">${escape(summary)}</p>""")
        appendLine("""<p class="meta">出典：NHK ONE ニュース（RSS の見出しとリード文）</p>""")
    }

    private fun sectionPage(issue: NewsIssue, sectionIndex: Int, section: NewsIssueSection): String =
        xhtml(title = section.section.label) {
            appendLine("""<h1>${escape(section.section.label)}</h1>""")
            section.items.forEachIndexed { itemIndex, item ->
                appendLine("""<div class="article" id="${articleId(sectionIndex, itemIndex)}">""")
                appendLine("""<h2>${escape(item.title)}</h2>""")
                appendLine("""<p class="meta">${escape(timeLabel(item.publishedAt, issue.zone))}</p>""")
                item.lead.lineSequence().filter { it.isNotBlank() }.forEach { paragraph ->
                    appendLine("""<p>${escape(paragraph)}</p>""")
                }
                appendLine("""<p class="meta"><a href="${escape(item.link)}">NHKで続きを読む</a></p>""")
                appendLine("""</div>""")
            }
        }

    /** "12月21日 5時30分" in the reader's time zone. */
    internal fun timeLabel(instant: Instant, zone: ZoneId): String {
        val local = instant.atZone(zone)
        return "${local.monthValue}月${local.dayOfMonth}日 ${local.hour}時${local.minute.toString().padStart(2, '0')}分"
    }

    private fun xhtml(title: String, epub: Boolean = false, body: StringBuilder.() -> Unit): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<!DOCTYPE html>""")
        val epubNamespace = if (epub) """ xmlns:epub="http://www.idpf.org/2007/ops"""" else ""
        appendLine("""<html xmlns="http://www.w3.org/1999/xhtml"$epubNamespace xml:lang="ja" lang="ja">""")
        appendLine("""<head>""")
        appendLine("""<meta charset="UTF-8"/>""")
        appendLine("""<title>${escape(title)}</title>""")
        appendLine("""<link rel="stylesheet" type="text/css" href="style.css"/>""")
        appendLine("""</head>""")
        appendLine("""<body>""")
        body()
        appendLine("""</body>""")
        appendLine("""</html>""")
    }

    /** XML-escapes text and attribute values and drops characters XML 1.0 does not allow. */
    internal fun escape(text: String): String = buildString(text.length) {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            when {
                codePoint == '&'.code -> append("&amp;")
                codePoint == '<'.code -> append("&lt;")
                codePoint == '>'.code -> append("&gt;")
                codePoint == '"'.code -> append("&quot;")
                codePoint == '\''.code -> append("&apos;")
                codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                    codePoint in 0x20..0xD7FF || codePoint in 0xE000..0xFFFD || codePoint in 0x10000..0x10FFFF ->
                    appendCodePoint(codePoint)
            }
        }
    }

    private fun ZipOutputStream.storedEntry(name: String, bytes: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            crc = CRC32().also { it.update(bytes) }.value
            time = FIXED_ENTRY_TIME
        }
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.deflatedEntry(name: String, text: String) {
        putNextEntry(ZipEntry(name).apply { method = ZipEntry.DEFLATED; time = FIXED_ENTRY_TIME })
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    /** A plain DOS timestamp, so no entry (above all `mimetype`) gets an extra timestamp field. */
    private val FIXED_ENTRY_TIME: Long =
        LocalDate.of(2020, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

    private val CONTAINER_XML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="$OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent() + "\n"

    private val STYLE_CSS = """
        h1 { font-size: 1.3em; }
        h2 { font-size: 1.1em; margin-top: 1.5em; }
        .meta { font-size: 0.8em; }
    """.trimIndent() + "\n"
}
