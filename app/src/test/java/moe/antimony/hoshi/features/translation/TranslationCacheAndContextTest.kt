package moe.antimony.hoshi.features.translation

import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import moe.antimony.hoshi.features.tts.TtsSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCacheAndContextTest {
    @Test
    fun cachePersistsAcrossInstancesAndClears() = runTest {
        val dir = Files.createTempDirectory("hoshi-translation-cache").toFile()
        try {
            val cache = TranslationCache(dir, Dispatchers.IO)
            val key = TranslationCache.cacheKey(
                request = TranslationRequest(sentence = "月が綺麗ですね。", selectedWord = "綺麗"),
                provider = LlmProvider.Anthropic,
                model = "claude-haiku-5-5",
                includeGrammarNotes = true,
                includeSurroundingContext = true,
                targetLanguageCode = "en",
            )
            assertNull(cache.get(key))

            cache.put(
                key,
                LlmTranslationResult(
                    translation = "The moon is beautiful, isn't it?",
                    notes = "• Classic indirect confession idiom",
                    model = "claude-haiku-5-5",
                    fromCache = false,
                ),
            )
            assertEquals(1, cache.size())

            val reloaded = TranslationCache(dir, Dispatchers.IO)
            val hit = reloaded.get(key)
            assertEquals("The moon is beautiful, isn't it?", hit?.translation)
            assertEquals("• Classic indirect confession idiom", hit?.notes)
            assertTrue(hit?.fromCache == true)

            reloaded.clear()
            assertEquals(0, reloaded.size())
            assertNull(reloaded.get(key))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cacheKeyChangesWhenProviderModelOrNotesSettingChanges() {
        val req = TranslationRequest(sentence = "雨が降ってきた。")
        val keyA = TranslationCache.cacheKey(req, LlmProvider.Anthropic, "model-a", true, true, "en")
        val keyB = TranslationCache.cacheKey(req, LlmProvider.Anthropic, "model-b", true, true, "en")
        val keyC = TranslationCache.cacheKey(req, LlmProvider.Anthropic, "model-a", false, true, "en")
        val keyD = TranslationCache.cacheKey(req, LlmProvider.OpenRouter, "model-a", true, true, "en")
        assertNotEquals(keyA, keyB)
        assertNotEquals(keyA, keyC)
        assertNotEquals(keyA, keyD)
    }

    @Test
    fun extractsSurroundingSentencesByOffsetAndTextFallback() {
        val sentences = listOf(
            TtsSentence(chapter = 0, start = 0, length = 6, text = "一文目です。"),
            TtsSentence(chapter = 0, start = 6, length = 6, text = "二文目です。"),
            TtsSentence(chapter = 0, start = 12, length = 6, text = "三文目です。"),
            TtsSentence(chapter = 0, start = 18, length = 6, text = "四文目です。"),
            TtsSentence(chapter = 0, start = 24, length = 6, text = "五文目です。"),
        )

        val byOffset = TranslationContextExtractor.extract(
            chapterSentences = sentences,
            targetSentence = "三文目です。",
            normalizedOffset = 14,
        )
        assertEquals(listOf("一文目です。", "二文目です。"), byOffset.preceding)
        assertEquals(listOf("四文目です。"), byOffset.following)

        val byTextFallback = TranslationContextExtractor.extract(
            chapterSentences = sentences,
            targetSentence = "五文目です。",
            normalizedOffset = null,
        )
        assertEquals(listOf("三文目です。", "四文目です。"), byTextFallback.preceding)
        assertEquals(emptyList<String>(), byTextFallback.following)
    }

    @Test
    fun credentialResolutionRetainsOnBlankClearsOnRemoveAndRejectsWhitespace() = runTest {
        assertEquals("saved-cipher", resolveTranslationCredential("", "saved-cipher", false) { "new" })
        assertEquals("", resolveTranslationCredential("anything", "saved-cipher", true) { "new" })
        assertEquals("enc:sk-123", resolveTranslationCredential(" sk-123 ", "saved-cipher", false) { "enc:$it" })
        val invalid = runCatching {
            resolveTranslationCredential("sk bad key", "saved-cipher", false) { "enc:$it" }
        }.exceptionOrNull()
        assertTrue(invalid is TranslationException)
    }
}
