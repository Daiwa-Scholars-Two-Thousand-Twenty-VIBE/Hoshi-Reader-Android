package moe.antimony.hoshi.features.study

import java.time.LocalDate
import java.time.ZoneOffset
import moe.antimony.hoshi.epub.ReadingSession
import moe.antimony.hoshi.features.sync.Timestamped
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicDatedSessionsTest {
    @Test
    fun comicSessionsAreDatedWithResetTimeAndPrefixed() {
        // 2026-12-10 02:30 UTC with a 4-hour (240 minute) day reset belongs to 9 Dec.
        val started = LocalDate.of(2026, 12, 10).atTime(2, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val session = ReadingSession(startedAt = started, endedAt = started + 600_000, readingTime = 600.0)
        val dated = comicDatedSessions(
            mapOf("abc" to Timestamped(started, session), "gone" to Timestamped<ReadingSession?>(started, null)),
            resetMinutes = 240,
            zone = ZoneOffset.UTC,
        )
        assertEquals(listOf(DatedSession(LocalDate.of(2026, 12, 9), "comic:abc", session)), dated)
    }
}
