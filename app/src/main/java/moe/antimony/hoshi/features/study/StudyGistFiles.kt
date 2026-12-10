package moe.antimony.hoshi.features.study

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The two files Shiori keeps in the N2 drill's sync gist. The drill's own file
 * (`n2-drill-progress.json`) is never read for merging and never written by Shiori.
 *
 * Both files are merge-safe: any device can write at any time, and a merge of two copies never
 * drops what either copy holds. Writers fold in versions they missed (see [missedGistVersions]).
 */
internal object StudyGistFiles {
    /** The drill's file. Shiori only uses it to find the drill's gist, like the drill does. */
    const val DRILL_FILE = "n2-drill-progress.json"
    const val READING_LOG_FILE = "shiori-reading-log.json"
    const val CAPTURES_FILE = "shiori-captures.json"
    const val APP = "shiori"
    const val READING_LOG_KIND = "reading-log"
    const val CAPTURES_KIND = "captures"

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

/**
 * Per-device, per-day reading time.
 *
 * ```json
 * { "app": "shiori", "kind": "reading-log", "v": 1,
 *   "devices": { "<device id>": { "name": "ONYX Go7", "updated": 1765400000000,
 *     "days": { "2026-12-10": { "min": 42.5, "chars": 12000, "s": { "<session id>": 1530.0 } } } } } }
 * ```
 *
 * `min` is the day's total for that device. `s` holds the seconds of each Hoshi reading session
 * behind it: Hoshi can sync statistics between devices, so two devices may report the same
 * session, and readers of this file count each session id once (see [ShioriReadingLog.minutesByDay]).
 */
@Serializable
internal data class ShioriReadingLog(
    val app: String = StudyGistFiles.APP,
    val kind: String = StudyGistFiles.READING_LOG_KIND,
    val v: Int = 1,
    val devices: Map<String, ReadingLogDevice> = emptyMap(),
) {
    val isShioriLog: Boolean get() = app == StudyGistFiles.APP && kind == StudyGistFiles.READING_LOG_KIND

    /** Minutes read per day over all devices, each session counted once. Mirrors the drill's reader. */
    fun minutesByDay(): Map<String, Double> {
        val sessions = linkedMapOf<String, Pair<String, Double>>()
        val loose = linkedMapOf<String, Double>()
        devices.values.forEach { device ->
            device.days.forEach { (day, entry) ->
                if (entry.s.isEmpty()) {
                    loose[day] = (loose[day] ?: 0.0) + entry.min.coerceAtLeast(0.0)
                } else {
                    entry.s.forEach { (id, seconds) ->
                        val previous = sessions[id]
                        if (previous == null || seconds > previous.second || (seconds == previous.second && day < previous.first)) {
                            sessions[id] = day to seconds.coerceAtLeast(0.0)
                        }
                    }
                }
            }
        }
        val result = loose.toMutableMap()
        sessions.values.forEach { (day, seconds) -> result[day] = (result[day] ?: 0.0) + seconds / 60.0 }
        return result.toSortedMap()
    }
}

@Serializable
internal data class ReadingLogDevice(
    val name: String = "",
    val updated: Long = 0,
    val days: Map<String, ReadingLogDay> = emptyMap(),
)

@Serializable
internal data class ReadingLogDay(
    val min: Double = 0.0,
    val chars: Int = 0,
    val s: Map<String, Double> = emptyMap(),
)

/** Append-only list of sentences sent from the reader. Ids are stable; an id is never rewritten. */
@Serializable
internal data class ShioriCaptures(
    val app: String = StudyGistFiles.APP,
    val kind: String = StudyGistFiles.CAPTURES_KIND,
    val v: Int = 1,
    val items: List<ShioriCapture> = emptyList(),
) {
    val isShioriCaptures: Boolean get() = app == StudyGistFiles.APP && kind == StudyGistFiles.CAPTURES_KIND
}

@Serializable
internal data class ShioriCapture(
    val id: String,
    /** The Japanese sentence. */
    val ja: String,
    /** A translation the reader had on screen, if any. */
    val en: String? = null,
    /** The word the reader tapped in the sentence, if known. */
    val word: String? = null,
    /** Book or manga title. */
    val source: String = "",
    /** Local day it was captured, `YYYY-MM-DD`. */
    val date: String,
    /** Capture time, epoch ms. */
    val ts: Long,
    val device: String = "",
)

internal object StudyLogMerge {
    /**
     * Merge this device's freshly computed days into a log. Other devices are kept exactly as they
     * are. For this device, computed days replace the same days in the log; days the log has and
     * this computation does not (older than the upload window, say) are kept. Idempotent: running it
     * twice with the same input gives the same file.
     */
    fun upsertDevice(
        log: ShioriReadingLog?,
        deviceId: String,
        deviceName: String,
        days: Map<String, ReadingLogDay>,
        now: Long,
    ): ShioriReadingLog {
        val base = log ?: ShioriReadingLog()
        val existing = base.devices[deviceId]
        val mergedDays = (existing?.days.orEmpty() + days).toSortedMap()
        val unchanged = existing != null && existing.days == mergedDays && existing.name == deviceName
        val device = if (unchanged) existing else ReadingLogDevice(name = deviceName, updated = now, days = mergedDays)
        return ShioriReadingLog(devices = (base.devices + (deviceId to device)).toSortedMap())
    }

