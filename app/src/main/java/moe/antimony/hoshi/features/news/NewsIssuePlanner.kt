package moe.antimony.hoshi.features.news

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The pure rules behind a daily issue: which day it is, what goes in, whether to fetch, what to remove. */
internal object NewsIssuePlanner {
    /** Before this time the previous day's issue still counts as today's, so a late-night start does not use up the day. */
    val issueDayStartsAt: LocalTime = LocalTime.of(4, 0)

    /** When the daily background fetch aims to run, so the issue is on the device before a morning commute. */
    val dailyFetchTime: LocalTime = LocalTime.of(5, 30)

    /** Daily issues kept on the device. Older ones this feature made are deleted after a successful fetch. */
    const val KEPT_ISSUES = 3

    const val MAX_ITEMS = 40

    /** Stories from this far back make the issue. */
    val window: Duration = Duration.ofHours(36)

    /**
     * A section with fewer recent stories than its limit (weekends, holidays) is topped up with
     * stories up to this old, so 経済 stays full on a Monday morning.
     */
    val extendedWindow: Duration = Duration.ofHours(72)

    /** Below this many stories, spare room also takes older stories from any section. */
    const val MIN_ITEMS = 20

    /** An old issue opened this recently is kept for now, since it may be open in the reader. */
    val recentlyOpenedGrace: Duration = Duration.ofHours(12)

    /** A failed automatic fetch waits this long before opening the app tries again. */
    val autoRetryInterval: Duration = Duration.ofMinutes(30)

    private const val VIDEO_PREFIX = "【動画】"

    fun issueDate(now: Instant, zone: ZoneId): LocalDate {
        val local = now.atZone(zone)
        return if (local.toLocalTime() < issueDayStartsAt) local.toLocalDate().minusDays(1) else local.toLocalDate()
    }

    /** "NHKニュース 12月21日（月）" */
    fun title(date: LocalDate): String =
        "NHKニュース ${date.monthValue}月${date.dayOfMonth}日（${weekday(date)}）"

    /** File name of the packed EPUB. It also marks a library book as one this feature made. */
    fun epubFileName(date: LocalDate): String = "shiori-nhk-news-$date.epub"

    fun weekday(date: LocalDate): String = "月火水木金土日"[date.dayOfWeek.value - 1].toString()

    /** Delay from [now] to the next [dailyFetchTime] (always in the future, at most one day away). */
    fun nextDailyFetch(now: Instant, zone: ZoneId): Instant {
        val local = now.atZone(zone)
        var next = ZonedDateTime.of(local.toLocalDate(), dailyFetchTime, zone)
        if (!next.toInstant().isAfter(now)) next = ZonedDateTime.of(local.toLocalDate().plusDays(1), dailyFetchTime, zone)
        return next.toInstant()
    }

    /**
     * Picks the issue's stories from the feeds, in section order. A story in several feeds stays in
     * the first section that has it. Within a section the newest comes first. Each section takes up
     * to its own limit, from the last [window] and, if that is not enough, from the last
     * [extendedWindow]. Spare room then goes to more recent stories in section order, and to older
     * ones only when the issue would otherwise have fewer than [MIN_ITEMS].
     */
    fun selectItems(
        feeds: List<Pair<NhkNewsSection, List<NhkNewsItem>>>,
        now: Instant,
        maxItems: Int = MAX_ITEMS,
    ): List<NewsIssueSection> {
        val recentSince = now.minus(window)
        val candidates = candidates(feeds, now)
        val taken = candidates.map { (section, items) -> items.take(section.limit).toMutableList() }
        var room = maxItems - taken.sumOf { it.size }
        if (room < 0) {
            // Limits add up to more than the cap: trim from the end of the issue.
            for (index in taken.indices.reversed()) {
                while (room < 0 && taken[index].isNotEmpty()) {
                    taken[index].removeAt(taken[index].lastIndex)
                    room++
                }
            }
        }
        fun fill(accept: (NhkNewsItem) -> Boolean) {
            for ((index, entry) in candidates.withIndex()) {
                if (room <= 0) return
                val extra = entry.second.filter { it !in taken[index] && accept(it) }.take(room)
                taken[index] += extra
                room -= extra.size
            }
        }
        fill { it.publishedAt.isAfter(recentSince) }
        if (taken.sumOf { it.size } < MIN_ITEMS) fill { true }
        return candidates.mapIndexedNotNull { index, (section, _) ->
            taken[index].sortedByDescending { it.publishedAt }.takeIf { it.isNotEmpty() }?.let { NewsIssueSection(section, it) }
        }
    }

