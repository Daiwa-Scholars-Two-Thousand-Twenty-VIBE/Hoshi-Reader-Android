package moe.antimony.hoshi.shiori

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Upstream's LocalizationResourceTest only reads strings.xml, so Shiori's own file gets its own parity check. */
class ShioriStringsTest {
    private fun read(path: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$path"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index)
            node.attributes.getNamedItem("name").nodeValue to node.textContent
        }
    }

    @Test
    fun simplifiedChineseDefinesEveryShioriString() {
        val en = read("values/strings_shiori.xml")
        val zh = read("values-zh-rCN/strings_shiori.xml")
        assertTrue(en.isNotEmpty())
        assertEquals(en.keys, zh.keys)
        zh.forEach { (name, value) -> assertTrue("$name is blank", value.isNotBlank()) }
    }

    @Test
    fun shioriStringsDoNotShadowUpstreamStrings() {
        val upstream = read("values/strings.xml").keys
        val shiori = read("values/strings_shiori.xml").keys
        assertEquals(emptySet<String>(), upstream intersect shiori)
    }
}
