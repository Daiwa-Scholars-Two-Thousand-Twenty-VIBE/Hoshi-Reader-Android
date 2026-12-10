package moe.antimony.hoshi.features.translation

import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationStreamingTest {
    // region SSE parser

    @Test
    fun sseParserHandlesChunksSplitAnywhereIncludingCrlf() {
        val stream = "event: message_start\r\ndata: {\"a\":1}\r\n\r\n" +
            ": keep-alive comment\r\n\r\n" +
            "event: content_block_delta\r\ndata: {\"b\":2}\r\n\r\n"
        // Every possible split point must give the same events.
        for (split in 0..stream.length) {
            val parser = SseEventParser()
            val events = parser.feed(stream.substring(0, split)) + parser.feed(stream.substring(split)) + parser.finish()
            assertEquals("split at $split", 2, events.size)
            assertEquals(SseEvent("message_start", "{\"a\":1}"), events[0])
            assertEquals(SseEvent("content_block_delta", "{\"b\":2}"), events[1])
        }
    }

    @Test
    fun sseParserFeedsOneCharacterAtATime() {
        val stream = "data: first\n\ndata: second\n\n"
        val parser = SseEventParser()
        val events = stream.flatMap { parser.feed(it.toString()) } + parser.finish()
        assertEquals(listOf(SseEvent(null, "first"), SseEvent(null, "second")), events)
    }

    @Test
    fun sseParserSkipsCommentsAndJoinsMultiLineData() {
        val parser = SseEventParser()
        val events = parser.feed(
            ": OPENROUTER PROCESSING\n\n" +
                "event: ping\ndata: {\"type\":\"ping\"}\n\n" +
                "data: line one\ndata:line two\nid: 7\nretry: 100\n\n",
        )
        assertEquals(
            listOf(
                SseEvent("ping", "{\"type\":\"ping\"}"),
                SseEvent(null, "line one\nline two"),
            ),
            events,
        )
    }

    @Test
    fun sseParserFlushesFinalEventWithoutTrailingBlankLine() {
        val parser = SseEventParser()
        assertTrue(parser.feed("data: [DONE]").isEmpty())
        assertEquals(listOf(SseEvent(null, "[DONE]")), parser.finish())
    }

    @Test
    fun sseParserResetsEventNameBetweenEvents() {
        val parser = SseEventParser()
        val events = parser.feed("event: error\ndata: x\n\ndata: y\n\n")
        assertEquals(listOf(SseEvent("error", "x"), SseEvent(null, "y")), events)
    }

    // endregion

    // region Output parser

    @Test
    fun outputParserShowsTranslationWhileStreamingAndNotesAfter() {
        val full = "<translation>\nShe quietly closed the door.\n</translation>\n<notes>\n• そっと = gently\n</notes>"
        val partials = (1..full.length).map { end ->
            TranslationOutputParser.parse(full.substring(0, end), complete = false, includeNotes = true)
        }
        // No partial ever shows a fragment of a tag.
        partials.forEach { partial ->
            assertFalse(partial.translation, partial.translation.contains('<'))
            assertFalse(partial.notes.orEmpty(), partial.notes.orEmpty().contains('<'))
        }
        // Translation grows monotonically, notes only appear once the translation is closed.
        val withText = partials.filter { it.translation.isNotEmpty() }
        assertTrue(withText.first().translation.length < "She quietly closed the door.".length)
        withText.zipWithNext().forEach { (a, b) -> assertTrue(b.translation.startsWith(a.translation)) }
        val firstNotes = partials.indexOfFirst { it.notes != null }
        val closeIndex = full.indexOf("</translation>")
        assertTrue(firstNotes > closeIndex)

        val complete = TranslationOutputParser.parse(full, complete = true, includeNotes = true)
        assertEquals("She quietly closed the door.", complete.translation)
        assertEquals("• そっと = gently", complete.notes)
    }

    @Test
    fun outputParserDropsNotesWhenNotRequestedAndAcceptsLegacyFormats() {
        val tagged = "<translation>It rained.</translation><notes>• x</notes>"
        assertNull(TranslationOutputParser.parse(tagged, complete = true, includeNotes = false).notes)

        val legacy = TranslationOutputParser.parse(
            """{"translation": "It rained.", "notes": "• 降る = to fall"}""",
            complete = true,
            includeNotes = true,
        )
        assertEquals("It rained.", legacy.translation)
        assertEquals("• 降る = to fall", legacy.notes)

        // Untagged plain text: shown while streaming, kept when complete.
        assertEquals("It rai", TranslationOutputParser.parse("It rai", complete = false, includeNotes = true).translation)
        assertEquals("It rained.", TranslationOutputParser.parse("It rained.", complete = true, includeNotes = true).translation)
        // A leading '{' or '<' waits for more text instead of flashing raw JSON or a half tag.
        assertEquals("", TranslationOutputParser.parse("{\"transla", complete = false, includeNotes = true).translation)
        assertEquals("", TranslationOutputParser.parse("<transl", complete = false, includeNotes = true).translation)
    }

    // endregion

    // region Streaming client

    private fun sse(vararg events: Pair<String?, String>): String = events.joinToString("") { (name, data) ->
        (if (name != null) "event: $name\n" else "") + "data: $data\n\n"
    }

    private fun anthropicTextDelta(text: String): Pair<String, String> {
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        return "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"$escaped"}}"""
    }

    private fun openAiDelta(text: String, finish: String? = null): Pair<String?, String> {
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val finishJson = if (finish != null) "\"$finish\"" else "null"
        return null to """{"choices":[{"index":0,"delta":{"content":"$escaped"},"finish_reason":$finishJson}]}"""
    }

    @Test
    fun streamsAnthropicAnswerProgressivelyFromSplitChunks() = runTest {
        val body = sse(
            "message_start" to """{"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":10}}}""",
            "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hmm"}}""",
            "ping" to """{"type":"ping"}""",
            "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"abc"}}""",
            "content_block_start" to """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            anthropicTextDelta("<translation>\nShe quietly "),
            anthropicTextDelta("closed the door.\n</transl"),
            anthropicTextDelta("ation>\n<notes>\n• そっと = "),
            anthropicTextDelta("gently\n</notes>"),
            "content_block_stop" to """{"type":"content_block_stop","index":1}""",
            "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":20}}""",
            "message_stop" to """{"type":"message_stop"}""",
        )
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                // 5-byte chunks split UTF-8 characters and SSE lines mid-way.
                .setChunkedBody(body, 5),
        )
        server.start()
        try {
            val partials = Collections.synchronizedList(mutableListOf<LlmTranslationResult>())
            val result = OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "そっとドアを閉めた。", selectedWord = "そっと"),
                provider = LlmProvider.Anthropic,
                endpointUrl = server.url("/v1/messages").toString(),
                apiKey = "sk-ant-test",
                model = "claude-haiku-5-5",
                includeGrammarNotes = true,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = { partials += it },
            )
            assertEquals("She quietly closed the door.", result.translation)
            assertEquals("• そっと = gently", result.notes)
            assertFalse(result.streaming)

            assertTrue(partials.isNotEmpty())
            assertTrue(partials.all { it.streaming })
            assertEquals("She quietly", partials.first().translation)
            assertTrue(partials.none { it.translation.contains('<') || it.notes.orEmpty().contains('<') })

            val recorded = server.takeRequest()
            val sent = recorded.body.readUtf8()
            assertTrue(sent.contains("\"stream\":true"))
            assertFalse(sent.contains("temperature"))
            assertTrue(sent.contains("\"output_config\":{\"effort\":\"low\"}"))
            assertEquals("text/event-stream", recorded.getHeader("Accept"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun streamsOpenRouterAnswerAndIgnoresKeepAliveComments() = runTest {
        val body = ": OPENROUTER PROCESSING\n\n" +
            sse(
                openAiDelta("<translation>It started "),
                openAiDelta("raining.</translation>"),
                openAiDelta("", finish = "stop"),
            ) +
            ": OPENROUTER PROCESSING\n\n" +
            "data: [DONE]\n\n"
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setChunkedBody(body, 7))
        server.start()
        try {
            val partials = Collections.synchronizedList(mutableListOf<String>())
            val result = OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "雨が降ってきた。"),
                provider = LlmProvider.OpenRouter,
                endpointUrl = server.url("/api/v1/chat/completions").toString(),
                apiKey = "sk-or-test",
                model = "google/gemini-3.8-flash",
                includeGrammarNotes = false,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = { partials += it.translation },
            )
            assertEquals("It started raining.", result.translation)
            assertNull(result.notes)
            assertEquals(listOf("It started", "It started raining."), partials)
            val sent = server.takeRequest().body.readUtf8()
            assertTrue(sent.contains("\"stream\":true"))
            assertTrue(sent.contains("\"temperature\":0.2"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun mapsAnthropicStreamErrorEvent() = runTest {
        val body = sse(
            anthropicTextDelta("<translation>Half"),
            "error" to """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
        )
        val error = streamFailure(LlmProvider.Anthropic, MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        assertEquals(TranslationFailure.Overloaded, error?.failure)
        assertTrue(error?.message.orEmpty().contains("overloaded_error"))
    }

    @Test
    fun mapsOpenRouterMidStreamErrorChunk() = runTest {
        val body = sse(
            openAiDelta("<translation>Half"),
            null to """{"error":{"code":429,"message":"Rate limit exceeded"},"choices":[{"delta":{"content":""},"finish_reason":"error"}]}""",
        )
        val error = streamFailure(LlmProvider.OpenRouter, MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        assertEquals(TranslationFailure.RateLimited, error?.failure)
        assertEquals(429, error?.statusCode)
    }

    @Test
    fun streamThatEndsEarlyIsAnErrorNotACachedHalfAnswer() = runTest {
        val body = sse(anthropicTextDelta("<translation>Only half of the"))
        val error = streamFailure(LlmProvider.Anthropic, MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        assertEquals(TranslationFailure.Network, error?.failure)
    }

    @Test
    fun refusalStopReasonBecomesRefusedFailure() = runTest {
        val body = sse(
            "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"refusal"}}""",
            "message_stop" to """{"type":"message_stop"}""",
        )
        val error = streamFailure(LlmProvider.Anthropic, MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        assertEquals(TranslationFailure.Refused, error?.failure)
    }

    private suspend fun streamFailure(provider: LlmProvider, response: MockResponse): TranslationException? {
        val server = MockWebServer()
        server.enqueue(response)
        server.start()
        return try {
            OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "テスト。"),
                provider = provider,
                endpointUrl = server.url("/v1/x").toString(),
                apiKey = "sk-test",
                model = if (provider == LlmProvider.Anthropic) "claude-haiku-5-5" else "google/gemini-3.8-flash",
                includeGrammarNotes = false,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = {},
            )
            null
        } catch (e: TranslationException) {
            e
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun customEndpointThatIgnoresStreamFlagFallsBackToJson() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"<translation>Hello.</translation>"}}]}"""),
        )
        server.start()
        try {
            val partials = mutableListOf<LlmTranslationResult>()
            val result = OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "こんにちは。"),
                provider = LlmProvider.Custom,
                endpointUrl = server.url("/v1/chat/completions").toString(),
                apiKey = "local",
                model = "local-model",
                includeGrammarNotes = false,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = { partials += it },
            )
            assertEquals("Hello.", result.translation)
            assertTrue(partials.isEmpty())
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun customEndpointThatRejectsStreamingIsRetriedWithoutIt() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"stream not supported"}"""))
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"<translation>Hello.</translation>"}}]}"""),
        )
        server.start()
        try {
            val result = OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                request = TranslationRequest(sentence = "こんにちは。"),
                provider = LlmProvider.Custom,
                endpointUrl = server.url("/v1/chat/completions").toString(),
                apiKey = "local",
                model = "local-model",
                includeGrammarNotes = false,
                includeSurroundingContext = false,
                targetLanguageCode = "en",
                onPartial = {},
            )
            assertEquals("Hello.", result.translation)
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains("\"stream\":true"))
            assertFalse(server.takeRequest().body.readUtf8().contains("\"stream\""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellingTheCallerStopsAStreamingRead() = runBlocking {
        val server = MockWebServer()
        // About 15 seconds of keep-alives after the first words. (MockWebServer also throttles reading the
        // request, so the chunk must be large enough to take the request body in one go.)
        val body = sse(anthropicTextDelta("<translation>Slow")) + ": keep-alive\n\n".repeat(20_000)
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(body)
                .throttleBody(4096, 200, TimeUnit.MILLISECONDS),
        )
        server.start()
        try {
            var finishedNormally = false
            val partials = Collections.synchronizedList(mutableListOf<String>())
            val job = launch(Dispatchers.Default) {
                OpenAiCompatibleLlmTranslator(OkHttpClient()).translate(
                    request = TranslationRequest(sentence = "テスト。"),
                    provider = LlmProvider.Anthropic,
                    endpointUrl = server.url("/v1/messages").toString(),
                    apiKey = "sk-test",
                    model = "claude-haiku-5-5",
                    includeGrammarNotes = false,
                    includeSurroundingContext = false,
                    targetLanguageCode = "en",
                    onPartial = { partials += it.translation },
                )
                finishedNormally = true
            }
            withTimeout(10_000) {
                while (partials.isEmpty()) delay(20)
            }
            withTimeout(3_000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertFalse(finishedNormally)
        } finally {
            server.shutdown()
        }
    }

    // endregion

    @Test
    fun effortIsOnlySentToModelsThatSupportIt() {
        assertTrue(OpenAiCompatibleLlmTranslator.supportsEffort("claude-haiku-5-5"))
        assertTrue(OpenAiCompatibleLlmTranslator.supportsEffort("claude-sonnet-5-5"))
        assertTrue(OpenAiCompatibleLlmTranslator.supportsEffort("claude-opus-4-8"))
        assertTrue(OpenAiCompatibleLlmTranslator.supportsEffort("claude-sonnet-4-6"))
        assertFalse(OpenAiCompatibleLlmTranslator.supportsEffort("claude-haiku-4-5"))
        assertFalse(OpenAiCompatibleLlmTranslator.supportsEffort("claude-sonnet-4-5"))
        assertFalse(OpenAiCompatibleLlmTranslator.supportsEffort("google/gemini-3.8-flash"))
        assertTrue(OpenAiCompatibleLlmTranslator.isClaudeModel("anthropic/claude-haiku-5.5"))
        assertFalse(OpenAiCompatibleLlmTranslator.isClaudeModel("google/gemini-3.8-flash"))
    }
}
