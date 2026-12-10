package moe.antimony.hoshi.features.study

import java.time.LocalDate
import moe.antimony.hoshi.epub.ReadingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyLogMergeTest {
    private fun day(min: Double, vararg sessions: Pair<String, Double>) =
        ReadingLogDay(min = min, chars = 0, s = sessions.toMap())

    @Test
    fun upsertReplacesOwnDaysKeepsOtherDevicesAndOlderOwnDays() {
        val remote = ShioriReadingLog(
            devices = mapOf(
                "boox" to ReadingLogDevice("Boox", 100, mapOf("2026-12-01" to day(10.0), "2026-12-09" to day(5.0))),
                "phone" to ReadingLogDevice("Phone", 200, mapOf("2026-12-09" to day(30.0))),
            ),
        )
        val merged = StudyLogMerge.upsertDevice(remote, "boox", "Boox", mapOf("2026-12-09" to day(20.0), "2026-12-10" to day(7.5)), now = 300)
        assertEquals(remote.devices["phone"], merged.devices["phone"])
        val boox = merged.devices.getValue("boox")
        assertEquals(listOf("2026-12-01", "2026-12-09", "2026-12-10"), boox.days.keys.toList())
        assertEquals(20.0, boox.days.getValue("2026-12-09").min, 0.0)
        assertEquals(300L, boox.updated)
    }

    @Test
    fun upsertIsIdempotentAndKeepsTimestampWhenNothingChanged() {
        val once = StudyLogMerge.upsertDevice(null, "boox", "Boox", mapOf("2026-12-10" to day(7.0)), now = 100)
        val twice = StudyLogMerge.upsertDevice(once, "boox", "Boox", mapOf("2026-12-10" to day(7.0)), now = 999)
        assertEquals(once, twice)
        assertEquals(100L, twice.devices.getValue("boox").updated)
    }

    @Test
    fun mergeLogsNeverDropsADeviceOrDay() {
        val a = ShioriReadingLog(devices = mapOf("boox" to ReadingLogDevice("Boox", 500, mapOf("2026-12-10" to day(40.0)))))
        val b = ShioriReadingLog(
            devices = mapOf(
                "boox" to ReadingLogDevice("Boox", 400, mapOf("2026-12-09" to day(12.0), "2026-12-10" to day(25.0))),
                "phone" to ReadingLogDevice("Phone", 450, mapOf("2026-12-10" to day(9.0))),
            ),
        )
        for (merged in listOf(StudyLogMerge.mergeLogs(a, b), StudyLogMerge.mergeLogs(b, a))) {
            assertEquals(setOf("boox", "phone"), merged.devices.keys)
            val boox = merged.devices.getValue("boox")
            assertEquals(12.0, boox.days.getValue("2026-12-09").min, 0.0)
            assertEquals("newer device entry wins the shared day", 40.0, boox.days.getValue("2026-12-10").min, 0.0)
            assertEquals(500L, boox.updated)
        }
    }

    @Test
    fun minutesByDayCountsASessionSyncedToTwoDevicesOnce() {
        val log = ShioriReadingLog(
            devices = mapOf(
                "boox" to ReadingLogDevice("Boox", 1, mapOf("2026-12-10" to day(30.0, "S1" to 1200.0, "S2" to 600.0))),
                // The phone got S1 through Hoshi's statistics sync, and read S3 itself.
                "phone" to ReadingLogDevice("Phone", 1, mapOf("2026-12-10" to day(25.0, "S1" to 1200.0, "S3" to 300.0))),
                // An entry without session detail is added as it is.
                "old" to ReadingLogDevice("Old", 1, mapOf("2026-12-10" to day(4.0), "2026-12-09" to day(6.0))),
            ),
        )
        val minutes = log.minutesByDay()
        assertEquals(20.0 + 10.0 + 5.0 + 4.0, minutes.getValue("2026-12-10"), 1e-9)
        assertEquals(6.0, minutes.getValue("2026-12-09"), 1e-9)
    }

    @Test
    fun capturesAreAUnionByIdThatNeverRewritesAnEntry() {
        val first = ShioriCapture("a", "彼は来なかった。", en = "He didn't come.", date = "2026-12-09", ts = 10)
        val edited = first.copy(ja = "changed")
        val second = ShioriCapture("b", "雨が降りそうだ。", date = "2026-12-10", ts = 20)
        val merged = StudyLogMerge.mergeCaptures(
            ShioriCaptures(items = listOf(second, first)),
            ShioriCaptures(items = listOf(edited)),
            extra = listOf(second, ShioriCapture("", "no id", date = "x", ts = 1)),
        )
        assertEquals(listOf("a", "b"), merged.items.map { it.id })
        assertEquals("彼は来なかった。", merged.items.first().ja)
    }

    @Test
    fun missedVersionsMatchTheDrillRule() {
        assertEquals(emptyList<String>(), missedGistVersions(listOf("w", "base", "older"), "base"))
        assertEquals(listOf("b", "c"), missedGistVersions(listOf("w", "c", "b", "base", "a"), "base"))
        assertEquals(listOf("b", "c"), missedGistVersions(listOf("w", "c", "b"), "gone"))
        assertEquals(emptyList<String>(), missedGistVersions(listOf("w"), "base"))
        assertEquals(emptyList<String>(), missedGistVersions(listOf("w", "base"), ""))
    }

    @Test
    fun damagedOrForeignFilesAreReportedNotTreatedAsEmpty() {
        assertEquals(GistFileState.Missing, decodeReadingLog(null))
        assertTrue(decodeReadingLog("{not json") is GistFileState.Damaged)
        assertTrue(decodeReadingLog("""{"app":"n2-grammar-drill","v":1}""") is GistFileState.Damaged)
        assertTrue(decodeCaptures("""{"app":"shiori","kind":"reading-log"}""") is GistFileState.Damaged)
        val log = StudyLogMerge.upsertDevice(null, "d", "D", mapOf("2026-12-10" to day(1.0, "S" to 60.0)), 5)
        assertEquals(GistFileState.Present(log), decodeReadingLog(encodeReadingLog(log)))
    }

    @Test
    fun readingLogDaysGroupsSessionsAndSkipsOldOrEmptyOnes() {
        val d10 = LocalDate.parse("2026-12-10")
        val d09 = LocalDate.parse("2026-12-09")
        val sessions = listOf(
            DatedSession(d10, "A", ReadingSession(0, 0, charactersRead = 3000, readingTime = 1500.4)),
            DatedSession(d10, "B", ReadingSession(0, 0, charactersRead = 500, readingTime = 299.6)),
            DatedSession(d09, "C", ReadingSession(0, 0, charactersRead = 100, readingTime = 0.0)),
            DatedSession(LocalDate.parse("2026-08-01"), "D", ReadingSession(0, 0, charactersRead = 9, readingTime = 600.0)),
        )
        val days = readingLogDays(sessions, since = LocalDate.parse("2026-11-01"))
        assertEquals(setOf("2026-12-10"), days.keys)
        val today = days.getValue("2026-12-10")
        assertEquals(30.0, today.min, 0.0)
        assertEquals(3500, today.chars)
        assertEquals(mapOf("A" to 1500.0, "B" to 300.0), today.s)
    }
}
