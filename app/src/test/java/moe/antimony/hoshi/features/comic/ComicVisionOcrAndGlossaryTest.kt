package moe.antimony.hoshi.features.comic

import kotlinx.coroutines.test.runTest
import moe.antimony.hoshi.features.translation.LlmProvider
import moe.antimony.hoshi.features.translation.TranslationException
import moe.antimony.hoshi.features.translation.TranslationFailure
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicVisionOcrAndGlossaryTest {
    @Test
    fun runsAnthropicVisionOcrWithBase64ImageAndRedactsSecretsOn401() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "content": [
                        {
                          "type": "text",
                          "text": "```json\n{\"text\":\"何してるんだよ\",\"translation\":\"What are you doing?\",\"notes\":\"• てる = casual contraction of ている\"}\n```"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"invalid x-api-key sk-ant-secret-999"}}"""),
        )
        server.start()
        try {
            val client = VisionLlmOcrClient(OkHttpClient())
            val sampleJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

            val result = client.recognizeAndTranslate(
                jpegBytes = sampleJpeg,
                provider = LlmProvider.Anthropic,
                endpointUrl = server.url("/v1/messages").toString(),
                apiKey = "sk-ant-secret-999",
                model = "claude-haiku-5-5",
                includeGrammarNotes = true,
                targetLanguageCode = "en",
            )

            assertEquals("何してるんだよ", result.text)
            assertEquals(ComicOcrSource.VisionLlm, result.source)
            assertEquals("What are you doing?", result.visionTranslation)
            assertEquals("• てる = casual contraction of ている", result.visionNotes)
            assertEquals("claude-haiku-5-5", result.model)

            val recorded = server.takeRequest()
            assertEquals("sk-ant-secret-999", recorded.getHeader("x-api-key"))
            assertEquals("2023-06-01", recorded.getHeader("anthropic-version"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("\"type\":\"image\""))
            assertTrue(body.contains("\"media_type\":\"image/jpeg\""))

            val error = runCatching {
                client.recognizeAndTranslate(
                    jpegBytes = sampleJpeg,
                    provider = LlmProvider.Anthropic,
                    endpointUrl = server.url("/v1/messages").toString(),
                    apiKey = "sk-ant-secret-999",
                    model = "claude-haiku-5-5",
                    includeGrammarNotes = false,
                    targetLanguageCode = "en",
                )
            }.exceptionOrNull() as? TranslationException

            assertTrue(error != null)
            assertEquals(TranslationFailure.Authentication, error!!.failure)
            assertFalse(error.message.orEmpty().contains("sk-ant-secret-999"))
            assertTrue(error.message.orEmpty().contains("***"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun runsOpenRouterVisionOcrWithImageUrlDataUri() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "content": "{\"text\":\"もう帰ろう\",\"translation\":\"Let's go home already.\"}"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val client = VisionLlmOcrClient(OkHttpClient())
            val result = client.recognizeAndTranslate(
                jpegBytes = byteArrayOf(1, 2, 3, 4),
                provider = LlmProvider.OpenRouter,
                endpointUrl = server.url("/api/v1/chat/completions").toString(),
                apiKey = "sk-or-secret-abc",
                model = "google/gemini-3.8-flash",
                includeGrammarNotes = false,
                targetLanguageCode = "en",
            )

            assertEquals("もう帰ろう", result.text)
            assertEquals("Let's go home already.", result.visionTranslation)
            assertNull(result.visionNotes)

            val recorded = server.takeRequest()
            assertEquals("Bearer sk-or-secret-abc", recorded.getHeader("Authorization"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("\"type\":\"image_url\""))
            assertTrue(body.contains("data:image/jpeg;base64,"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsReadablePlainTextFromYomitanStructuredJsonAndHtml() {
        val structured = """
            {
              "type": "structured-content",
              "content": [
                {
                  "tag": "ul",
                  "content": [
                    {
                      "tag": "li",
                      "content": [
                        "to eat (",
                        {"tag": "ruby", "content": ["食", {"tag": "rt", "content": "た"}]},
                        "べる)"
                      ]
                    },
                    {
                      "tag": "li",
                      "content": "to live on"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val extracted = ComicDictionaryLookupService.extractReadableGlossary(structured)
        assertTrue(extracted.contains("to eat (食べる)"))
        assertFalse("Ruby <rt> reading should be stripped", extracted.contains("食たべる"))
        assertTrue(extracted.contains("to live on"))

        val plainArray = """["to eat", "to live on"]"""
        assertEquals("to eat; to live on", ComicDictionaryLookupService.extractReadableGlossary(plainArray))

        val html = "<div><b>quietly</b>; gently</div>"
        assertEquals("quietly; gently", ComicDictionaryLookupService.extractReadableGlossary(html))
    }

    @Test
    fun visionParserHandlesArrayNotesAndBlankJsonTextWithoutLeakingJson() {
        val client = VisionLlmOcrClient(OkHttpClient())
        val withArrayNotes = client.parseVisionOcrResponse(
            rawAssistant = """{"text":"行こう","translation":"Let's go","notes":["• volitional form","• casual"]}""",
            model = "claude-haiku-5-5",
            includeGrammarNotes = true,
        )
        assertEquals("行こう", withArrayNotes.text)
        assertEquals("• volitional form\n• casual", withArrayNotes.visionNotes)

        val emptyText = client.parseVisionOcrResponse(
            rawAssistant = """{"text":"","translation":""}""",
            model = "claude-haiku-5-5",
            includeGrammarNotes = true,
        )
        assertEquals("", emptyText.text)
    }
}
