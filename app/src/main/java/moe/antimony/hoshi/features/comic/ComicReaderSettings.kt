package moe.antimony.hoshi.features.comic

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.di.IoDispatcher

/** Comic reader options that apply to every book. Per-book overrides live on [ComicBookEntry]. */
@Serializable
data class ComicReaderSettings(
    val pageTone: ComicPageTone = ComicPageTone(),
    /** Two pages side by side when the screen is wider than tall. */
    val twoPageSpreads: Boolean = true,
    /** Crop white page margins so the art fills more of the screen. */
    val autoCropMargins: Boolean = false,
    /** Tapping the left or right edge turns the page (Hoshi's EPUB reader only swipes). */
    val tapZonesTurnPages: Boolean = true,
    /** Onyx Boox only: fast waveform while panning/zooming and periodic full refreshes. */
    val einkRefreshControl: Boolean = false,
    /** Full (flashing) refresh every N page turns; 0 never. */
    val einkFullRefreshEvery: Int = DEFAULT_FULL_REFRESH_EVERY,
    /** Also use the fast waveform for page turns, then redraw the page in full grey quality. */
    val einkFastPageTurns: Boolean = false,
) {
    companion object {
        const val DEFAULT_FULL_REFRESH_EVERY = 8
        const val MAX_FULL_REFRESH_EVERY = 30
    }
}

/**
 * Stores [ComicReaderSettings] as a small JSON file next to the comic index, so the comic
 * reader needs no hook in upstream's settings DataStore.
 */
@Singleton
class ComicReaderSettingsStore @Inject constructor(
    @param:FilesDir private val filesDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val mutex = Mutex()
    private val file: File get() = File(File(filesDir, "Comics"), "comic_reader_settings.json")
    private val _settings = MutableStateFlow(ComicReaderSettings())
    val settings: StateFlow<ComicReaderSettings> = _settings.asStateFlow()

    @Volatile
    private var loaded = false

    suspend fun load(): ComicReaderSettings = withContext(io) {
        mutex.withLock { ensureLoadedLocked() }
    }

    suspend fun update(transform: (ComicReaderSettings) -> ComicReaderSettings): ComicReaderSettings = withContext(io) {
        mutex.withLock {
            val next = transform(ensureLoadedLocked())
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(ComicReaderSettings.serializer(), next), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
            _settings.value = next
            next
        }
    }

    /** The file's JSON as stored (for backup), or null when the user never changed a setting. */
    internal suspend fun rawJson(): String? = withContext(io) {
        mutex.withLock { file.takeIf { it.isFile }?.readText(Charsets.UTF_8) }
    }

    internal suspend fun restoreJson(raw: String) {
        val restored = json.decodeFromString(ComicReaderSettings.serializer(), raw)
        update { restored }
    }

    private fun ensureLoadedLocked(): ComicReaderSettings {
        if (!loaded) {
            loaded = true
            _settings.value = runCatching {
                json.decodeFromString(ComicReaderSettings.serializer(), file.readText(Charsets.UTF_8))
            }.getOrNull() ?: ComicReaderSettings()
        }
        return _settings.value
    }
}
