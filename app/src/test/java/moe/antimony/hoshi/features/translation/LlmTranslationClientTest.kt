package moe.antimony.hoshi.features.translation

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmTranslationClientTest {
    @Test
    fun translatesOpenRouterStructuredJsonAndSendsContextPrompt() = runTest {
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
                            "content": "{\"translation\":\"She quietly closed the door.\",\"notes\":\"• そっと = gently, quietly\"}"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val client = OpenAiCompatibleLlmTranslator(OkHttpClient())
            val result = client.translate(
                request = TranslationRequest(
                    sentence = "そっとドアを閉めた。",
                    selectedWord = "そっと",
                    precedingContext = listOf("彼女は振り返った。"),
                    followingContext = listOf("廊下は静かだった。"),
                ),
                provider = LlmProvider.OpenRouter,
                endpointUrl = server.url("/v1/chat/completions").toString(),
                apiKey = "sk-test-secret-12345",
                model = "google/gemini-3.8-flash",
                includeGrammarNotes = true,
                includeSurroundingContext = true,
                targetLanguageCode = "en",
            )

            assertEquals("She quietly closed the door.", result.translation)
            assertEquals("• そっと = gently, quietly", result.notes)
            assertEquals("google/gemini-3.8-flash", result.model)
            assertFalse(result.fromCache)

            val recorded = server.takeRequest()
            assertEquals("Bearer sk-test-secret-12345", recorded.getHeader("Authorization"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("彼女は振り返った。"))
            assertTrue(body.contains("そっとドアを閉めた。"))
            assertTrue(body.contains("廊下は静かだった。"))
            assertTrue(body.contains("<focus_word>そっと</focus_word>"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun translatesDirectAnthropicMessagesApiWithHeadersAndRedactsErrors() = runTest {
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
                          "text": "{\"translation\":\"Good morning.\",\"notes\":\"• Polite morning greeting\"}"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val secretKey = "sk-ant-secret-key-999"
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"invalid x-api-key $secretKey"}}"""),
        )
        server.start()
        try {
            val client = OpenAiCompatibleLlmTranslator(OkHttpClient())
            val result = client.translate(
                request = TranslationRequest(sentence = "おはようございます。"),
                provider = LlmProvider.Anthropic,
                endpointUrl = server.url("/v1/messages").toString(),
                apiKey = secretKey,
                model = "claude-haiku-5-5",
                includeGrammarNotes = true,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
            )
            assertEquals("Good morning.", result.translation)
            assertEquals("• Polite morning greeting", result.notes)
            assertEquals("claude-haiku-5-5", result.model)

            val recorded = server.takeRequest()
            assertEquals(secretKey, recorded.getHeader("x-api-key"))
            assertEquals("2023-06-01", recorded.getHeader("anthropic-version"))
            assertNull(recorded.getHeader("Authorization"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains(""""system":"""))
            assertTrue(body.contains("おはようございます。"))

            val authError = try {
                client.translate(
                    request = TranslationRequest(sentence = "テスト。"),
                    provider = LlmProvider.Anthropic,
                    endpointUrl = server.url("/v1/messages").toString(),
                    apiKey = secretKey,
                    model = "claude-haiku-5-5",
                    includeGrammarNotes = false,
                    includeSurroundingContext = false,
                    targetLanguageCode = "en",
                )
                null
            } catch (e: TranslationException) {
                e
            }
            assertEquals(TranslationFailure.Authentication, authError?.failure)
            assertFalse(authError?.message.orEmpty().contains(secretKey))
            assertTrue(authError?.message.orEmpty().contains("***"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parsesCodeFencedJsonAndFallsBackToPlainText() {
        val client = OpenAiCompatibleLlmTranslator(OkHttpClient())

        val fenced = client.parseStructuredTranslation(
            """
            ```json
            {"translation": "It started raining.", "notes": "• 降り出した = began to fall"}
            ```
            """.trimIndent(),
            includeGrammarNotes = true,
        )
        assertEquals("It started raining.", fenced.first)
        assertEquals("• 降り出した = began to fall", fenced.second)

        val withoutNotes = client.parseStructuredTranslation(
            """{"translation": "It started raining.", "notes": "ignored"}""",
            includeGrammarNotes = false,
        )
        assertEquals("It started raining.", withoutNotes.first)
        assertNull(withoutNotes.second)

        val plain = client.parseStructuredTranslation("It started raining.", includeGrammarNotes = true)
        assertEquals("It started raining.", plain.first)
        assertNull(plain.second)
    }

    @Test
    fun redactsApiKeyFromHttpErrorsAndMapsAuthFailure() = runTest {
        val server = MockWebServer()
        val secretKey = "sk-or-super-secret-value"
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"Invalid token $secretKey"}"""),
        )
        server.start()
        try {
            val client = OpenAiCompatibleLlmTranslator(OkHttpClient())
            val error = try {
                client.translate(
                    request = TranslationRequest(sentence = "テスト。"),
                    provider = LlmProvider.OpenRouter,
                    endpointUrl = server.url("/v1/chat/completions").toString(),
                    apiKey = secretKey,
                    model = "google/gemini-3.8-flash",
                    includeGrammarNotes = false,
                    includeSurroundingContext = false,
                    targetLanguageCode = "en",
                )
                null
            } catch (e: TranslationException) {
                e
            }
            assertEquals(TranslationFailure.Authentication, error?.failure)
            assertEquals(401, error?.statusCode)
            assertFalse(error?.message.orEmpty().contains(secretKey))
            assertTrue(error?.message.orEmpty().contains("***"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun validatesHttpsAndAllowsPrivateHttpOnly() {
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            validateTranslationEndpointUrl("  https://api.anthropic.com/v1/messages  "),
        )
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            validateTranslationEndpointUrl("http://127.0.0.1:11434/v1/chat/completions"),
        )
        val rejected = runCatching {
            validateTranslationEndpointUrl("http://example.com/v1/chat/completions")
        }.exceptionOrNull()
        assertTrue(rejected is TranslationException)
    }
}
