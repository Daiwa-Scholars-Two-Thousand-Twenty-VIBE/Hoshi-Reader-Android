package moe.antimony.hoshi.features.translation

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.network.isPrivateHttpHost

private val Context.translationStore by preferencesDataStore("sentence_translation")

@Singleton
class TranslationSettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: TranslationCredentialCipher?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cipher: TranslationCredentialCipher,
    ) : this(context.translationStore, cipher)

    private val settingsKey = stringPreferencesKey("settings")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val reloadRequests = MutableStateFlow(0)
    internal val settingsReloads = reloadRequests.asStateFlow()

    val settings: Flow<TranslationSettings> = store.data
        .map { data -> decode(data[settingsKey]) }
        .distinctUntilChanged()

    fun retryLoad() {
        reloadRequests.update { it + 1 }
    }

    suspend fun current(): TranslationSettings = settings.first()

    suspend fun update(transform: (TranslationSettings) -> TranslationSettings): TranslationSettings {
        var updated = TranslationSettings()
        store.edit { prefs ->
            val current = decode(prefs[settingsKey])
            val next = normalize(transform(current))
            prefs[settingsKey] = json.encodeToString(next)
            updated = next
        }
        return updated
    }

    suspend fun updateApiKey(
        draft: String,
        remove: Boolean = false,
        provider: LlmProvider? = null,
    ): TranslationSettings {
        val current = current()
        val targetProvider = provider ?: current.llmProvider
        val credentialCipher = cipher
            ?: throw TranslationException(TranslationFailure.Configuration, message = "Credential cipher unavailable")
        val existingCiphertext = when (targetProvider) {
            LlmProvider.Anthropic -> current.encryptedAnthropicApiKey
            LlmProvider.OpenRouter -> current.encryptedApiKey
            LlmProvider.Custom -> current.encryptedCustomApiKey
        }
        val nextEncrypted = credentialCipher.update(draft, existingCiphertext, remove)
        return update { existing ->
            val withKey = when (targetProvider) {
                LlmProvider.Anthropic -> existing.copy(encryptedAnthropicApiKey = nextEncrypted)
                LlmProvider.OpenRouter -> existing.copy(encryptedApiKey = nextEncrypted)
                LlmProvider.Custom -> existing.copy(encryptedCustomApiKey = nextEncrypted)
            }
            withKey.copy(
                llmEnabled = when {
                    remove && withKey.llmProvider == targetProvider -> false
                    draft.isNotBlank() -> true
                    else -> withKey.llmEnabled
                },
            )
        }
    }

    suspend fun decryptApiKey(settings: TranslationSettings): String? {
        val ciphertext = settings.activeEncryptedApiKey
        if (ciphertext.isBlank()) return null
        val credentialCipher = cipher
            ?: throw TranslationException(TranslationFailure.Configuration, message = "Credential cipher unavailable")
        return credentialCipher.decrypt(ciphertext).takeIf { it.isNotBlank() }
    }

    private fun decode(raw: String?): TranslationSettings =
        normalize(
            raw?.let { runCatching { json.decodeFromString<TranslationSettings>(it) }.getOrNull() }
                ?: TranslationSettings(),
        )

    private fun normalize(settings: TranslationSettings): TranslationSettings = settings.copy(
        llmEndpointUrl = settings.llmEndpointUrl.trim().ifBlank { DEFAULT_OPENROUTER_ENDPOINT },
        llmModel = settings.llmModel.trim().ifBlank { TranslationSettings.defaultModelFor(settings.llmProvider) },
        targetLanguageCode = settings.targetLanguageCode.trim().lowercase().ifBlank { "en" },
    )
}

internal fun validateTranslationEndpointUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull()
        ?: throw TranslationException(TranslationFailure.Configuration, message = "Endpoint URL is invalid.")
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase()
    if (host.isNullOrBlank()) {
        throw TranslationException(TranslationFailure.Configuration, message = "Endpoint URL must include a host.")
    }
    val schemeAllowed = when (scheme) {
        "https" -> true
        "http" -> host.isPrivateHttpHost()
        else -> false
    }
    if (!schemeAllowed) {
        throw TranslationException(
            TranslationFailure.Configuration,
            message = "Endpoint URL must use HTTPS (HTTP is only allowed for local/private hosts).",
        )
    }
    return trimmed
}
