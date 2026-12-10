package moe.antimony.hoshi.features.translation

import kotlinx.serialization.Serializable

internal const val DEFAULT_OPENROUTER_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
internal const val DEFAULT_ANTHROPIC_ENDPOINT = "https://api.anthropic.com/v1/messages"

internal const val DEFAULT_OPENROUTER_MODEL = "google/gemini-3.8-flash"
internal const val DEFAULT_ANTHROPIC_MODEL = "claude-haiku-5-5"

internal val OPENROUTER_RECOMMENDED_MODELS: List<Pair<String, String>> = listOf(
    "google/gemini-3.8-flash" to "Gemini 3.8 Flash",
    "google/gemini-4-hydrogen" to "Gemini 4 Hydrogen",
    "anthropic/claude-haiku-5.5" to "Claude Haiku 5.5",
    "anthropic/claude-sonnet-5.5" to "Claude Sonnet 5.5",
)

internal val ANTHROPIC_RECOMMENDED_MODELS: List<Pair<String, String>> = listOf(
    "claude-haiku-5-5" to "Claude Haiku 5.5",
    "claude-sonnet-5-5" to "Claude Sonnet 5.5",
    "claude-opus-5-5" to "Claude Opus 5.5",
)

@Serializable
enum class LlmProvider {
    OpenRouter,
    Anthropic,
    Custom,
}

@Serializable
data class TranslationSettings(
    val enabled: Boolean = true,
    val offlineEnabled: Boolean = true,
    val llmEnabled: Boolean = false,
    val llmAutoRun: Boolean = true,
    val llmProvider: LlmProvider = LlmProvider.Anthropic,
    val llmEndpointUrl: String = DEFAULT_OPENROUTER_ENDPOINT,
    val llmModel: String = DEFAULT_ANTHROPIC_MODEL,
    val encryptedApiKey: String = "",
    val encryptedAnthropicApiKey: String = "",
    val encryptedCustomApiKey: String = "",
    val includeGrammarNotes: Boolean = true,
    val includeSurroundingContext: Boolean = true,
    val targetLanguageCode: String = "en",
    /** Hide translations behind a "Show translation" tap so the reader tries the Japanese first. */
    val tryFirst: Boolean = false,
    /** Write the AI's grammar notes in やさしい日本語 instead of English. The translation is unchanged. */
    val explainInSimpleJapanese: Boolean = false,
) {
    val activeEncryptedApiKey: String
        get() = when (llmProvider) {
            LlmProvider.Anthropic -> encryptedAnthropicApiKey
            LlmProvider.OpenRouter -> encryptedApiKey
            LlmProvider.Custom -> encryptedCustomApiKey
        }

    val hasApiKey: Boolean
        get() = activeEncryptedApiKey.isNotBlank()

    val effectiveEndpointUrl: String
        get() = when (llmProvider) {
            LlmProvider.Anthropic -> DEFAULT_ANTHROPIC_ENDPOINT
            LlmProvider.OpenRouter -> DEFAULT_OPENROUTER_ENDPOINT
            LlmProvider.Custom -> llmEndpointUrl.trim().ifBlank { DEFAULT_OPENROUTER_ENDPOINT }
        }

    companion object {
        fun defaultModelFor(provider: LlmProvider): String = when (provider) {
            LlmProvider.Anthropic -> DEFAULT_ANTHROPIC_MODEL
            LlmProvider.OpenRouter, LlmProvider.Custom -> DEFAULT_OPENROUTER_MODEL
        }

        fun recommendedModelsFor(provider: LlmProvider): List<Pair<String, String>> = when (provider) {
            LlmProvider.Anthropic -> ANTHROPIC_RECOMMENDED_MODELS
            LlmProvider.OpenRouter, LlmProvider.Custom -> OPENROUTER_RECOMMENDED_MODELS
        }
    }
}

data class TranslationRequest(
    val sentence: String,
    val selectedWord: String = "",
    val precedingContext: List<String> = emptyList(),
    val followingContext: List<String> = emptyList(),
    val sourceLanguageId: String = "ja",
    /** A wider, stable slice of the chapter for the AI (prompt-cache friendly). Empty when not available. */
    val chapterPassage: String = "",
)

data class LlmTranslationResult(
    val translation: String,
    val notes: String? = null,
    val model: String,
    val fromCache: Boolean = false,
    /** True while the answer is still streaming in; such results are never cached. */
    val streaming: Boolean = false,
)

sealed interface TranslationSectionState<out T> {
    data object Idle : TranslationSectionState<Nothing>
    data object Loading : TranslationSectionState<Nothing>
    data class Success<T>(val value: T) : TranslationSectionState<T>
    data object NeedsModelDownload : TranslationSectionState<Nothing>
    data object NotConfigured : TranslationSectionState<Nothing>
    /** [failure] picks a plain-language explanation in the UI; [message] keeps the technical detail. */
    data class Error(val message: String, val failure: TranslationFailure? = null) : TranslationSectionState<Nothing>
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
    /** "Try first" mode was on when this sentence opened. */
    val tryFirst: Boolean = false,
    /** The reader tapped "Show translation" for this sentence. */
    val revealed: Boolean = false,
) {
    /** True while translations stay hidden; they still load in the background so the tap is instant. */
    val translationHidden: Boolean
        get() = tryFirst && !revealed

    fun reveal(): SentenceTranslationUiState = copy(revealed = true)

    /** Applies the loaded "Try first" setting without hiding a translation the reader already revealed. */
    fun withTryFirst(enabled: Boolean): SentenceTranslationUiState = copy(tryFirst = enabled)

    companion object {
        fun opened(
            request: TranslationRequest,
            tryFirst: Boolean,
            offlineModelDownloading: Boolean,
        ): SentenceTranslationUiState = SentenceTranslationUiState(
            request = request,
            offlineState = TranslationSectionState.Loading,
            llmState = TranslationSectionState.Idle,
            offlineModelDownloading = offlineModelDownloading,
            showContext = false,
            tryFirst = tryFirst,
            revealed = false,
        )
    }
}

enum class TranslationFailure {
    Configuration,
    Authentication,
    RateLimited,
    Timeout,
    Network,
    InvalidResponse,
    ModelUnavailable,
    Refused,
    Offline,
    Billing,
    Overloaded,
}

class TranslationException(
    val failure: TranslationFailure,
    val statusCode: Int? = null,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: cause?.message ?: failure.name, cause)
