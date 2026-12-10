package moe.antimony.hoshi.features.study

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** An in-memory gist with GitHub's version history: every write is a new version, newest first. */
private class FakeGist(initial: Map<String, String>) : StudyGistApi {
    val versions = mutableListOf("v0" to initial) // newest last internally
    var beforeWrite: (FakeGist) -> Unit = {}
    var writes = 0
    val id = "gist1"

    val latest: Map<String, String> get() = versions.last().second
    fun push(files: Map<String, String>) {
        versions += "v${versions.size}" to (latest + files)
    }

    override suspend fun findDrillGist(): String? = id.takeIf { StudyGistFiles.DRILL_FILE in latest }
    override suspend fun read(id: String, names: Collection<String>): GistSnapshot {
        if (id != this.id) throw StudySyncException(StudySyncFailure.GistNotFound, "Gist not found")
        return GistSnapshot(id, names.associateWith { latest[it] }, versions.map { it.first }.reversed())
    }
    override suspend fun readVersion(id: String, version: String, names: Collection<String>): Map<String, String?> {
        val files = versions.first { it.first == version }.second
        return names.associateWith { files[it] }
    }
    override suspend fun write(id: String, files: Map<String, String>): List<String> {
        beforeWrite(this)
        beforeWrite = {}
        writes++
        push(files)
        return versions.map { it.first }.reversed()
    }
}

class StudySyncEngineTest {
    private val drill = mapOf(StudyGistFiles.DRILL_FILE to """{"app":"n2-grammar-drill","v":1,"state":{}}""")
    private fun input(
        days: Map<String, ReadingLogDay> = mapOf("2026-12-10" to ReadingLogDay(12.0, 900, mapOf("S1" to 720.0))),
        pending: List<ShioriCapture> = emptyList(),
        device: String = "boox",
        gist: String? = null,
    ) = StudySyncInput(gist, device, device.uppercase(), days, pending, now = 1000)

    private fun logOf(gist: FakeGist) = (decodeReadingLog(gist.latest[StudyGistFiles.READING_LOG_FILE]) as GistFileState.Present).value
    private fun capturesOf(gist: FakeGist) = (decodeCaptures(gist.latest[StudyGistFiles.CAPTURES_FILE]) as GistFileState.Present).value

    @Test
    fun firstSyncCreatesTheLogNextToTheDrillFileWithoutTouchingIt() = runTest {
        val gist = FakeGist(drill)
        val result = StudySyncEngine.sync(gist, input())
        assertEquals("gist1", result.gistId)
        assertEquals(drill.getValue(StudyGistFiles.DRILL_FILE), gist.latest[StudyGistFiles.DRILL_FILE])
        assertEquals(12.0, logOf(gist).minutesByDay().getValue("2026-12-10"), 1e-9)
        assertFalse("no captures, no captures file", StudyGistFiles.CAPTURES_FILE in gist.latest)
    }

    @Test
    fun aSecondIdenticalSyncWritesNothing() = runTest {
        val gist = FakeGist(drill)
        StudySyncEngine.sync(gist, input())
        val again = StudySyncEngine.sync(gist, input(gist = "gist1"))
        assertEquals(0, again.writes)
        assertEquals(1, gist.writes)
    }

    @Test
    fun noDrillGistIsAClearError() = runTest {
        try {
            StudySyncEngine.sync(FakeGist(emptyMap()), input())
            fail("expected an error")
        } catch (error: StudySyncException) {
            assertEquals(StudySyncFailure.GistNotFound, error.failure)
        }
    }

    @Test
    fun aRememberedGistThatIsGoneIsLookedUpAgain() = runTest {
        val gist = FakeGist(drill)
        assertEquals("gist1", StudySyncEngine.sync(gist, input(gist = "deleted")).gistId)
    }

    @Test
    fun aDamagedLogIsNeverWrittenOver() = runTest {
        val gist = FakeGist(drill + (StudyGistFiles.READING_LOG_FILE to "{oops"))
        try {
            StudySyncEngine.sync(gist, input())
            fail("expected an error")
        } catch (error: StudySyncException) {
            assertEquals(StudySyncFailure.DamagedFile, error.failure)
        }
        assertEquals(0, gist.writes)
        assertEquals("{oops", gist.latest[StudyGistFiles.READING_LOG_FILE])
    }

    @Test
    fun anotherDevicesWriteBetweenReadAndWriteIsFoldedIn() = runTest {
        val gist = FakeGist(drill)
        val phoneDays = mapOf("2026-12-10" to ReadingLogDay(20.0, 0, mapOf("P1" to 1200.0)))
        val phoneCapture = ShioriCapture("cap-phone", "猫が好きだ。", date = "2026-12-10", ts = 5)
        // The phone syncs after the Boox read the gist but before the Boox writes.
        gist.beforeWrite = {
            val phoneLog = StudyLogMerge.upsertDevice(null, "phone", "PHONE", phoneDays, 900)
            it.push(
                mapOf(
                    StudyGistFiles.READING_LOG_FILE to encodeReadingLog(phoneLog),
                    StudyGistFiles.CAPTURES_FILE to encodeCaptures(ShioriCaptures(items = listOf(phoneCapture))),
                ),
            )
        }
        val booxCapture = ShioriCapture("cap-boox", "雨が降りそうだ。", en = "It looks like rain.", date = "2026-12-10", ts = 7)
        val result = StudySyncEngine.sync(gist, input(pending = listOf(booxCapture)))

        assertEquals(2, result.writes)
        val log = logOf(gist)
        assertEquals(setOf("boox", "phone"), log.devices.keys)
        assertEquals(32.0, log.minutesByDay().getValue("2026-12-10"), 1e-9)
        assertEquals(listOf("cap-phone", "cap-boox"), capturesOf(gist).items.map { it.id })
        assertEquals(setOf("cap-boox"), result.deliveredCaptureIds)
        assertEquals(drill.getValue(StudyGistFiles.DRILL_FILE), gist.latest[StudyGistFiles.DRILL_FILE])
    }

    @Test
    fun aCaptureAlreadyInTheGistCountsAsDeliveredWithoutAWrite() = runTest {
        val capture = ShioriCapture("c1", "本を読む。", date = "2026-12-10", ts = 1)
        val gist = FakeGist(drill)
        StudySyncEngine.sync(gist, input(pending = listOf(capture)))
        val writes = gist.writes
        val again = StudySyncEngine.sync(gist, input(pending = listOf(capture), gist = "gist1"))
        assertEquals(writes, gist.writes)
        assertEquals(setOf("c1"), again.deliveredCaptureIds)
        assertTrue(capturesOf(gist).items.single().ja == "本を読む。")
    }
}
