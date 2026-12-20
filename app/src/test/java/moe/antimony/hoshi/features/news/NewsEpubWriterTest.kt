package moe.antimony.hoshi.features.news

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import moe.antimony.hoshi.epub.EpubBookParser
import moe.antimony.hoshi.epub.readPackedEpubAuthor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Document

class NewsEpubWriterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val generatedAt = Instant.parse("2026-12-20T20:31:07.123Z")

    private fun issue(): NewsIssue {
        val economy = NhkNewsFeeds.sections[0]
        val society = NhkNewsFeeds.sections[1]
        return NewsIssue(
            date = LocalDate.of(2026, 12, 21),
            generatedAt = generatedAt,
            zone = tokyo,
            sections = listOf(
                NewsIssueSection(
                    economy,
                    listOf(
                        NhkNewsItem(
                            title = "架空中央銀行 政策金利を据え置き & \"検討\" <速報>",
                            link = "https://news.web.nhk/newsweb/na/nd-1?a=1&b=2",
                            key = "nd-1",
                            lead = "架空中央銀行は会合で政策金利を据え置きました。\n詳しい内容は分かっていません。",
                            publishedAt = Instant.parse("2026-12-18T20:06:00Z"),
                        ),
                    ),
                ),
                NewsIssueSection(
                    society,
                    listOf(
                        NhkNewsItem(
                            title = "架空市 新しい市立図書館が開館",
                            link = "https://news.web.nhk/newsweb/na/nd-2",
                            key = "nd-2",
                            lead = "架空市で新しい図書館が開館しました。\u0001",
                            publishedAt = Instant.parse("2026-12-20T04:55:22Z"),
                        ),
                    ),
                ),
            ),
        )
    }

    private fun writeEpub(): File {
        val file = tempFolder.root.resolve(NewsIssuePlanner.epubFileName(LocalDate.of(2026, 12, 21)))
        file.outputStream().use { NewsEpubWriter.write(issue(), it) }
        return file
    }

    private fun parseXml(bytes: ByteArray): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(bytes))

    @Test
    fun mimetypeIsTheFirstEntryStoredWithoutExtraField() {
        val bytes = ByteArrayOutputStream().also { NewsEpubWriter.write(issue(), it) }.toByteArray()

        // Local file header of the first entry: signature, method 0 (stored), name "mimetype", no extra field.
        assertEquals(0x04034b50, readIntLe(bytes, 0))
        assertEquals(0, readShortLe(bytes, 8))
        val nameLength = readShortLe(bytes, 26)
        assertEquals(0, readShortLe(bytes, 28))
        assertEquals("mimetype", String(bytes, 30, nameLength, Charsets.US_ASCII))
        assertEquals("application/epub+zip", String(bytes, 30 + nameLength, 20, Charsets.US_ASCII))
    }

    @Test
    fun containerPackageNavAndChaptersAreWellFormed() {
        ZipFile(writeEpub()).use { zip ->
            val names = zip.entries().toList().map(ZipEntry::getName)
            assertEquals("mimetype", names.first())
            assertEquals(ZipEntry.STORED, zip.getEntry("mimetype").method)

            val container = parseXml(zip.getInputStream(zip.getEntry("META-INF/container.xml")).readBytes())
            val rootfile = container.getElementsByTagNameNS("*", "rootfile").item(0).attributes
            assertEquals("OEBPS/content.opf", rootfile.getNamedItem("full-path").nodeValue)

            val opf = parseXml(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes())
            fun dc(name: String) = opf.getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", name).item(0).textContent
            assertEquals("NHKニュース 12月21日（月）", dc("title"))
            assertEquals("ja", dc("language"))
            assertEquals("NHK", dc("creator"))
            assertEquals("urn:shiori:nhk-news:2026-12-21", dc("identifier"))
            val metas = opf.getElementsByTagNameNS("*", "meta")
            val modified = (0 until metas.length).map { metas.item(it) }
                .single { it.attributes.getNamedItem("property")?.nodeValue == "dcterms:modified" }.textContent
            assertEquals("2026-12-20T20:31:07Z", modified)
            val spine = opf.getElementsByTagNameNS("*", "spine").item(0)
            assertEquals(null, spine.attributes.getNamedItem("page-progression-direction"))

            val manifest = opf.getElementsByTagNameNS("*", "item")
            val hrefs = (0 until manifest.length).map { manifest.item(it).attributes.getNamedItem("href").nodeValue }
            hrefs.forEach { href -> assertTrue("missing $href", zip.getEntry("OEBPS/$href") != null) }
            val nav = (0 until manifest.length).map { manifest.item(it) }
                .single { it.attributes.getNamedItem("properties")?.nodeValue == "nav" }
            assertEquals("nav.xhtml", nav.attributes.getNamedItem("href").nodeValue)

            // Every XHTML document parses as XML; text and attributes are escaped.
            names.filter { it.endsWith(".xhtml") }.forEach { name -> parseXml(zip.getInputStream(zip.getEntry(name)).readBytes()) }
            val economy = String(zip.getInputStream(zip.getEntry("OEBPS/section-1.xhtml")).readBytes(), Charsets.UTF_8)
            assertTrue(economy.contains("架空中央銀行 政策金利を据え置き &amp; &quot;検討&quot; &lt;速報&gt;"))
            assertTrue(economy.contains("href=\"https://news.web.nhk/newsweb/na/nd-1?a=1&amp;b=2\""))
            assertTrue(economy.contains("<p>詳しい内容は分かっていません。</p>"))
            assertTrue(economy.contains("12月19日 5時06分"))
            assertFalse(economy.contains("writing-mode"))
            val society = String(zip.getInputStream(zip.getEntry("OEBPS/section-2.xhtml")).readBytes(), Charsets.UTF_8)
            assertFalse(society.contains('\u0001'))
            val css = String(zip.getInputStream(zip.getEntry("OEBPS/style.css")).readBytes(), Charsets.UTF_8)
            assertFalse(css.contains("writing-mode"))
        }
    }

    @Test
    fun hoshisOwnParserReadsTheIssueAsAJapaneseBookByNhk() {
        val epub = writeEpub()
        val parser = EpubBookParser(tempFolder.root.resolve("parser-cache")) { null }

        val book = parser.parse(epub)

        assertEquals("NHKニュース 12月21日（月）", book.title)
        assertEquals("ja", book.language)
        assertEquals("NHK", book.author)
        assertEquals("NHK", readPackedEpubAuthor(epub))
        assertEquals(
            listOf("OEBPS/title.xhtml", "OEBPS/section-1.xhtml", "OEBPS/section-2.xhtml"),
            book.chapters.map { it.href },
        )
        assertTrue(book.chapters[1].html.contains("架空中央銀行は会合で政策金利を据え置きました。"))
        val tocLabels = book.toc.map { it.label }
        assertEquals(listOf("NHKニュース 12月21日（月）", "経済", "社会"), tocLabels)
        assertEquals(listOf("架空中央銀行 政策金利を据え置き & \"検討\" <速報>"), book.toc[1].children.map { it.label })
        assertTrue(book.bookInfo.characterCount > 0)
    }

    private fun readShortLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        readShortLe(bytes, offset) or (readShortLe(bytes, offset + 2) shl 16)
}
