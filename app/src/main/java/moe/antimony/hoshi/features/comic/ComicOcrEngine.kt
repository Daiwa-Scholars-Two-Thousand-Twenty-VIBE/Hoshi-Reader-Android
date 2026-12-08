package moe.antimony.hoshi.features.comic

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.features.translation.LlmProvider
import moe.antimony.hoshi.features.translation.OpenAiCompatibleLlmTranslator
import moe.antimony.hoshi.features.translation.TranslationException
import moe.antimony.hoshi.features.translation.TranslationFailure
import moe.antimony.hoshi.features.translation.validateTranslationEndpointUrl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

interface ComicOfflineOcrEngine {
    suspend fun recognizeJapanese(bitmap: Bitmap): String
}

interface ComicVisionOcrEngine {
    suspend fun recognizeAndTranslate(
        jpegBytes: ByteArray,
        provider: LlmProvider,
        endpointUrl: String,
        apiKey: String,
        model: String,
        includeGrammarNotes: Boolean,
        targetLanguageCode: String,
    ): ComicOcrResult
}

@Singleton
class MlKitJapaneseOcrEngine @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ComicOfflineOcrEngine {
    private val recognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }

    override suspend fun recognizeJapanese(bitmap: Bitmap): String = withContext(io) {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(image).await()
        orderJapaneseTextBlocks(result)
    }

    companion object {
        /** Orders ML Kit text lines cleanly for vertical manga (RTL columns) or horizontal text. */
        internal fun orderJapaneseTextBlocks(result: Text): String {
            val lines = result.textBlocks.flatMap { it.lines }.filter { it.text.isNotBlank() }
            if (lines.isEmpty()) return result.text.trim()
            val verticalLines = lines.count { line ->
                val box = line.boundingBox ?: return@count false
                box.height() > box.width() * 1.25f
            }
            val isMostlyVertical = verticalLines * 2 >= lines.size
            val sorted = if (isMostlyVertical) {
                lines.sortedWith(
                    compareByDescending<Text.Line> { it.boundingBox?.centerX() ?: 0 }
                        .thenBy { it.boundingBox?.top ?: 0 },
                )
            } else {
                lines.sortedWith(
                    compareBy<Text.Line> { it.boundingBox?.top ?: 0 }
                        .thenBy { it.boundingBox?.left ?: 0 },
                )
            }
            return sorted.joinToString(if (isMostlyVertical) "" else "\n") { it.text.trim() }.trim()
        }
    }
}

