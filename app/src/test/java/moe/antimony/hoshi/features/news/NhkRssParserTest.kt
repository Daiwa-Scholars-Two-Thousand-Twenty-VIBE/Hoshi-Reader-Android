package moe.antimony.hoshi.features.news

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NhkRssParserTest {
    private fun fixture(name: String): String = checkNotNull(javaClass.getResource("/news/$name")) { name }.readText()

    @Test
    fun parsesSavedNhkOneEconomyFeed() {
        val items = NhkRssParser.parse(fixture("nhk-cat5.xml"))

        assertEquals(6, items.size)
        val first = items.first()
        assertEquals("架空市 新しい市立図書館が開館", first.title)
        assertEquals("https://news.web.nhk/newsweb/na/nd-20261220test0001", first.link)
        assertEquals("https://news.web.nhk/newsweb/na/nd-20261220test0001", first.key)
        assertEquals(Instant.parse("2026-12-20T04:55:22Z"), first.publishedAt)
        assertTrue(first.lead.startsWith("架空市で20日、新しい市立図書館が開館しました。"))
        assertEquals(Instant.parse("2026-12-18T15:05:04Z"), items.last().publishedAt)
    }

    @Test
    fun keepsParagraphBreaksOfTheLead() {
        val items = NhkRssParser.parse(fixture("nhk-cat1.xml"))
        val crash = items.single { it.title.startsWith("架空県試験市") }

        assertEquals(
            listOf(
                "警察と消防によりますと、20日午前11時40分ごろ架空県試験市の交差点で車が歩行者をはね、3人が病院に運ばれたということです。",
                "詳しいけがの状況などは分かっていません。",
                "警察と消防…",
            ),
            crash.lead.lines(),
        )
    }

    @Test
    fun unescapesEntitiesAndSkipsItemsWithoutDateOrLink() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <rss version="2.0"><channel><title>t</title>
              <item>
                <title>テスト見出し“引用符と記号の扱いを確認&quot; &amp; 3&lt;4</title>
                <link>https://news.web.nhk/newsweb/na/nd-1</link>
                <description><![CDATA[リード<文>]]></description>
                <pubDate>Fri, 18 Dec 2026 09:05:00 +0900</pubDate>
              </item>
              <item><title>no date</title><link>https://news.web.nhk/newsweb/na/nd-2</link></item>
              <item><title>bad date</title><link>https://news.web.nhk/newsweb/na/nd-3</link><pubDate>yesterday</pubDate></item>
              <item><title>no link</title><pubDate>Fri, 18 Dec 2026 09:05:00 +0900</pubDate></item>
            </channel></rss>
        """.trimIndent()

        val items = NhkRssParser.parse(xml)

        assertEquals(1, items.size)
        assertEquals("テスト見出し“引用符と記号の扱いを確認\" & 3<4", items.single().title)
        assertEquals("リード<文>", items.single().lead)
        // No guid: the link identifies the story.
        assertEquals("https://news.web.nhk/newsweb/na/nd-1", items.single().key)
        assertEquals(Instant.parse("2026-12-18T00:05:00Z"), items.single().publishedAt)
    }

    @Test
    fun rejectsADocumentThatIsNotAnRssChannel() {
        assertThrows(NewsFeedFormatException::class.java) {
            NhkRssParser.parse("<html><body>404 Not Found</body></html>")
        }
    }
}