    /**
     * Two copies of the log combined. Each device's days are unioned; where both copies have the same
     * day for the same device, the copy whose device entry was updated later wins (ties: more minutes).
     */
    fun mergeLogs(a: ShioriReadingLog?, b: ShioriReadingLog?): ShioriReadingLog {
        if (a == null) return b ?: ShioriReadingLog()
        if (b == null) return a
        val ids = (a.devices.keys + b.devices.keys).toSortedSet()
        val devices = ids.associateWith { id ->
            val x = a.devices[id]
            val y = b.devices[id]
            when {
                x == null -> y!!
                y == null -> x
                else -> {
                    val (newer, older) = if (y.updated > x.updated) y to x else x to y
                    val days = (older.days.keys + newer.days.keys).toSortedSet().associateWith { day ->
                        val n = newer.days[day]
                        val o = older.days[day]
                        when {
                            n == null -> o!!
                            o == null -> n
                            newer.updated == older.updated && o.min > n.min -> o
                            else -> n
                        }
                    }
                    ReadingLogDevice(name = newer.name.ifBlank { older.name }, updated = newer.updated, days = days)
                }
            }
        }
        return ShioriReadingLog(devices = devices)
    }

    /** Union by id, oldest first. The first copy of an id seen wins; captures are never edited. */
    fun mergeCaptures(a: ShioriCaptures?, b: ShioriCaptures?, extra: List<ShioriCapture> = emptyList()): ShioriCaptures {
        val byId = linkedMapOf<String, ShioriCapture>()
        (a?.items.orEmpty() + b?.items.orEmpty() + extra).forEach { item ->
            if (item.id.isNotBlank() && item.ja.isNotBlank()) byId.putIfAbsent(item.id, item)
        }
        return ShioriCaptures(items = byId.values.sortedWith(compareBy<ShioriCapture> { it.ts }.thenBy { it.id }))
    }
}

/**
 * GitHub keeps every version of a gist. After a write, any version listed between the write
 * (`versions[0]`) and the version the writer merged with (`base`) came from another writer meanwhile,
 * and its content is not in what was written. Returns those versions oldest first. Same rule as the
 * N2 drill's `missedVersions` (js/sync.js).
 */
internal fun missedGistVersions(versions: List<String>, base: String?): List<String> {
    if (base.isNullOrBlank() || versions.size < 2) return emptyList()
    val at = versions.indexOf(base)
    return versions.subList(1, if (at == -1) versions.size else at).reversed()
}

/** Decodes a gist file; a file that is there but cannot be read is an error, never "empty". */
internal sealed interface GistFileState<out T> {
    data object Missing : GistFileState<Nothing>
    data class Present<T>(val value: T) : GistFileState<T>
    data class Damaged(val reason: String) : GistFileState<Nothing>
}

internal fun decodeReadingLog(text: String?): GistFileState<ShioriReadingLog> {
    if (text == null) return GistFileState.Missing
    val log = runCatching { StudyGistFiles.json.decodeFromString(ShioriReadingLog.serializer(), text) }.getOrNull()
        ?: return GistFileState.Damaged("not valid JSON")
    return if (log.isShioriLog) GistFileState.Present(log) else GistFileState.Damaged("not a Shiori reading log")
}

internal fun decodeCaptures(text: String?): GistFileState<ShioriCaptures> {
    if (text == null) return GistFileState.Missing
    val captures = runCatching { StudyGistFiles.json.decodeFromString(ShioriCaptures.serializer(), text) }.getOrNull()
        ?: return GistFileState.Damaged("not valid JSON")
    return if (captures.isShioriCaptures) GistFileState.Present(captures) else GistFileState.Damaged("not a Shiori captures file")
}

internal fun encodeReadingLog(log: ShioriReadingLog): String =
    StudyGistFiles.json.encodeToString(ShioriReadingLog.serializer(), log)

internal fun encodeCaptures(captures: ShioriCaptures): String =
    StudyGistFiles.json.encodeToString(ShioriCaptures.serializer(), captures)
