package moe.antimony.hoshi.features.translation

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationTryFirstTest {
    private val request = TranslationRequest(sentence = "猫が窓から外を見ていた。")

    @Test
    fun tryFirstHidesTranslationsUntilRevealed() {
        val opened = SentenceTranslationUiState.opened(request, tryFirst = true, offlineModelDownloading = false)
        assertTrue(opened.translationHidden)
        assertEquals(TranslationSectionState.Loading, opened.offlineState)

        val revealed = opened.reveal()
        assertFalse(revealed.translationHidden)
        // A late settings load must not hide what the reader already revealed.
        assertFalse(revealed.withTryFirst(true).translationHidden)
    }

    @Test
    fun tryFirstOffShowsTranslationsAtOnce() {
        val opened = SentenceTranslationUiState.opened(request, tryFirst = false, offlineModelDownloading = false)
        assertFalse(opened.translationHidden)
        // Settings that load after the sheet opened still apply to that sentence.
        assertTrue(opened.withTryFirst(true).translationHidden)
    }

    @Test
    fun newSentenceStartsHiddenAgain() {
        val first = SentenceTranslationUiState.opened(request, tryFirst = true, offlineModelDownloading = false).reveal()
        assertFalse(first.translationHidden)
        val next = SentenceTranslationUiState.opened(request.copy(sentence = "次の文。"), tryFirst = true, offlineModelDownloading = false)
        assertTrue(next.translationHidden)
    }

    @Test
    fun tryFirstDefaultsOffIncludingForSavedSettingsFromOlderVersions() {
        assertFalse(TranslationSettings().tryFirst)
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString<TranslationSettings>("""{"enabled":true,"llmEnabled":true}""")
        assertFalse(old.tryFirst)
    }
}