    /** Per section, newest first: stories from the last [extendedWindow], without video digests or repeats. */
    private fun candidates(
        feeds: List<Pair<NhkNewsSection, List<NhkNewsItem>>>,
        now: Instant,
    ): List<Pair<NhkNewsSection, List<NhkNewsItem>>> {
        val since = now.minus(extendedWindow)
        val latest = now.plus(Duration.ofHours(1))
        val seen = HashSet<String>()
        return feeds.map { (section, items) ->
            section to items
                .filter { !it.title.startsWith(VIDEO_PREFIX) && it.publishedAt.isAfter(since) && !it.publishedAt.isAfter(latest) }
                .sortedByDescending { it.publishedAt }
                .filter { item ->
                    val fresh = item.key !in seen && item.link !in seen
                    if (fresh) {
                        seen += item.key
                        seen += item.link
                    }
                    fresh
                }
        }
    }

    /**
     * Whether to fetch now. Automatic triggers fetch only when today's issue was never made; if the
     * reader deleted today's issue, only the manual action brings it back.
     */
    fun decide(
        trigger: NewsTrigger,
        enabled: Boolean,
        today: LocalDate,
        issues: List<NewsIssueRecord>,
        presentBookIds: Set<String>,
        lastFailedAutoAttemptAt: Instant?,
        now: Instant,
    ): NewsFetchDecision {
        if (!enabled) return NewsFetchDecision.Skip(NewsSkipReason.Disabled)
        val todays = issues.firstOrNull { it.date == today.toString() }
        if (todays != null && todays.bookId in presentBookIds) return NewsFetchDecision.Skip(NewsSkipReason.AlreadyHaveToday)
        if (trigger == NewsTrigger.Manual) return NewsFetchDecision.Fetch
        if (todays != null) return NewsFetchDecision.Skip(NewsSkipReason.RemovedToday)
        if (trigger == NewsTrigger.AppOpen && lastFailedAutoAttemptAt != null &&
            Duration.between(lastFailedAutoAttemptAt, now) < autoRetryInterval
        ) {
            return NewsFetchDecision.Skip(NewsSkipReason.RecentlyFailed)
        }
        return NewsFetchDecision.Fetch
    }

    /**
     * After today's issue is saved: the [KEPT_ISSUES] newest issues stay, older ones are deleted.
     * Only records in the ledger are considered, so books this feature did not make are never touched.
     */
    fun retention(issues: List<NewsIssueRecord>, kept: Int = KEPT_ISSUES): NewsRetention {
        val newestFirst = issues.sortedByDescending { it.date }
        return NewsRetention(keep = newestFirst.take(kept), remove = newestFirst.drop(kept))
    }
}

internal data class NewsIssueSection(val section: NhkNewsSection, val items: List<NhkNewsItem>)

internal enum class NewsTrigger { Scheduled, AppOpen, Manual }

internal sealed interface NewsFetchDecision {
    data object Fetch : NewsFetchDecision
    data class Skip(val reason: NewsSkipReason) : NewsFetchDecision
}

internal enum class NewsSkipReason { Disabled, AlreadyHaveToday, RemovedToday, RecentlyFailed }

internal data class NewsRetention(val keep: List<NewsIssueRecord>, val remove: List<NewsIssueRecord>)
