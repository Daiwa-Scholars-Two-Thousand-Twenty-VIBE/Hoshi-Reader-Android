package moe.antimony.hoshi.features.news

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsIssuePlannerTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val now = Instant.parse("2026-12-20T20:30:00Z") // 05:30 on Mon 21 Dec in Tokyo

    private fun section(id: String, limit: Int = 10) = NhkNewsSection(id, id, "https://example.invalid/$id.xml", limit)

    private fun item(key: String, hoursAgo: Long, title: String = "見出し$key") = NhkNewsItem(
        title = title,
        link = "https://news.web.nhk/newsweb/na/$key",
        key = "https://news.web.nhk/newsweb/na/$key",
        lead = "リード$key",
        publishedAt = now.minus(Duration.ofHours(hoursAgo)),
    )

    private fun record(date: String, id: String = "book-$date") =
        NewsIssueRecord(date = date, bookId = id, folder = "folder-$date", epub = "shiori-nhk-news-$date.epub")

    @Test
    fun issueDayStartsAtFourInTheMorning() {
        assertEquals(LocalDate.of(2026, 12, 20), NewsIssuePlanner.issueDate(Instant.parse("2026-12-20T18:59:59Z"), tokyo))
        assertEquals(LocalDate.of(2026, 12, 21), NewsIssuePlanner.issueDate(Instant.parse("2026-12-20T19:00:00Z"), tokyo))
        assertEquals(LocalDate.of(2026, 12, 21), NewsIssuePlanner.issueDate(now, tokyo))
    }

    @Test
    fun titleAndFileNameNameTheDay() {
        val monday = LocalDate.of(2026, 12, 21)
        assertEquals("NHKニュース 12月21日（月）", NewsIssuePlanner.title(monday))
        assertEquals("NHKニュース 1月3日（日）", NewsIssuePlanner.title(LocalDate.of(2027, 1, 3)))
        assertEquals("shiori-nhk-news-2026-12-21.epub", NewsIssuePlanner.epubFileName(monday))
    }

    @Test
    fun nextDailyFetchIsTheComingHalfPastFive() {
        assertEquals(
            Instant.parse("2026-12-20T20:30:00Z"),
            NewsIssuePlanner.nextDailyFetch(Instant.parse("2026-12-20T12:00:00Z"), tokyo),
        )
        // Exactly at 05:30 the next run is tomorrow's.
        assertEquals(Instant.parse("2026-12-21T20:30:00Z"), NewsIssuePlanner.nextDailyFetch(now, tokyo))
    }

    @Test
    fun deduplicatesAcrossFeedsKeepingTheFirstSectionAndSortsNewestFirst() {
        val economy = section("経済")
        val society = section("社会")
        val shared = item("shared", 2)
        val feeds = listOf(
            economy to listOf(item("e-old", 20), shared, item("e-new", 1)),
            society to listOf(shared.copy(title = "同じ記事"), item("s1", 3)) + (1..20).map { item("s-more$it", 5) },
        )

        val issue = NewsIssuePlanner.selectItems(feeds, now)

        assertEquals(listOf("e-new", "shared", "e-old"), issue[0].items.map { it.key.substringAfterLast('/') })
        assertTrue(issue[1].items.none { it.key.endsWith("shared") })
        assertEquals(1, issue.flatMap { it.items }.count { it.key.endsWith("shared") })
    }

    @Test
    fun skipsVideoDigestsAndStoriesOutsideTheWindow() {
        val feed = listOf(
            section("社会") to listOf(item("video", 1, title = "【動画】Pickup NEWS（12月20日）"), item("recent", 30), item("old", 40)) +
                (1..25).map { item("x$it", 10) },
        )

        val keys = NewsIssuePlanner.selectItems(feed, now).single().items.map { it.key.substringAfterLast('/') }

        assertTrue("recent" in keys)
        assertTrue("video" !in keys)
        assertTrue("old" !in keys)
    }

    @Test
    fun looksBackUpToThreeDaysWhenTheLastDayAndAHalfIsQuiet() {
        val feed = listOf(section("経済") to listOf(item("a", 2), item("b", 50), item("c", 80)))

        val keys = NewsIssuePlanner.selectItems(feed, now).single().items.map { it.key.substringAfterLast('/') }

        assertEquals(listOf("a", "b"), keys)
    }

    @Test
    fun topsUpAQuietSectionWithOlderStoriesButGivesSpareRoomToRecentOnes() {
        val feeds = listOf(
            section("経済", limit = 3) to listOf(item("e-recent", 5), item("e-older1", 40), item("e-older2", 50), item("e-older3", 60)),
            section("社会", limit = 3) to (1..30).map { item("s$it", it.toLong()) },
        )

        val issue = NewsIssuePlanner.selectItems(feeds, now)

        assertEquals(listOf("e-recent", "e-older1", "e-older2"), issue[0].items.map { it.key.substringAfterLast('/') })
        assertEquals(30, issue[1].items.size)
    }

    @Test
    fun aVeryQuietDayAlsoUsesOlderStoriesForSpareRoom() {
        val feeds = listOf(
            section("経済", limit = 1) to listOf(item("e1", 5), item("e2", 50)),
            section("社会", limit = 1) to listOf(item("s1", 5)),
        )

        val issue = NewsIssuePlanner.selectItems(feeds, now)

        assertEquals(listOf("e1", "e2"), issue[0].items.map { it.key.substringAfterLast('/') })
        assertEquals(listOf("s1"), issue[1].items.map { it.key.substringAfterLast('/') })
    }

    @Test
    fun capsTheIssueAndGivesSpareRoomToTheNewestLeftoversInSectionOrder() {
        val economy = section("経済", limit = 3)
        val society = section("社会", limit = 3)
        val science = section("科学", limit = 3)
        val feeds = listOf(
            economy to (1..10).map { item("e$it", it.toLong()) },
            society to (1..10).map { item("s$it", it.toLong()) },
            science to listOf(item("c1", 1)),
        )

        val issue = NewsIssuePlanner.selectItems(feeds, now, maxItems = 10)

        assertEquals(10, issue.sumOf { it.items.size })
        // Limits first (3 + 3 + 1), then the 3 spare places go to 経済, the first section.
        assertEquals(listOf("e1", "e2", "e3", "e4", "e5", "e6"), issue[0].items.map { it.key.substringAfterLast('/') })
        assertEquals(listOf("s1", "s2", "s3"), issue[1].items.map { it.key.substringAfterLast('/') })
        assertEquals(listOf("c1"), issue[2].items.map { it.key.substringAfterLast('/') })
    }

    @Test
    fun defaultSectionsFitTheFortyStoryCap() {
        assertEquals(NewsIssuePlanner.MAX_ITEMS, NhkNewsFeeds.sections.sumOf { it.limit })
        assertEquals("経済", NhkNewsFeeds.sections.first().label)
        assertTrue(NhkNewsFeeds.sections.none { it.url.contains("cat7") || it.url.contains("www3.nhk.or.jp") })
        val issue = NewsIssuePlanner.selectItems(
            NhkNewsFeeds.sections.map { section -> section to (1..30).map { item("${section.id}-$it", 1) } },
            now,
        )
        assertEquals(40, issue.sumOf { it.items.size })
    }

    @Test
    fun emptyFeedsMakeNoSections() {
        assertEquals(emptyList<NewsIssueSection>(), NewsIssuePlanner.selectItems(listOf(section("経済") to emptyList()), now))
    }

    @Test
    fun fetchIsNeededOnlyWhenTodaysIssueIsMissing() {
        val today = LocalDate.of(2026, 12, 21)
        val issues = listOf(record("2026-12-20"), record("2026-12-21"))
        fun decide(
            trigger: NewsTrigger,
            enabled: Boolean = true,
            records: List<NewsIssueRecord> = issues,
            present: Set<String> = records.map { it.bookId }.toSet(),
            failedAt: Instant? = null,
        ) = NewsIssuePlanner.decide(trigger, enabled, today, records, present, failedAt, now)

        assertEquals(NewsFetchDecision.Skip(NewsSkipReason.Disabled), decide(NewsTrigger.Manual, enabled = false))
        for (trigger in NewsTrigger.entries) {
            assertEquals(NewsFetchDecision.Skip(NewsSkipReason.AlreadyHaveToday), decide(trigger))
        }
        val yesterdayOnly = issues.take(1)
        assertEquals(NewsFetchDecision.Fetch, decide(NewsTrigger.Scheduled, records = yesterdayOnly))
        assertEquals(NewsFetchDecision.Fetch, decide(NewsTrigger.AppOpen, records = yesterdayOnly))
        // Deleted by the reader: only the manual action brings it back.
        assertEquals(NewsFetchDecision.Skip(NewsSkipReason.RemovedToday), decide(NewsTrigger.AppOpen, present = setOf("book-2026-12-20")))
        assertEquals(NewsFetchDecision.Fetch, decide(NewsTrigger.Manual, present = setOf("book-2026-12-20")))
        // Opening the app right after a failed automatic fetch waits a little.
        assertEquals(
            NewsFetchDecision.Skip(NewsSkipReason.RecentlyFailed),
            decide(NewsTrigger.AppOpen, records = yesterdayOnly, failedAt = now.minus(Duration.ofMinutes(5))),
        )
        assertEquals(NewsFetchDecision.Fetch, decide(NewsTrigger.AppOpen, records = yesterdayOnly, failedAt = now.minus(Duration.ofHours(1))))
        assertEquals(NewsFetchDecision.Fetch, decide(NewsTrigger.Scheduled, records = yesterdayOnly, failedAt = now.minus(Duration.ofMinutes(5))))
    }

    @Test
    fun retentionKeepsTheThreeNewestIssues() {
        val records = listOf(record("2026-12-19"), record("2026-12-21"), record("2026-12-17"), record("2026-12-20"), record("2026-12-18"))

        val plan = NewsIssuePlanner.retention(records)

        assertEquals(listOf("2026-12-21", "2026-12-20", "2026-12-19"), plan.keep.map { it.date })
        assertEquals(listOf("2026-12-18", "2026-12-17"), plan.remove.map { it.date })
        assertEquals(emptyList<NewsIssueRecord>(), NewsIssuePlanner.retention(records.take(3)).remove)
    }
}