@Singleton
class VisionLlmOcrClient internal constructor(
    private val client: OkHttpClient,
) : ComicVisionOcrEngine {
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
    }

    override suspend fun recognizeAndTranslate(
        jpegBytes: ByteArray,
        provider: LlmProvider,
        endpointUrl: String,
        apiKey: String,
        model: String,
        includeGrammarNotes: Boolean,
        targetLanguageCode: String,
    ): ComicOcrResult {
        val validatedUrl = validateTranslationEndpointUrl(endpointUrl)
        val trimmedKey = apiKey.trim()
        val trimmedModel = model.trim()
        if (trimmedKey.isBlank()) {
            throw TranslationException(TranslationFailure.Configuration, message = "API key is not configured.")
        }
        if (trimmedModel.isBlank()) {
            throw TranslationException(TranslationFailure.Configuration, message = "Model name is not configured.")
        }
        val base64 = Base64.getEncoder().encodeToString(jpegBytes)
        val prompt = buildVisionPrompt(includeGrammarNotes, targetLanguageCode)
        val request = when (provider) {
            LlmProvider.Anthropic -> buildAnthropicVisionRequest(validatedUrl, trimmedKey, trimmedModel, base64, prompt)
            LlmProvider.OpenRouter, LlmProvider.Custom -> buildOpenAiVisionRequest(validatedUrl, trimmedKey, trimmedModel, base64, prompt)
        }
        val rawBody = executeRequest(request)
        val assistantText = when (provider) {
            LlmProvider.Anthropic -> extractAnthropicText(rawBody)
            LlmProvider.OpenRouter, LlmProvider.Custom -> extractOpenAiText(rawBody)
        }
        return parseVisionOcrResponse(assistantText, trimmedModel, includeGrammarNotes)
    }

    private fun buildAnthropicVisionRequest(
        url: String,
        apiKey: String,
        model: String,
        base64Jpeg: String,
        prompt: String,
    ): Request {
        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", 700)
            put("temperature", 0.1)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "image")
                            put("source", buildJsonObject {
                                put("type", "base64")
                                put("media_type", "image/jpeg")
                                put("data", base64Jpeg)
                            })
                        })
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", prompt)
                        })
                    })
                })
            })
        }
        return Request.Builder()
            .url(url)
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_API_VERSION)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun buildOpenAiVisionRequest(
        url: String,
        apiKey: String,
        model: String,
        base64Jpeg: String,
        prompt: String,
    ): Request {
        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", 700)
            put("temperature", 0.1)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject {
                                put("url", "data:image/jpeg;base64,$base64Jpeg")
                            })
                        })
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", prompt)
                        })
                    })
                })
            })
        }
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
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
                val safeMessage = OpenAiCompatibleLlmTranslator.redactSecrets(e.message ?: failure.name, request)
                continuation.resumeWithException(TranslationException(failure, message = safeMessage))
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                try {
                    val bodyText = response.use { res ->
                        if (!res.isSuccessful) {
                            val snippet = runCatching { res.peekBody(2048).string().trim() }.getOrDefault("")
                            val detail = OpenAiCompatibleLlmTranslator.redactSecrets(
                                "HTTP ${res.code} ${res.message}" + if (snippet.isNotBlank()) ": ${snippet.take(300)}" else "",
                                request,
                            )
                            throw TranslationException(
                                failure = OpenAiCompatibleLlmTranslator.mapHttpFailure(res.code),
                                statusCode = res.code,
                                message = detail,
                            )
                        }
                        val body = res.body
                            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Empty response body.")
                        if (body.contentLength() > MAX_RESPONSE_BYTES) {
                            throw TranslationException(TranslationFailure.InvalidResponse, message = "Response exceeded size limit.")
                        }
                        body.byteStream().use { input ->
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
                    continuation.resume(bodyText)
                } catch (error: Exception) {
                    if (!continuation.isActive) return
                    val wrapped = if (error is TranslationException) {
                        error
                    } else {
                        val failure = if (error is InterruptedIOException) TranslationFailure.Timeout else TranslationFailure.Network
                        TranslationException(failure, message = OpenAiCompatibleLlmTranslator.redactSecrets(error.message ?: failure.name, request))
                    }
                    continuation.resumeWithException(wrapped)
                }
            }
        })
    }

    private fun extractAnthropicText(rawBody: String): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Invalid JSON response.")
        val content = root["content"] as? JsonArray
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Missing 'content' in response.")
        val text = content.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
            if (type == null || type == "text") (obj["text"] as? JsonPrimitive)?.contentOrNull else null
        }.joinToString("").trim()
        if (text.isBlank()) throw TranslationException(TranslationFailure.InvalidResponse, message = "Empty vision OCR response.")
        return text
    }

    private fun extractOpenAiText(rawBody: String): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Invalid JSON response.")
        val choices = root["choices"] as? JsonArray
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Missing 'choices' in response.")
        val message = (choices.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Missing 'message' in response.")
        val contentEl = message["content"]
            ?: throw TranslationException(TranslationFailure.InvalidResponse, message = "Missing message content.")
        val text = when (contentEl) {
            is JsonPrimitive -> contentEl.contentOrNull.orEmpty()
            is JsonArray -> contentEl.mapNotNull { part ->
                (part as? JsonObject)?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }.joinToString("")
            else -> ""
        }.trim()
        if (text.isBlank()) throw TranslationException(TranslationFailure.InvalidResponse, message = "Empty vision OCR response.")
        return text
    }

    internal fun parseVisionOcrResponse(
        rawAssistant: String,
        model: String,
        includeGrammarNotes: Boolean,
    ): ComicOcrResult {
        val cleaned = OpenAiCompatibleLlmTranslator.stripCodeFence(rawAssistant)
        val obj = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
            ?: OpenAiCompatibleLlmTranslator.extractFirstJsonObject(cleaned)?.let {
                runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull()
            }
        val hasTextField = obj?.containsKey("text") == true
        val text = (obj?.get("text") as? JsonPrimitive)?.contentOrNull?.trim()
        val translation = (obj?.get("translation") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val notes = if (includeGrammarNotes) {
            when (val notesEl = obj?.get("notes")) {
                is JsonPrimitive -> notesEl.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                is JsonArray -> notesEl.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                    .joinToString("\n")
                    .takeIf { it.isNotBlank() }
                else -> null
            }
        } else {
            null
        }
        return if (hasTextField) {
            ComicOcrResult(
                text = text.orEmpty(),
                source = ComicOcrSource.VisionLlm,
                visionTranslation = translation,
                visionNotes = notes,
                model = model,
            )
        } else {
            ComicOcrResult(
                text = cleaned,
                source = ComicOcrSource.VisionLlm,
                visionTranslation = translation,
                visionNotes = notes,
                model = model,
            )
        }
    }

    companion object {
        private const val ANTHROPIC_API_VERSION = "2023-06-01"
        private const val MAX_RESPONSE_BYTES = 1 * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun encodeBitmapForVision(bitmap: Bitmap, maxEdgePx: Int = 1024): ByteArray {
            val longest = maxOf(bitmap.width, bitmap.height)
            val scaled = if (longest > maxEdgePx) {
                val ratio = maxEdgePx.toFloat() / longest.toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }
            return try {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                out.toByteArray()
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        }

        internal fun buildVisionPrompt(includeGrammarNotes: Boolean, targetLanguageCode: String): String {
            val targetName = when (targetLanguageCode.lowercase(Locale.ROOT)) {
                "en" -> "English"
                "zh" -> "Chinese"
                "ko" -> "Korean"
                else -> targetLanguageCode
            }
            return if (includeGrammarNotes) {
                """
                Read the Japanese text in this cropped manga/book image.
                Rules:
                - Follow natural Japanese reading order (right-to-left columns if vertical).
                - STRIP all furigana (small ruby readings beside kanji) so only the main text remains.
                - Respond with a single JSON object and no extra prose:
                {"text": "<exact Japanese text without furigana>", "translation": "<natural $targetName translation>", "notes": "<1 to 3 brief bullet points on tricky grammar, slang, or idioms>"}
                """.trimIndent()
            } else {
                """
                Read the Japanese text in this cropped manga/book image.
                Rules:
                - Follow natural Japanese reading order (right-to-left columns if vertical).
                - STRIP all furigana (small ruby readings beside kanji) so only the main text remains.
                - Respond with a single JSON object and no extra prose:
                {"text": "<exact Japanese text without furigana>", "translation": "<natural $targetName translation>"}
                """.trimIndent()
            }
        }
    }
}
