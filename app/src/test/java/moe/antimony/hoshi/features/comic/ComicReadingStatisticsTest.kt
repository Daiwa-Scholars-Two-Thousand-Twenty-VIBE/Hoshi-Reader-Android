package moe.antimony.hoshi.features.comic

import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import moe.antimony.hoshi.epub.ReadingSession
import moe.antimony.hoshi.features.reader.ReaderStatisticsClock
import moe.antimony.hoshi.features.statistics.StatisticsBookContribution
import moe.antimony.hoshi.features.statistics.StatisticsDayAggregate
import moe.antimony.hoshi.features.statistics.StatisticsSnapshot
import moe.antimony.hoshi.shiori.ComicStatisticsFolders
import moe.antimony.hoshi.shiori.comicContributions
import moe.antimony.hoshi.shiori.mergeComicStatistics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicReadingStatisticsTest {
    private class FakeClock(var now: Long) : ReaderStatisticsClock {
        override fun currentTimeMillis(): Long = now
    }

    private fun page(vararg bubbles: String) = MokuroPage(blocks = bubbles.map { MokuroBlock(lines = listOf(it)) })

    // Midday local time, so a few hours of reading stay on one statistics day.
    private val noon = LocalDate.of(2026, 12, 10).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun countsCharactersLikeEpubTextWithoutPunctuation() {
        assertEquals(6, ComicReadingAccountant.countReadingCharacters("「お前、誰だ？」 ok"))
    }

    @Test
    fun eachBubbleCountsOnceAcrossRevisitsAndSpreads() {
        val clock = FakeClock(noon)
        val stats = ComicReadingAccountant(emptyMap(), resetMinutes = 0, clock = clock)
        stats.resume()
        val one = page("おはよう", "元気？")
        val two = page("行くぞ")
        clock.now += 30_000
        stats.pagesShown(listOf(0 to one))
        clock.now += 30_000
        stats.pagesShown(listOf(1 to two, 2 to null))
        clock.now += 30_000
        stats.pagesShown(listOf(0 to one)) // back to page 1: nothing new
        assertEquals(4 + 2 + 3, stats.charactersRead)

        val session = stats.sessionsToSave()!!.values.single().value!!
        assertEquals(9, session.charactersRead)
        assertEquals(90.0, session.readingTime, 0.001)
    }

    @Test
    fun timeStopsWhileInTheBackgroundAndAfterTheIdleLimit() {
        val clock = FakeClock(noon)
        val stats = ComicReadingAccountant(emptyMap(), resetMinutes = 0, clock = clock, idleLimitMs = 60_000)
        stats.resume()
        clock.now += 20_000
        stats.pagesShown(listOf(0 to null))
        stats.pause()
        clock.now += 600_000 // ten minutes away from the app
        stats.resume()
        clock.now += 10_000
        stats.pagesShown(listOf(1 to null))
        assertEquals(30.0, stats.sessionsToSave()!!.values.single().value!!.readingTime, 0.001)

        // Left on one page: the periodic check stops the clock at the limit.
        clock.now += 60_000
        stats.checkIdle()
        clock.now += 3_600_000
        stats.checkIdle()
        assertEquals(90.0, stats.sessionsToSave()!!.values.single().value!!.readingTime, 0.001)

        // The next page turn starts counting again.
        stats.pagesShown(listOf(2 to null))
        clock.now += 5_000
        stats.activity()
        assertEquals(95.0, stats.sessionsToSave()!!.values.single().value!!.readingTime, 0.001)
    }

    @Test
    fun savedSessionsAreNotSavedTwice() {
        val clock = FakeClock(noon)
        val stats = ComicReadingAccountant(emptyMap(), resetMinutes = 0, clock = clock)
        stats.resume()
        clock.now += 1_000
        stats.pagesShown(listOf(0 to page("あ")))
        stats.pause()
        val pending = stats.sessionsToSave()!!
        stats.applySavedSessions(pending)
        assertNull(stats.sessionsToSave())
    }

    @Test
    fun storeKeepsHistoryAndDeletedSessionsStayDeleted() = runTest {
        val dir = Files.createTempDirectory("comic-stats").toFile()
        val store = ComicStatisticsStore(dir, Dispatchers.Unconfined) { 0 }
        val session = ReadingSession(noon, noon + 60_000, charactersRead = 120, readingTime = 60.0)
        val saved = store.saveTrackedSessions("book-1", "Yotsuba 1", cover = null,
            sessions = mapOf("S1" to moe.antimony.hoshi.features.sync.Timestamped(noon, session)))
        assertEquals(session, saved["S1"]?.value)
        assertEquals("Yotsuba 1", store.loadAll().single().title)

        store.delete("book-1", listOf("S1"))
        val again = store.saveTrackedSessions("book-1", "Yotsuba 1", cover = null,
            sessions = mapOf("S1" to moe.antimony.hoshi.features.sync.Timestamped(noon, session.copy(readingTime = 90.0))))
        assertNull(again["S1"]?.value)
        assertTrue(store.loadAll().isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun comicDaysMergeIntoHoshiStatistics() {
        val date = LocalDate.of(2026, 12, 10)
        val epub = StatisticsBookContribution(bookId = "e", title = "Novel", coverPath = null, characters = 1000, readingSeconds = 600.0)
        val snapshot = StatisticsSnapshot(
            days = listOf(StatisticsDayAggregate(date, 1000, 600.0, 1, listOf(epub))),
            availableYears = listOf(2026),
        )
        val book = ComicStatisticsBook(
            comicId = "c1",
            title = "Manga",
            coverPath = null,
            sessions = mapOf(
                "A" to moe.antimony.hoshi.features.sync.Timestamped(noon, ReadingSession(noon, noon, 300, 900.0)),
                "B" to moe.antimony.hoshi.features.sync.Timestamped(noon, ReadingSession(noon - 366L * 86_400_000, noon, 50, 100.0)),
                "C" to moe.antimony.hoshi.features.sync.Timestamped(noon, null),
            ),
        )
        val merged = mergeComicStatistics(snapshot, comicContributions(book, null, null, archived = false, resetMinutes = 0))
        val today = merged.days.single { it.date == date }
        assertEquals(1300, today.totalCharacters)
        assertEquals(1500.0, today.readingSeconds, 0.001)
        assertEquals(2, today.activeBookCount)
        assertEquals(ComicStatisticsFolders.folder("c1"), today.bookContributions.first { it.title == "Manga" }.folder)
        assertEquals(listOf(2026, 2025), merged.availableYears)
        assertEquals(2, merged.days.size)
    }

    @Test
    fun comicFoldersNeverMatchEpubFolders() {
        assertEquals("c1", ComicStatisticsFolders.comicId(ComicStatisticsFolders.folder("c1")))
        assertNull(ComicStatisticsFolders.comicId("c1"))
        assertNull(ComicStatisticsFolders.comicId("shiori/comic/../x"))
    }
}
