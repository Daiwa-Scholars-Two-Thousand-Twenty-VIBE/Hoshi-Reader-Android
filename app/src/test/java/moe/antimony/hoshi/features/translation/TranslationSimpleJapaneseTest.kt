package moe.antimony.hoshi.features.translation

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationSimpleJapaneseTest {
    @Test
    fun systemPromptAsksForSimpleJapaneseNotesButKeepsTheEnglishTranslation() {
        val simple = OpenAiCompatibleLlmTranslator.buildSystemPrompt(
            includeGrammarNotes = true,
            targetLanguageCode = "en",
            explainInSimpleJapanese = true,
        )
        assertTrue(simple.contains("やさしい日本語"))
        assertTrue(simple.contains("JLPT N3"))
        assertTrue(simple.contains("the translation stays in English"))
        assertTrue(simple.contains("natural, faithful English"))

        val english = OpenAiCompatibleLlmTranslator.buildSystemPrompt(includeGrammarNotes = true, targetLanguageCode = "en")
        assertFalse(english.contains("やさしい日本語"))

        // Without notes there is nothing to explain, so the flag changes nothing.
        assertEquals(
            OpenAiCompatibleLlmTranslator.buildSystemPrompt(includeGrammarNotes = false, targetLanguageCode = "en"),
            OpenAiCompatibleLlmTranslator.buildSystemPrompt(
                includeGrammarNotes = false,
                targetLanguageCode = "en",
                explainInSimpleJapanese = true,
            ),
        )
    }

    @Test
    fun requestBodyCarriesTheSimpleJapanesePrompt() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"content":[{"type":"text","text":"<translation>The cat was looking out.</translation><notes>• 「見ていた」は つづいている ようす です。</notes>"}]}"""),
        )
        server.start()
        try {
            val result = OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "猫が外を見ていた。"),
                provider = LlmProvider.Anthropic,
                endpointUrl = server.url("/v1/messages").toString(),
                apiKey = "sk-test",
                model = "claude-haiku-5-5",
                includeGrammarNotes = true,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                explainInSimpleJapanese = true,
            )
            assertEquals("The cat was looking out.", result.translation)
            assertEquals("• 「見ていた」は つづいている ようす です。", result.notes)
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val system = body["system"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertTrue(system.contains("やさしい日本語"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cacheKeySplitsOnSimpleJapaneseOnlyWhenNotesAreOn() {
        val request = TranslationRequest(sentence = "猫が外を見ていた。", selectedWord = "見て")
        fun key(notes: Boolean, simple: Boolean) = TranslationCache.cacheKey(
            request = request,
            provider = LlmProvider.Anthropic,
            model = "claude-haiku-5-5",
            includeGrammarNotes = notes,
            includeSurroundingContext = true,
            targetLanguageCode = "en",
            explainInSimpleJapanese = simple,
        )
        assertNotEquals(key(notes = true, simple = false), key(notes = true, simple = true))
        assertEquals(key(notes = false, simple = false), key(notes = false, simple = true))
    }

    @Test
    fun settingDefaultsOff() {
        assertFalse(TranslationSettings().explainInSimpleJapanese)
    }
}
