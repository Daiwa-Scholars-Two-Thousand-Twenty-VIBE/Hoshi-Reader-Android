package moe.antimony.hoshi.features.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.di.IoDispatcher

sealed interface OfflineTranslateOutcome {
    data class Translated(val text: String) : OfflineTranslateOutcome
    data object ModelNotDownloaded : OfflineTranslateOutcome
    data object UnsupportedLanguage : OfflineTranslateOutcome
}

interface OfflineSentenceTranslator {
    suspend fun isModelDownloaded(sourceLanguageId: String, targetLanguageCode: String = "en"): Boolean
    suspend fun downloadModel(sourceLanguageId: String, targetLanguageCode: String = "en")
    suspend fun deleteModel(sourceLanguageId: String)
    suspend fun translateIfDownloaded(
        sentence: String,
        sourceLanguageId: String,
        targetLanguageCode: String = "en",
    ): OfflineTranslateOutcome
}

@Singleton
class MlKitOfflineSentenceTranslator @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : OfflineSentenceTranslator {
    private val translatorMutex = Mutex()
    private var cachedKey: Pair<String, String>? = null
    private var cachedTranslator: Translator? = null

    override suspend fun isModelDownloaded(sourceLanguageId: String, targetLanguageCode: String): Boolean =
        withContext(io) {
            val source = mapToMlKitLanguage(sourceLanguageId) ?: return@withContext false
            val target = mapToMlKitLanguage(targetLanguageCode) ?: return@withContext false
            if (source == target) return@withContext true
            val manager = RemoteModelManager.getInstance()
            val models = requiredRemoteModels(source, target)
            models.all { lang ->
                manager.isModelDownloaded(TranslateRemoteModel.Builder(lang).build()).await()
            }
        }

    override suspend fun downloadModel(sourceLanguageId: String, targetLanguageCode: String) {
        withContext(io) {
            val source = mapToMlKitLanguage(sourceLanguageId)
                ?: throw TranslationException(
                    TranslationFailure.ModelUnavailable,
                    message = "Offline translation is not supported for language '$sourceLanguageId'.",
                )
            val target = mapToMlKitLanguage(targetLanguageCode)
                ?: throw TranslationException(
                    TranslationFailure.ModelUnavailable,
                    message = "Offline translation is not supported for target language '$targetLanguageCode'.",
                )
            if (source == target) return@withContext
            val manager = RemoteModelManager.getInstance()
            val conditions = DownloadConditions.Builder().build()
            for (lang in requiredRemoteModels(source, target)) {
                val model = TranslateRemoteModel.Builder(lang).build()
                if (!manager.isModelDownloaded(model).await()) {
                    manager.download(model, conditions).await()
                }
            }
        }
    }

    override suspend fun deleteModel(sourceLanguageId: String) {
        withContext(io) {
            val source = mapToMlKitLanguage(sourceLanguageId) ?: return@withContext
            if (source == TranslateLanguage.ENGLISH) return@withContext
            translatorMutex.withLock {
                if (cachedKey?.first == source || cachedKey?.second == source) {
                    cachedTranslator?.close()
                    cachedTranslator = null
                    cachedKey = null
                }
            }
            val model = TranslateRemoteModel.Builder(source).build()
            RemoteModelManager.getInstance().deleteDownloadedModel(model).await()
        }
    }

    override suspend fun translateIfDownloaded(
        sentence: String,
        sourceLanguageId: String,
        targetLanguageCode: String,
    ): OfflineTranslateOutcome = withContext(io) {
        val trimmed = sentence.trim()
        if (trimmed.isEmpty()) return@withContext OfflineTranslateOutcome.Translated("")
        val source = mapToMlKitLanguage(sourceLanguageId)
            ?: return@withContext OfflineTranslateOutcome.UnsupportedLanguage
        val target = mapToMlKitLanguage(targetLanguageCode)
            ?: return@withContext OfflineTranslateOutcome.UnsupportedLanguage
        if (source == target) return@withContext OfflineTranslateOutcome.Translated(trimmed)
        if (!isModelDownloaded(sourceLanguageId, targetLanguageCode)) {
            return@withContext OfflineTranslateOutcome.ModelNotDownloaded
        }
        val translated = translatorMutex.withLock {
            val key = source to target
            val translator = if (cachedKey == key && cachedTranslator != null) {
                cachedTranslator!!
            } else {
                cachedTranslator?.close()
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(target)
                    .build()
                Translation.getClient(options).also {
                    cachedKey = key
                    cachedTranslator = it
                }
            }
            translator.translate(trimmed).await()
        }
        OfflineTranslateOutcome.Translated(translated.trim())
    }

    companion object {
        internal fun mapToMlKitLanguage(languageId: String): String? =
            when (languageId.trim().lowercase().substringBefore('-').substringBefore('_')) {
                "ja", "jp" -> TranslateLanguage.JAPANESE
                "en" -> TranslateLanguage.ENGLISH
                "zh", "cmn" -> TranslateLanguage.CHINESE
                "ko" -> TranslateLanguage.KOREAN
                else -> TranslateLanguage.fromLanguageTag(languageId.trim().lowercase())
            }

        /** ML Kit bundles English as its pivot language; non-English endpoints require a downloaded model. */
        internal fun requiredRemoteModels(source: String, target: String): List<String> =
            listOf(source, target)
                .filter { it != TranslateLanguage.ENGLISH }
                .distinct()
    }
}
