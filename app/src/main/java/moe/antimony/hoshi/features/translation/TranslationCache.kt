package moe.antimony.hoshi.features.translation

import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.CacheDir
import moe.antimony.hoshi.di.IoDispatcher

@Serializable
private data class CachedTranslationRecord(
    val key: String,
    val translation: String,
    val notes: String? = null,
    val model: String,
)

@Serializable
private data class CachedTranslationFile(
    val entries: List<CachedTranslationRecord> = emptyList(),
)

/** Bounded durable LRU cache for LLM sentence translations so re-taps are instant and offline. */
@Singleton
class TranslationCache @Inject constructor(
    @param:CacheDir private val cacheDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val file: File get() = File(cacheDir, "sentence_translations_v1.json")
    private var loaded = false
    private val entries = LinkedHashMap<String, CachedTranslationRecord>(64, 0.75f, true)

    suspend fun get(key: String): LlmTranslationResult? = withContext(io) {
        mutex.withLock {
            ensureLoadedLocked()
            entries[key]?.let {
                LlmTranslationResult(
                    translation = it.translation,
                    notes = it.notes,
                    model = it.model,
                    fromCache = true,
                )
            }
        }
    }

    suspend fun put(key: String, result: LlmTranslationResult) = withContext(io) {
        mutex.withLock {
            ensureLoadedLocked()
            entries[key] = CachedTranslationRecord(
                key = key,
                translation = result.translation,
                notes = result.notes,
                model = result.model,
            )
            while (entries.size > MAX_ENTRIES) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
            persistLocked()
        }
    }

    suspend fun size(): Int = withContext(io) {
        mutex.withLock {
            ensureLoadedLocked()
            entries.size
        }
    }

    suspend fun clear() = withContext(io) {
        mutex.withLock {
            entries.clear()
            loaded = true
            runCatching { file.delete() }
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        val decoded = runCatching {
            json.decodeFromString<CachedTranslationFile>(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        decoded.entries.takeLast(MAX_ENTRIES).forEach { record ->
            entries[record.key] = record
        }
    }

    private fun persistLocked() {
        runCatching {
            cacheDir.mkdirs()
            val payload = json.encodeToString(CachedTranslationFile(entries.values.toList()))
            val tmp = File(cacheDir, "${file.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val MAX_ENTRIES = 500

        fun cacheKey(
            request: TranslationRequest,
            provider: LlmProvider = LlmProvider.OpenRouter,
            model: String,
            includeGrammarNotes: Boolean,
            includeSurroundingContext: Boolean,
            targetLanguageCode: String,
            endpointUrl: String = "",
            explainInSimpleJapanese: Boolean = false,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(part: String) {
                digest.update(part.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            feed("llm-v3")
            feed(provider.name)
            if (provider == LlmProvider.Custom) {
                feed(endpointUrl.trim())
            }
            feed(model.trim())
            feed(includeGrammarNotes.toString())
            feed(request.sourceLanguageId)
            feed(targetLanguageCode)
            feed(request.sentence.trim())
            if (includeGrammarNotes) {
                feed(request.selectedWord.trim())
                // Only the notes change language, so the flag only matters when notes are on.
                feed(if (explainInSimpleJapanese) "notes:yasashii-ja" else "notes:default")
            }
            if (includeSurroundingContext) {
                feed(request.precedingContext.joinToString("\n"))
                feed(request.followingContext.joinToString("\n"))
                feed(request.chapterPassage)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
