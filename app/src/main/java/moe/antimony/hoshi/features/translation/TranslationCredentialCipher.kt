package moe.antimony.hoshi.features.translation

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.di.IoDispatcher

/** Non-exportable Android Keystore AES-GCM cipher; DataStore stores ciphertext only. */
@Singleton
class TranslationCredentialCipher @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val alias = "hoshi.translation.credentials"
    private val aad = "translation.llm.apiKey"

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    suspend fun update(draft: String, saved: String, remove: Boolean = false): String =
        resolveTranslationCredential(draft, saved, remove) { encrypt(it) }

    suspend fun encrypt(value: String): String = withContext(io) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        Base64.getEncoder().encodeToString(cipher.iv + ciphertext)
    }

    suspend fun decrypt(value: String): String = withContext(io) {
        try {
            val bytes = Base64.getDecoder().decode(value)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
            cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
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
