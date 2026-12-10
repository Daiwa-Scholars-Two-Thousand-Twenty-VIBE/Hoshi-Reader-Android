package moe.antimony.hoshi.features.translation

import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationErrorsTest {
    @Test
    fun mapsHttpStatusCodesToFailures() {
        assertEquals(TranslationFailure.Authentication, OpenAiCompatibleLlmTranslator.mapHttpFailure(401))
        assertEquals(TranslationFailure.Authentication, OpenAiCompatibleLlmTranslator.mapHttpFailure(403))
        assertEquals(TranslationFailure.Billing, OpenAiCompatibleLlmTranslator.mapHttpFailure(402))
        assertEquals(TranslationFailure.ModelUnavailable, OpenAiCompatibleLlmTranslator.mapHttpFailure(404))
        assertEquals(TranslationFailure.RateLimited, OpenAiCompatibleLlmTranslator.mapHttpFailure(429))
        assertEquals(TranslationFailure.Overloaded, OpenAiCompatibleLlmTranslator.mapHttpFailure(529))
        assertEquals(TranslationFailure.Network, OpenAiCompatibleLlmTranslator.mapHttpFailure(500))
        assertEquals(TranslationFailure.InvalidResponse, OpenAiCompatibleLlmTranslator.mapHttpFailure(400))
        assertEquals(TranslationFailure.Billing, OpenAiCompatibleLlmTranslator.failureForErrorType("billing_error"))
        assertEquals(TranslationFailure.Overloaded, OpenAiCompatibleLlmTranslator.failureForErrorType("overloaded_error"))
    }

    @Test
    fun noDnsMeansOffline() = runTest {
        val client = OkHttpClient.Builder()
            .dns(
                object : Dns {
                    override fun lookup(hostname: String) = throw UnknownHostException("Unable to resolve host")
                },
            )
            .build()
        val error = try {
            OpenAiCompatibleLlmTranslator(client).translate(
                request = TranslationRequest(sentence = "テスト。"),
                provider = LlmProvider.Anthropic,
                endpointUrl = "https://api.anthropic.com/v1/messages",
                apiKey = "sk-test",
                model = "claude-haiku-5-5",
                includeGrammarNotes = false,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = {},
            )
            null
        } catch (e: TranslationException) {
            e
        }
        assertEquals(TranslationFailure.Offline, error?.failure)
    }

    @Test
    fun anthropicOverloadedStatusIsOverloaded() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(529)
                .setBody("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""),
        )
        server.start()
        try {
            val error = try {
                OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                    request = TranslationRequest(sentence = "テスト。"),
                    provider = LlmProvider.Anthropic,
                    endpointUrl = server.url("/v1/messages").toString(),
                    apiKey = "sk-test",
                    model = "claude-haiku-5-5",
                    includeGrammarNotes = false,
                    includeSurroundingContext = false,
                    targetLanguageCode = "en",
                    onPartial = {},
                )
                null
            } catch (e: TranslationException) {
                e
            }
            assertEquals(TranslationFailure.Overloaded, error?.failure)
            assertEquals(529, error?.statusCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun userFacingFailuresHaveAPlainExplanation() {
        listOf(
            TranslationFailure.Authentication,
            TranslationFailure.RateLimited,
            TranslationFailure.Billing,
            TranslationFailure.Overloaded,
            TranslationFailure.Offline,
            TranslationFailure.Timeout,
            TranslationFailure.ModelUnavailable,
            TranslationFailure.Refused,
        ).forEach { assertNotNull(it.name, it.friendlyMessageRes()) }
        assertNull(TranslationFailure.InvalidResponse.friendlyMessageRes())
    }
}
