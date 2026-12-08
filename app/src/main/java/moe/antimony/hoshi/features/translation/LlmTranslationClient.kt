package moe.antimony.hoshi.features.translation

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

interface LlmSentenceTranslator {
    suspend fun translate(
        request: TranslationRequest,
        provider: LlmProvider,
        endpointUrl: String,
        apiKey: String,
        model: String,
        includeGrammarNotes: Boolean,
        includeSurroundingContext: Boolean,
        targetLanguageCode: String,
    ): LlmTranslationResult
}

@Serializable
private data class ChatCompletionMessage(
    val role: String,
    val content: String,
)

@Serializable
private data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatCompletionMessage>,
    val temperature: Double = 0.2,
    @SerialName("max_tokens")
    val maxTokens: Int = 512,
)

@Serializable
private data class AnthropicMessagesRequest(
    val model: String,
    @SerialName("max_tokens")
    val maxTokens: Int = 512,
    val temperature: Double = 0.2,
    val system: String,
    val messages: List<ChatCompletionMessage>,
)

@Singleton
class OpenAiCompatibleLlmTranslator internal constructor(
    private val client: OkHttpClient,
) : LlmSentenceTranslator {
    @Inject
    constructor() : this(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build(),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun translate(
        request: TranslationRequest,
        provider: LlmProvider,
        endpointUrl: String,
        apiKey: String,
        model: String,
        includeGrammarNotes: Boolean,
        includeSurroundingContext: Boolean,
        targetLanguageCode: String,
    ): LlmTranslationResult {
        val validatedUrl = validateTranslationEndpointUrl(endpointUrl)
        val trimmedKey = apiKey.trim()
        val trimmedModel = model.trim()
        if (trimmedKey.isBlank()) {
            throw TranslationException(TranslationFailure.Configuration, message = "API key is not configured.")
        }
        if (trimmedModel.isBlank()) {
            throw TranslationException(TranslationFailure.Configuration, message = "Model name is not configured.")
        }
        val systemPrompt = buildSystemPrompt(includeGrammarNotes, targetLanguageCode)
        val userPrompt = buildUserPrompt(request, includeSurroundingContext, includeGrammarNotes)

        val httpRequest = when (provider) {
            LlmProvider.Anthropic -> buildAnthropicRequest(validatedUrl, trimmedKey, trimmedModel, systemPrompt, userPrompt)
            LlmProvider.OpenRouter, LlmProvider.Custom -> buildOpenAiCompatibleRequest(
                validatedUrl,
                trimmedKey,
                trimmedModel,
                systemPrompt,
                userPrompt,
            )
        }
        val responseBody = executeRequest(httpRequest)
        val content = when (provider) {
            LlmProvider.Anthropic -> extractAnthropicContent(responseBody)
            LlmProvider.OpenRouter, LlmProvider.Custom -> extractOpenAiContent(responseBody)
        }
        val parsed = parseStructuredTranslation(content, includeGrammarNotes)
        return LlmTranslationResult(
            translation = parsed.first,
            notes = parsed.second,
            model = trimmedModel,
            fromCache = false,
        )
    }

    private fun buildAnthropicRequest(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): Request {
        val payload = AnthropicMessagesRequest(
            model = model,
            system = systemPrompt,
            messages = listOf(ChatCompletionMessage("user", userPrompt)),
        )
        val body = json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)
        return Request.Builder()
            .url(url)
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_API_VERSION)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(body)
            .build()
    }

    private fun buildOpenAiCompatibleRequest(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): Request {
        val payload = ChatCompletionRequest(
            model = model,
            messages = listOf(
                ChatCompletionMessage("system", systemPrompt),
                ChatCompletionMessage("user", userPrompt),
            ),
        )
        val body = json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(body)
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull()
        if (host == "openrouter.ai" || host?.endsWith(".openrouter.ai") == true) {
            builder.header("HTTP-Referer", "https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android")
            builder.header("X-Title", "Shiori")
        }
        return builder.build()
    }

    private suspend fun executeRequest(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isActive) return
                val failure = if (e is InterruptedIOException) TranslationFailure.Timeout else TranslationFailure.Network
                val safeMessage = redactSecrets(e.message ?: failure.name, request)
                continuation.resumeWithException(TranslationException(failure, message = safeMessage))
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                try {
                    val text = response.use { res ->
                        if (!res.isSuccessful) {
                            val snippet = runCatching { res.peekBody(2048).string().trim() }.getOrDefault("")
                            val detail = redactSecrets(
                                buildString {
                                    append("HTTP ")
                                    append(res.code)
                                    if (res.message.isNotBlank()) {
                                        append(' ')
                                        append(res.message)
                                    }
                                    if (snippet.isNotBlank()) {
                                        append(": ")
                                        append(snippet.take(300))
                                    }
                                },
                                request,
                            )
                            throw TranslationException(
                                failure = mapHttpFailure(res.code),
                                statusCode = res.code,
                                message = detail,
                            )
                        }
                        val responseBody = res.body
                            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Empty response body.")
                        if (responseBody.contentLength() > MAX_RESPONSE_BYTES) {
                            throw TranslationException(TranslationFailure.InvalidResponse, message = "Response exceeded size limit.")
                        }
                        responseBody.byteStream().use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (output.size() + read > MAX_RESPONSE_BYTES) {
                                    throw TranslationException(TranslationFailure.InvalidResponse, message = "Response exceeded size limit.")
                                }
                                output.write(buffer, 0, read)
                            }
                            output.toString(Charsets.UTF_8.name())
                        }
                    }
                    continuation.resume(text)
                } catch (error: Exception) {
                    if (!continuation.isActive) return
                    val wrapped = if (error is TranslationException) {
                        error
                    } else {
                        val failure = if (error is InterruptedIOException) TranslationFailure.Timeout else TranslationFailure.Network
                        TranslationException(failure, message = redactSecrets(error.message ?: failure.name, request))
                    }
                    continuation.resumeWithException(wrapped)
                }
            }
        })
    }

    internal fun extractAnthropicContent(responseBody: String): String {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response was not valid JSON.")
        val contentBlocks = root["content"] as? JsonArray
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response missing 'content'.")
        val raw = contentBlocks.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
            if (type == null || type == "text") {
                (obj["text"] as? JsonPrimitive)?.contentOrNull
            } else {
                null
            }
        }.joinToString("").trim()
        if (raw.isBlank()) {
            throw TranslationException(TranslationFailure.InvalidResponse, message = "Model returned an empty translation.")
        }
        return raw
    }

    internal fun extractOpenAiContent(responseBody: String): String {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response was not valid JSON.")
        val choices = root["choices"] as? JsonArray
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response missing 'choices'.")
        val first = choices.firstOrNull() as? JsonObject
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response returned no choices.")
        val message = first["message"] as? JsonObject
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response missing 'message'.")
        val contentElement = message["content"]
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Response missing message content.")
        val raw = when (contentElement) {
            is JsonPrimitive -> contentElement.contentOrNull.orEmpty()
            is JsonArray -> contentElement.mapNotNull { part ->
                (part as? JsonObject)?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }.joinToString("")
            else -> ""
        }.trim()
        if (raw.isBlank()) {
            throw TranslationException(TranslationFailure.InvalidResponse, message = "Model returned an empty translation.")
        }
        return raw
    }

    internal fun parseStructuredTranslation(rawContent: String, includeGrammarNotes: Boolean): Pair<String, String?> {
        val cleaned = stripCodeFence(rawContent)
        val parsedObj = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
            ?: extractFirstJsonObject(cleaned)?.let { candidate ->
                runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            }
        val translation = (parsedObj?.get("translation") as? JsonPrimitive)?.contentOrNull?.trim()
        if (!translation.isNullOrBlank()) {
            val notes = if (includeGrammarNotes) {
                when (val notesEl = parsedObj["notes"]) {
                    is JsonPrimitive -> notesEl.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    is JsonArray -> notesEl.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                        .joinToString("\n")
                        .takeIf { it.isNotBlank() }
                    else -> null
                }
            } else {
                null
            }
            return translation to notes
        }
        return cleaned.trim() to null
    }

    companion object {
        private const val ANTHROPIC_API_VERSION = "2023-06-01"
        private const val MAX_RESPONSE_BYTES = 1 * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun mapHttpFailure(code: Int): TranslationFailure = when (code) {
            401, 403 -> TranslationFailure.Authentication
            429 -> TranslationFailure.RateLimited
            in 500..599 -> TranslationFailure.Network
            else -> TranslationFailure.InvalidResponse
        }

        internal fun buildSystemPrompt(includeGrammarNotes: Boolean, targetLanguageCode: String): String {
            val targetName = when (targetLanguageCode.lowercase(Locale.ROOT)) {
                "en" -> "English"
                "zh" -> "Chinese"
                "ko" -> "Korean"
                "ja" -> "Japanese"
                else -> targetLanguageCode
            }
            return if (includeGrammarNotes) {
                """
                You are a concise fiction and light-novel translator assisting a language learner.
                Translate ONLY the <target> sentence into natural, faithful $targetName.
                Use <before> and <after> strictly to infer omitted subjects, pronouns, speaker tone, and nuance; never translate the context itself.
                Respond with a single JSON object and no extra prose:
                {"translation": "<natural translation of target sentence only>", "notes": "<1 to 3 brief bullet points explaining tricky grammar, idioms, or implied context; omit obvious words>"}
                """.trimIndent()
            } else {
                """
                You are a concise fiction and light-novel translator assisting a language learner.
                Translate ONLY the <target> sentence into natural, faithful $targetName.
                Use <before> and <after> strictly to infer omitted subjects, pronouns, speaker tone, and nuance; never translate the context itself.
                Respond with a single JSON object and no extra prose:
                {"translation": "<natural translation of target sentence only>"}
                """.trimIndent()
            }
        }

        internal fun buildUserPrompt(
            request: TranslationRequest,
            includeSurroundingContext: Boolean,
            includeGrammarNotes: Boolean,
        ): String = buildString {
            if (includeSurroundingContext && request.precedingContext.isNotEmpty()) {
                append("<before>\n")
                append(request.precedingContext.joinToString("\n"))
                append("\n</before>\n")
            }
            append("<target>\n")
            append(request.sentence.trim())
            append("\n</target>")
            if (includeSurroundingContext && request.followingContext.isNotEmpty()) {
                append("\n<after>\n")
                append(request.followingContext.joinToString("\n"))
                append("\n</after>")
            }
            if (includeGrammarNotes && request.selectedWord.isNotBlank()) {
                append("\n<focus_word>")
                append(request.selectedWord.trim())
                append("</focus_word>")
            }
        }

        internal fun stripCodeFence(text: String): String {
            val trimmed = text.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val withoutOpen = trimmed.removePrefix("```").substringAfter('\n', missingDelimiterValue = "")
            val closing = withoutOpen.lastIndexOf("```")
            return (if (closing >= 0) withoutOpen.substring(0, closing) else withoutOpen).trim()
        }

        internal fun extractFirstJsonObject(text: String): String? {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            return text.substring(start, end + 1)
        }

        internal fun redactSecrets(text: String, request: Request): String {
            val secrets = request.headers.names()
                .filter { it.lowercase(Locale.ROOT) in setOf("authorization", "proxy-authorization", "x-api-key") }
                .flatMap { name ->
                    request.headers.values(name).flatMap { value ->
                        if (name.equals("Authorization", ignoreCase = true) || name.equals("Proxy-Authorization", ignoreCase = true)) {
                            listOf(value, value.substringAfter(' ', value))
                        } else {
                            listOf(value)
                        }
                    }
                }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedByDescending { it.length }
            return secrets.fold(text) { acc, secret -> acc.replace(secret, "***") }
        }
    }
}
