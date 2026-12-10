package moe.antimony.hoshi.features.translation

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.shiori.KeystoreTextCipher

/** Non-exportable Android Keystore AES-GCM cipher; DataStore stores ciphertext only. */
@Singleton
class TranslationCredentialCipher @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val cipher = KeystoreTextCipher(alias = "hoshi.translation.credentials", aad = "translation.llm.apiKey")

    suspend fun update(draft: String, saved: String, remove: Boolean = false): String =
        resolveTranslationCredential(draft, saved, remove) { encrypt(it) }

    suspend fun encrypt(value: String): String = withContext(io) { cipher.encrypt(value) }

    suspend fun decrypt(value: String): String = withContext(io) {
        try {
            cipher.decrypt(value)
        } catch (error: Exception) {
            throw TranslationException(
                failure = TranslationFailure.Configuration,
                message = "Saved API key could not be decrypted. Please re-enter it.",
                cause = error,
            )
        }
    }
}

/** Blank drafts retain saved ciphertext; removal clears without re-encrypting or revealing old keys. */
internal suspend fun resolveTranslationCredential(
    draft: String,
    saved: String,
    remove: Boolean,
    encrypt: suspend (String) -> String,
): String {
    if (remove) return ""
    if (draft.isBlank()) return saved
    val value = draft.trim()
    if (value.any { it <= ' ' || it >= '\u007f' }) {
        throw TranslationException(
            failure = TranslationFailure.Configuration,
            message = "API key must contain printable ASCII characters without spaces.",
        )
    }
    return encrypt(value)
}
