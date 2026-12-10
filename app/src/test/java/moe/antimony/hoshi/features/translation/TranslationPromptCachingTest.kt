package moe.antimony.hoshi.features.translation

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.antimony.hoshi.features.tts.TtsSentence
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPromptCachingTest {
    private val ephemeral = Json.parseToJsonElement("""{"type":"ephemeral"}""")

    private fun chapter(count: Int): List<TtsSentence> = (0 until count).map { i ->
        // 20 characters each, so a 1,800-character block holds 90 sentences.
        val text = "第${i}文。".padEnd(20, 'あ')
        TtsSentence(chapter = 0, start = i * 20, length = 20, text = text)
    }

    private fun requestFor(sentences: List<TtsSentence>, index: Int): TranslationRequest {
        val context = TranslationContextExtractor.extract(
            chapterSentences = sentences,
            targetSentence = sentences[index].text,
            normalizedOffset = sentences[index].start,
        )
        return TranslationRequest(
            sentence = sentences[index].text,
            selectedWord = "第",
            precedingContext = context.preceding,
            followingContext = context.following,
            chapterPassage = context.passage,
        )
    }

    private suspend fun sentBody(
        provider: LlmProvider,
        model: String,
        request: TranslationRequest,
        includeSurroundingContext: Boolean = true,
    ): JsonObject {
        val server = MockWebServer()
        val answer = if (provider == LlmProvider.Anthropic) {
            """{"content":[{"type":"text","text":"<translation>ok</translation>"}]}"""
        } else {
            """{"choices":[{"message":{"content":"<translation>ok</translation>"}}]}"""
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(answer))
        server.start()
        try {
            OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = request,
                provider = provider,
                endpointUrl = server.url("/v1/x").toString(),
                apiKey = "sk-test",
                model = model,
                includeGrammarNotes = true,
                includeSurroundingContext = includeSurroundingContext,
                targetLanguageCode = "en",
            )
            return Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun passageIsTheSameForEverySentenceInOneChapterBlock() {
        val sentences = chapter(400)
        val first = TranslationContextExtractor.extract(sentences, sentences[3].text, sentences[3].start)
        val second = TranslationContextExtractor.extract(sentences, sentences[60].text, sentences[60].start)
        val nextBlock = TranslationContextExtractor.extract(sentences, sentences[120].text, sentences[120].start)
        assertTrue(first.passage.isNotEmpty())
        assertEquals(first.passage, second.passage)
        assertNotEquals(first.passage, nextBlock.passage)
        assertTrue(first.passage.length <= TranslationContextExtractor.PASSAGE_BLOCK_CHARS + 90)
        assertTrue(first.passage.contains(sentences[3].text))
        assertTrue(nextBlock.passage.contains(sentences[120].text))
    }

    @Test
    fun shortChapterSendsNoPassage() {
        val sentences = chapter(4)
        val context = TranslationContextExtractor.extract(sentences, sentences[2].text, sentences[2].start)
        assertEquals("", context.passage)
    }

    @Test
    fun anthropicCachesSystemAndPassageWithOneBreakpointAfterThePassage() = runTest {
        val sentences = chapter(400)
        val body = sentBody(LlmProvider.Anthropic, "claude-haiku-5-5", requestFor(sentences, 10))

        val system = body["system"]!!.jsonArray
        assertEquals(1, system.size)
        assertNull(system[0].jsonObject["cache_control"])

        val content = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(2, content.size)
        val passagePart = content[0].jsonObject
        assertTrue(passagePart["text"]!!.jsonPrimitive.content.startsWith("<passage>"))
        assertEquals(ephemeral, passagePart["cache_control"])
        val sentencePart = content[1].jsonObject
        assertNull(sentencePart["cache_control"])
        assertTrue(sentencePart["text"]!!.jsonPrimitive.content.contains("<target>"))

        assertEquals(1, body.toString().split("\"cache_control\"").size - 1)
    }

    @Test
    fun anthropicCachesTheSystemPromptWhenThereIsNoPassage() = runTest {
        val body = sentBody(
            LlmProvider.Anthropic,
            "claude-haiku-5-5",
            TranslationRequest(sentence = "おはよう。"),
            includeSurroundingContext = false,
        )
        assertEquals(ephemeral, body["system"]!!.jsonArray[0].jsonObject["cache_control"])
        val content = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(1, content.size)
        assertFalse(content[0].jsonObject["text"]!!.jsonPrimitive.content.contains("<passage>"))
    }

    @Test
    fun cachedPrefixIsByteIdenticalForTwoSentencesInTheSameBlock() = runTest {
        val sentences = chapter(400)
        val a = sentBody(LlmProvider.Anthropic, "claude-haiku-5-5", requestFor(sentences, 10))
        val b = sentBody(LlmProvider.Anthropic, "claude-haiku-5-5", requestFor(sentences, 50))
        assertEquals(a["system"], b["system"])
        val aContent = a["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        val bContent = b["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(aContent[0], bContent[0])
        assertNotEquals(aContent[1], bContent[1])
    }

    @Test
    fun openRouterSendsCacheControlOnlyForClaudeModels() = runTest {
        val sentences = chapter(400)
        val claude = sentBody(LlmProvider.OpenRouter, "anthropic/claude-haiku-5.5", requestFor(sentences, 10))
        val claudeUser = claude["messages"]!!.jsonArray[1].jsonObject["content"]
        assertTrue(claudeUser is JsonArray)
        assertEquals(ephemeral, (claudeUser as JsonArray)[0].jsonObject["cache_control"])
        assertNull(claude["temperature"])

        val gemini = sentBody(LlmProvider.OpenRouter, "google/gemini-3.8-flash", requestFor(sentences, 10))
        val geminiUser = gemini["messages"]!!.jsonArray[1].jsonObject["content"]
        assertTrue(geminiUser is JsonPrimitive)
        // Stable passage first so the provider's automatic prefix caching can reuse it.
        assertTrue((geminiUser as JsonPrimitive).content.startsWith("<passage>"))
        assertFalse(gemini.toString().contains("cache_control"))

        val custom = sentBody(LlmProvider.Custom, "claude-haiku-5-5", requestFor(sentences, 10))
        assertTrue(custom["messages"]!!.jsonArray[1].jsonObject["content"] is JsonPrimitive)
        assertFalse(custom.toString().contains("cache_control"))
    }

    @Test
    fun cacheKeyIncludesThePassage() {
        val base = TranslationRequest(sentence = "雨が降ってきた。", chapterPassage = "前の段落。")
        val other = base.copy(chapterPassage = "別の段落。")
        val keyA = TranslationCache.cacheKey(base, LlmProvider.Anthropic, "m", true, true, "en")
        val keyB = TranslationCache.cacheKey(other, LlmProvider.Anthropic, "m", true, true, "en")
        assertNotEquals(keyA, keyB)
        // With context off the passage is not sent, so it must not split the cache either.
        val offA = TranslationCache.cacheKey(base, LlmProvider.Anthropic, "m", true, false, "en")
        val offB = TranslationCache.cacheKey(other, LlmProvider.Anthropic, "m", true, false, "en")
        assertEquals(offA, offB)
    }
}
