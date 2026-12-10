package moe.antimony.hoshi.features.comic

import java.io.File
import java.nio.file.Files
import moe.antimony.hoshi.features.anki.AnkiFieldTemplates
import moe.antimony.hoshi.features.anki.AnkiHandlebarRenderer
import moe.antimony.hoshi.features.anki.AnkiMiningPayload
import moe.antimony.hoshi.features.anki.AnkiNoteType
import moe.antimony.hoshi.features.dictionary.LookupPopupItem
import moe.antimony.hoshi.features.dictionary.LookupPopupState
import moe.antimony.hoshi.features.reader.ReaderSelectionData
import moe.antimony.hoshi.features.reader.ReaderSelectionRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComicAnkiMiningTest {
    private val bubble = "お前、誰だ？"

    private fun popupFor(query: String): LookupPopupItem = LookupPopupItem(
        state = LookupPopupState(
            selection = ReaderSelectionData(
                text = query,
                sentence = query,
                rect = ReaderSelectionRect(0.0, 0.0, 1.0, 1.0),
                normalizedOffset = 0,
                sentenceOffset = 0,
            ),
            results = emptyList(),
        ),
    )

    // Hoshi's own Lapis defaults; a user's custom mapping goes through the same handlebars.
    private val lapisFields = AnkiFieldTemplates.defaultMappings(
        AnkiNoteType(id = 1, name = "Lapis", fields = listOf("Expression", "Sentence", "Picture", "MiscInfo")),
    )

    @Test
    fun bubbleBecomesSentenceTitleAndPictureOnTheCard() {
        val mining = ComicLookupExtras.miningContext(bubble, tappedOffset = 3, documentTitle = "ワンピース 1巻", picturePath = "/cache/shiori-anki/comic-1.jpg")
        assertNotNull(mining)
        mining!!
        assertEquals("誰だ？", mining.query)

        val popup = ComicLookupExtras.applyTo(popupFor(mining.query), mining, mining.query)
        val context = popup.state.ankiContext
        val payload = AnkiMiningPayload(expression = "誰", matched = "誰")
        val fields = lapisFields.mapValues { (_, template) -> AnkiHandlebarRenderer.render(template, payload, context) }

        assertEquals("お前、<b>誰</b>だ？", fields["Sentence"])
        assertEquals("/cache/shiori-anki/comic-1.jpg", fields["Picture"])
        assertEquals("ワンピース 1巻", fields["MiscInfo"])
        assertEquals("誰", fields["Expression"])
        assertEquals(bubble, popup.state.selection.sentence)
        assertEquals(3, popup.state.selection.sentenceOffset)
    }

    @Test
    fun repeatedWordIsBoldedWhereItWasTapped() {
        val sentence = "誰だ、誰だ"
        val mining = ComicLookupExtras.miningContext(sentence, tappedOffset = 3, documentTitle = null, picturePath = null)!!
        val popup = ComicLookupExtras.applyTo(popupFor(mining.query), mining, mining.query)
        val rendered = AnkiHandlebarRenderer.render("{sentence}", AnkiMiningPayload(expression = "誰", matched = "誰"), popup.state.ankiContext)
        assertEquals("誰だ、<b>誰</b>だ", rendered)
    }

    @Test
    fun editedQueryKeepsUpstreamSentenceButStillGetsTitleAndPicture() {
        val mining = ComicLookupExtras.miningContext(bubble, tappedOffset = 3, documentTitle = "Title", picturePath = "/p.jpg")!!
        val popup = ComicLookupExtras.applyTo(popupFor("別の言葉"), mining, "別の言葉")
        assertEquals("別の言葉", popup.state.ankiContext.sentence)
        assertEquals("別の言葉", popup.state.selection.sentence)
        assertEquals("Title", popup.state.ankiContext.documentTitle)
        assertEquals("/p.jpg", popup.state.ankiContext.coverPath)
    }

    @Test
    fun noMangaContextLeavesThePopupAlone() {
        val popup = popupFor("誰")
        assertEquals(popup, ComicLookupExtras.applyTo(popup, null, "誰"))
    }

    @Test
    fun tappedOffsetSkipsLeadingSpacesAndRejectsBlankText() {
        val mining = ComicLookupExtras.miningContext("  誰だ", tappedOffset = 0, documentTitle = " ", picturePath = null)!!
        assertEquals(2, mining.sentenceOffset)
        assertEquals("誰だ", mining.query)
        assertNull(mining.documentTitle)
        assertNull(ComicLookupExtras.miningContext("   ", 0, null, null))
        assertNull(ComicLookupExtras.miningContext("誰だ   ", 2, null, null))
        assertEquals(0, ComicLookupExtras.miningContext("誰だ", null, null, null)!!.sentenceOffset)
    }

    @Test
    fun picturePathOutsideTheCropFolderIsDropped() {
        val cache = Files.createTempDirectory("shiori-anki-test").toFile()
        try {
            val dir = ComicAnkiPictures.directory(cache).apply { mkdirs() }
            val inside = File(dir, "comic-a.jpg").apply { writeText("x") }
            val outside = File(cache, "secret.txt").apply { writeText("x") }
            val sneaky = File(dir, "../secret.txt")

            assertEquals(inside.absolutePath, ComicLookupExtras.fromExtras(bubble, 0, "T", inside.path, dir)!!.picturePath)
            assertNull(ComicLookupExtras.fromExtras(bubble, 0, "T", outside.path, dir)!!.picturePath)
            assertNull(ComicLookupExtras.fromExtras(bubble, 0, "T", sneaky.path, dir)!!.picturePath)
            assertNull(ComicLookupExtras.fromExtras(bubble, 0, "T", File(dir, "missing.jpg").path, dir)!!.picturePath)
            assertNull(ComicLookupExtras.fromExtras(bubble, bubble.length, "T", null, dir))
            assertNull(ComicLookupExtras.fromExtras(null, 0, "T", null, dir))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun pictureRegionAddsMarginInsideThePage() {
        val region = ComicAnkiPictures.pictureRegion(ComicRegionRect(0.005f, 0.4f, 0.5f, 0.995f), margin = 0.02f)
        assertEquals(0f, region.left, 0.0001f)
        assertEquals(0.38f, region.top, 0.0001f)
        assertEquals(0.52f, region.right, 0.0001f)
        assertEquals(1f, region.bottom, 0.0001f)
    }
}
