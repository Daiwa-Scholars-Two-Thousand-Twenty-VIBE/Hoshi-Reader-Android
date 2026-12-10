package moe.antimony.hoshi.features.comic

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.epub.ReadingSession
import moe.antimony.hoshi.epub.ReadingSessions
import moe.antimony.hoshi.features.reader.ReaderSettingsRepository
import moe.antimony.hoshi.features.sync.Timestamped

/** One manga's or PDF's reading history, as the statistics screen reads it. */
data class ComicStatisticsBook(
    val comicId: String,
    val title: String,
    val coverPath: String?,
    val sessions: ReadingSessions,
)

@Serializable
private data class ComicStatisticsInfo(val title: String = "")

/**
 * Reading sessions for comics, in upstream's own format ([ReadingSessions], the same JSON as an
 * EPUB's `statistics.json`), under `Comics/statistics/<comic id>/`. The folder outlives the book,
 * so deleting a volume keeps its reading time in the daily totals, as Hoshi does for EPUBs.
 */
@Singleton
class ComicStatisticsStore internal constructor(
    private val filesDir: File,
    private val io: CoroutineDispatcher,
    internal val resetMinutes: suspend () -> Int,
) {
    @Inject constructor(
        @FilesDir filesDir: File,
        @IoDispatcher io: CoroutineDispatcher,
        readerSettings: ReaderSettingsRepository,
    ) : this(filesDir, io, { runCatching { readerSettings.statisticsResetMinutes.first() }.getOrDefault(0) })

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = MapSerializer(String.serializer(), Timestamped.serializer(ReadingSession.serializer().nullable))
    private val mutex = Mutex()
    private val revision = MutableStateFlow(0)
    val changes: StateFlow<Int> = revision.asStateFlow()

    internal val root: File get() = File(filesDir, ROOT_PATH)

    suspend fun load(comicId: String): ReadingSessions = locked { read(dir(comicId)) }

    /**
     * Stores the tracker's open sessions, like upstream's `saveTrackedSession`: a session deleted
     * from the statistics screen (a tombstone) stays deleted. Copies the cover once, so the
     * statistics keep it after the book is deleted.
     */
    suspend fun saveTrackedSessions(
        comicId: String,
        title: String,
        cover: File?,
        sessions: ReadingSessions,
        now: Long = System.currentTimeMillis(),
    ): ReadingSessions = locked {
        val dir = dir(comicId)
        val stored = read(dir)
        var next = stored
        for ((id, record) in sessions) {
            val session = record.value ?: continue
            if (stored[id]?.let { it.value == null } == true || !session.hasActivity || stored[id]?.value == session) continue
            next = next + (id to Timestamped<ReadingSession?>(now, session))
        }
        if (next != stored) {
            dir.mkdirs()
            write(File(dir, SESSIONS_FILE), json.encodeToString(serializer, next))
            write(File(dir, INFO_FILE), json.encodeToString(ComicStatisticsInfo.serializer(), ComicStatisticsInfo(title)))
            val storedCover = File(dir, COVER_FILE)
            if (!storedCover.isFile && cover?.isFile == true) runCatching { cover.copyTo(storedCover, overwrite = true) }
            revision.value += 1
        }
        next
    }

    suspend fun loadAll(): List<ComicStatisticsBook> = locked {
        root.listFiles().orEmpty()
            .filter { it.isDirectory && isValidId(it.name) }
            .mapNotNull { dir -> book(dir) }
            .filter { book -> book.sessions.values.any { it.value != null } }
    }

    suspend fun loadBook(comicId: String): ComicStatisticsBook? = locked {
        dir(comicId).takeIf { it.isDirectory }?.let(::book)
    }

    suspend fun edit(comicId: String, sessionId: String, characters: Int?, readingTime: Double?) = mutate(comicId) { sessions ->
        val stored = sessions[sessionId]?.value ?: return@mutate sessions
        val changed = stored.copy(charactersRead = characters ?: stored.charactersRead, readingTime = readingTime ?: stored.readingTime)
        if (changed == stored) sessions else sessions + (sessionId to Timestamped<ReadingSession?>(System.currentTimeMillis(), changed))
    }

    suspend fun delete(comicId: String, ids: Collection<String>) = mutate(comicId) { sessions ->
        val now = System.currentTimeMillis()
        sessions.toMutableMap().apply {
            ids.filter { this[it]?.value != null }.forEach { this[it] = Timestamped(now, null) }
        }
    }

    /** Merges restored sessions into the stored ones (newest record wins per session). */
    internal suspend fun mergeSessions(
        comicId: String,
        title: String,
        incoming: ReadingSessions,
        cover: File? = null,
    ) = locked {
        val dir = dir(comicId)
        val stored = read(dir)
        val merged = Timestamped.merge(stored, incoming)
        val storedCover = File(dir, COVER_FILE)
        if (cover?.isFile == true && !storedCover.isFile && merged.isNotEmpty()) {
            dir.mkdirs()
            runCatching { cover.copyTo(storedCover, overwrite = true) }
        }
        if (merged != stored) {
            dir.mkdirs()
            write(File(dir, SESSIONS_FILE), json.encodeToString(serializer, merged))
            if (!File(dir, INFO_FILE).isFile) {
                write(File(dir, INFO_FILE), json.encodeToString(ComicStatisticsInfo.serializer(), ComicStatisticsInfo(title)))
            }
            revision.value += 1
        }
    }

    internal fun parseSessions(raw: String): ReadingSessions = json.decodeFromString(serializer, raw)

    internal fun notifyChanged() {
        revision.value += 1
    }

    private suspend fun mutate(comicId: String, transform: (ReadingSessions) -> ReadingSessions) = locked {
        val dir = dir(comicId)
        val stored = read(dir)
        val next = transform(stored)
        if (next != stored) {
            dir.mkdirs()
            write(File(dir, SESSIONS_FILE), json.encodeToString(serializer, next))
            revision.value += 1
        }
    }

    private fun book(dir: File): ComicStatisticsBook? = runCatching {
        val info = File(dir, INFO_FILE).takeIf { it.isFile }
            ?.let { json.decodeFromString(ComicStatisticsInfo.serializer(), it.readText()) }
        ComicStatisticsBook(
            comicId = dir.name,
            title = info?.title.orEmpty(),
            coverPath = File(dir, COVER_FILE).takeIf { it.isFile }?.absolutePath,
            sessions = read(dir),
        )
    }.getOrNull()

    private fun read(dir: File): ReadingSessions {
        val file = File(dir, SESSIONS_FILE)
        if (!file.isFile) return emptyMap()
        return json.decodeFromString(serializer, file.readText())
    }

    private fun write(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    private fun dir(comicId: String): File {
        require(isValidId(comicId)) { "Invalid comic id." }
        return File(root, comicId)
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(io) { mutex.withLock { block() } }

    internal companion object {
        const val ROOT_PATH = "Comics/statistics"
        const val SESSIONS_FILE = "statistics.json"
        const val INFO_FILE = "book.json"
        const val COVER_FILE = "cover.jpg"

        fun isValidId(id: String): Boolean = id.isNotBlank() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}
