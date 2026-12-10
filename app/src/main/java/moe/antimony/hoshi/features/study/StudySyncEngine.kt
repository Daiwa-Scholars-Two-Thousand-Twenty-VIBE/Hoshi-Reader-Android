package moe.antimony.hoshi.features.study

import java.time.LocalDate
import kotlin.math.roundToLong
import moe.antimony.hoshi.epub.ReadingSession

/** The gist calls a sync needs. [StudyGistClient] in the app, an in-memory gist in tests. */
internal interface StudyGistApi {
    suspend fun findDrillGist(): String?
    suspend fun read(id: String, names: Collection<String>): GistSnapshot
    suspend fun readVersion(id: String, version: String, names: Collection<String>): Map<String, String?>
    suspend fun write(id: String, files: Map<String, String>): List<String>
}

internal class StudyGistClientApi(private val client: StudyGistClient) : StudyGistApi {
    override suspend fun findDrillGist() = client.findDrillGist()
    override suspend fun read(id: String, names: Collection<String>) = client.read(id, names)
    override suspend fun readVersion(id: String, version: String, names: Collection<String>) = client.readVersion(id, version, names)
    override suspend fun write(id: String, files: Map<String, String>) = client.write(id, files)
}

internal data class StudySyncInput(
    val knownGistId: String?,
    val deviceId: String,
    val deviceName: String,
    val days: Map<String, ReadingLogDay>,
    val pending: List<ShioriCapture>,
    val now: Long,
)

internal data class StudySyncResult(
    val gistId: String,
    /** Queued captures that are now in the gist and can leave the local queue. */
    val deliveredCaptureIds: Set<String>,
    val writes: Int,
    val log: ShioriReadingLog,
)

/**
 * One sync: read the drill's gist, merge this device's reading days and queued captures into
 * Shiori's two files, and write back only what changed. Same safety rules as the drill:
 * a file that is there but unreadable is never written over, and versions another writer added
 * between our read and our write are folded in and written again (up to three rounds).
 */
internal object StudySyncEngine {
    private val names = listOf(StudyGistFiles.READING_LOG_FILE, StudyGistFiles.CAPTURES_FILE)

    suspend fun sync(api: StudyGistApi, input: StudySyncInput): StudySyncResult {
        var id = input.knownGistId?.takeIf { it.isNotBlank() } ?: api.findDrillGist() ?: throw drillGistMissing()
        val snapshot = try {
            api.read(id, names)
        } catch (error: StudySyncException) {
            if (error.failure != StudySyncFailure.GistNotFound || input.knownGistId.isNullOrBlank()) throw error
            // The remembered gist is gone: look once more, as the drill does.
            id = api.findDrillGist() ?: throw drillGistMissing()
            api.read(id, names)
        }
        val remoteLog = snapshot.files[StudyGistFiles.READING_LOG_FILE].let(::decodeReadingLog).presentOrThrow(StudyGistFiles.READING_LOG_FILE)
        val remoteCaptures = snapshot.files[StudyGistFiles.CAPTURES_FILE].let(::decodeCaptures).presentOrThrow(StudyGistFiles.CAPTURES_FILE)

        var log = StudyLogMerge.upsertDevice(remoteLog, input.deviceId, input.deviceName, input.days, input.now)
        var captures = StudyLogMerge.mergeCaptures(remoteCaptures, null, input.pending)
        var writtenLog = remoteLog
        var writtenCaptures = remoteCaptures
        var writes = 0
        var base = snapshot.versions.firstOrNull()

        for (round in 0..3) {
            val files = buildMap {
                if (log != writtenLog) put(StudyGistFiles.READING_LOG_FILE, encodeReadingLog(log))
                // No captures yet and no file: nothing to create.
                if (captures != writtenCaptures && !(writtenCaptures == null && captures.items.isEmpty())) {
                    put(StudyGistFiles.CAPTURES_FILE, encodeCaptures(captures))
                }
            }
            if (files.isEmpty()) break
            val versions = api.write(id, files)
            writes++
            writtenLog = log
            writtenCaptures = captures
            if (round == 3) break
            val missed = missedGistVersions(versions, base)
            if (missed.isEmpty()) break
            for (version in missed) {
                val old = api.readVersion(id, version, names)
                // A damaged copy in between is skipped: what we write next is whole and readable.
                (decodeReadingLog(old[StudyGistFiles.READING_LOG_FILE]) as? GistFileState.Present)?.let { log = StudyLogMerge.mergeLogs(log, it.value) }
                (decodeCaptures(old[StudyGistFiles.CAPTURES_FILE]) as? GistFileState.Present)?.let { captures = StudyLogMerge.mergeCaptures(captures, it.value) }
            }
            base = versions.firstOrNull()
        }
        val inGist = (writtenCaptures?.items.orEmpty()).mapTo(hashSetOf()) { it.id }
        return StudySyncResult(
            gistId = id,
            deliveredCaptureIds = input.pending.mapNotNullTo(linkedSetOf()) { it.id.takeIf(inGist::contains) },
            writes = writes,
            log = writtenLog ?: log,
        )
    }

    private fun <T> GistFileState<T>.presentOrThrow(name: String): T? = when (this) {
        GistFileState.Missing -> null
        is GistFileState.Present -> value
        is GistFileState.Damaged -> throw StudySyncException(
            StudySyncFailure.DamagedFile,
            "$name in the gist cannot be read ($reason), so nothing was written",
        )
    }

    private fun drillGistMissing() = StudySyncException(
        StudySyncFailure.GistNotFound,
        "No N2 drill gist on this GitHub account. Turn on sync in the drill first",
    )
}

/** One Hoshi reading session, already assigned to its statistics day. */
internal data class DatedSession(val day: LocalDate, val id: String, val session: ReadingSession)

/** Per-day totals for the reading log, from sessions on or after [since]. */
internal fun readingLogDays(sessions: Iterable<DatedSession>, since: LocalDate): Map<String, ReadingLogDay> =
    sessions.filter { !it.day.isBefore(since) && it.session.readingTime > 0.0 }
        .groupBy { it.day.toString() }
        .mapValues { (_, list) ->
            val perSession = list.associate { it.id to it.session.readingTime.roundToLong().toDouble() }
                .filterValues { it > 0.0 }
            ReadingLogDay(
                min = (list.sumOf { it.session.readingTime } / 60.0 * 10).roundToLong() / 10.0,
                chars = list.sumOf { it.session.charactersRead.coerceAtLeast(0) },
                s = perSession.toSortedMap(),
            )
        }
        .filterValues { it.min > 0.0 }
        .toSortedMap()
