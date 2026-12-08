package moe.antimony.hoshi.features.translation

import kotlinx.serialization.Serializable

internal const val DEFAULT_TRANSLATION_LLM_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
internal const val DEFAULT_TRANSLATION_LLM_MODEL = "google/gemini-2.5-flash"

internal val RECOMMENDED_LLM_MODELS: List<Pair<String, String>> = listOf(
    "google/gemini-2.5-flash" to "Gemini 2.5 Flash",
    "google/gemini-2.5-flash-lite" to "Gemini 2.5 Flash Lite",
    "anthropic/claude-haiku-4.5" to "Claude Haiku 4.5",
)

@Serializable
data class TranslationSettings(
    val enabled: Boolean = true,
    val offlineEnabled: Boolean = true,
    val llmEnabled: Boolean = false,
    val llmAutoRun: Boolean = true,
    val llmEndpointUrl: String = DEFAULT_TRANSLATION_LLM_ENDPOINT,
    val llmModel: String = DEFAULT_TRANSLATION_LLM_MODEL,
    val encryptedApiKey: String = "",
    val includeGrammarNotes: Boolean = true,
    val includeSurroundingContext: Boolean = true,
    val targetLanguageCode: String = "en",
) {
    val hasApiKey: Boolean get() = encryptedApiKey.isNotBlank()
}

data class TranslationRequest(
    val sentence: String,
    val selectedWord: String = "",
    val precedingContext: List<String> = emptyList(),
    val followingContext: List<String> = emptyList(),
    val sourceLanguageId: String = "ja",
)

data class LlmTranslationResult(
    val translation: String,
    val notes: String? = null,
    val model: String,
    val fromCache: Boolean = false,
)

sealed interface TranslationSectionState<out T> {
    data object Idle : TranslationSectionState<Nothing>
    data object Loading : TranslationSectionState<Nothing>
    data class Success<T>(val value: T) : TranslationSectionState<T>
    data object NeedsModelDownload : TranslationSectionState<Nothing>
    data object NotConfigured : TranslationSectionState<Nothing>
    data class Error(val message: String) : TranslationSectionState<Nothing>
}

enum class OfflineModelStatus {
    Unknown,
    NotDownloaded,
    Downloading,
    Downloaded,
    Error,
}

data class SentenceTranslationUiState(
    val request: TranslationRequest? = null,
    val offlineState: TranslationSectionState<String> = TranslationSectionState.Idle,
    val llmState: TranslationSectionState<LlmTranslationResult> = TranslationSectionState.Idle,
    val offlineModelDownloading: Boolean = false,
    val showContext: Boolean = false,
)

enum class TranslationFailure {
    Configuration,
    Authentication,
    RateLimited,
    Timeout,
    Network,
    InvalidResponse,
    ModelUnavailable,
}

class TranslationException(
    val failure: TranslationFailure,
    val statusCode: Int? = null,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: cause?.message ?: failure.name, cause)
