package moe.antimony.hoshi.features.translation

import moe.antimony.hoshi.features.dictionary.LookupPopupItem
import moe.antimony.hoshi.features.dictionary.LookupPopupState
import moe.antimony.hoshi.features.reader.ReaderLookupPopupBridgeMessage
import moe.antimony.hoshi.features.reader.ReaderLookupPopupFramePayload
import moe.antimony.hoshi.features.reader.ReaderLookupPopupViewport
import moe.antimony.hoshi.features.reader.ReaderSelectionData
import moe.antimony.hoshi.features.reader.ReaderSelectionRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPopupHookTest {
    private val root = LookupPopupItem(
        id = "root",
        readerChapterIndex = 1,
        state = LookupPopupState(
            selection = ReaderSelectionData(
                text = "静か",
                sentence = "部屋はとても静かだった。",
                rect = ReaderSelectionRect(10.0, 100.0, 20.0, 20.0),
                normalizedOffset = 6,
            ),
            results = emptyList(),
            popupActionBar = false,
            isVertical = false,
        ),
    )

    @Test
    fun rootPopupExposesTranslateActionAndAdjustsActionBarWhenAvailable() {
        val payload = ReaderLookupPopupFramePayload.fromPopup(
            popup = root,
            popupIndex = 0,
            viewport = ReaderLookupPopupViewport(400.0, 800.0),
            translateAvailable = true,
        )
        assertTrue(payload.translateVisible)
        assertTrue(payload.actionBarVisible)
        assertEquals(payload.frame.top + 37.0, payload.selectionOffsetY, 0.0)
    }

    @Test
    fun childPopupBlankSentenceAndDisabledTranslationHideTranslateAction() {
        val child = ReaderLookupPopupFramePayload.fromPopup(
            popup = root,
            popupIndex = 1,
            viewport = ReaderLookupPopupViewport(400.0, 800.0),
            translateAvailable = true,
        )
        assertFalse(child.translateVisible)
        assertFalse(child.actionBarVisible)

        val disabled = ReaderLookupPopupFramePayload.fromPopup(
            popup = root,
            popupIndex = 0,
            viewport = ReaderLookupPopupViewport(400.0, 800.0),
            translateAvailable = false,
        )
        assertFalse(disabled.translateVisible)
        assertFalse(disabled.actionBarVisible)

        val blankSentence = ReaderLookupPopupFramePayload.fromPopup(
            popup = root.copy(
                state = root.state.copy(selection = root.state.selection.copy(sentence = "   ")),
            ),
            popupIndex = 0,
            viewport = ReaderLookupPopupViewport(400.0, 800.0),
            translateAvailable = true,
        )
        assertFalse(blankSentence.translateVisible)
    }

    @Test
    fun parsesTranslateSentenceBridgeMessage() {
        assertEquals(
            ReaderLookupPopupBridgeMessage.TranslateSentence("root", null),
            ReaderLookupPopupBridgeMessage.fromJson("""{"name":"translateSentence","popupId":"root"}"""),
        )
    }
}
