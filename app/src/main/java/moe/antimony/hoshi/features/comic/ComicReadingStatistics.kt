package moe.antimony.hoshi.features.comic

import moe.antimony.hoshi.epub.ReadingSessions
import moe.antimony.hoshi.epub.isReaderMatchableCodePoint
import moe.antimony.hoshi.features.reader.ReaderStatisticsClock
import moe.antimony.hoshi.features.reader.ReaderStatisticsTracker
import moe.antimony.hoshi.features.reader.SystemReaderStatisticsClock

/**
 * Reading time and characters for the comic reader, on top of upstream's
 * [ReaderStatisticsTracker] so sessions, day rollover and saving work exactly as for EPUBs.
 *
 * Characters: each Mokuro text box counts once per reading session, when its page is first
 * shown (revisiting a page or flipping back and forth adds nothing). Pages without Mokuro text
 * add time only. Characters are counted the way Hoshi counts EPUB text (letters, kana, kanji and
 * digits; no punctuation or spaces).
 *
 * Time: counted while the reader is open and in front. After [idleLimitMs] without a page turn
 * or lookup the clock stops (up to the limit is kept), and restarts at the next activity.
 */
internal class ComicReadingAccountant(
    initialSessions: ReadingSessions,
    resetMinutes: Int,
    private val clock: ReaderStatisticsClock = SystemReaderStatisticsClock,
    private val idleLimitMs: Long = DEFAULT_IDLE_LIMIT_MS,
    onRolloverSessions: (ReadingSessions) -> Unit = {},
) {
    private val tracker = ReaderStatisticsTracker(initialSessions, resetMinutes, clock, onRolloverSessions)
    private val countedBoxes = HashSet<String>()
    private var lastActivityMillis = clock.currentTimeMillis()
    private var foreground = false
    private var idle = false

    /** Characters counted in this reading session so far. */
    var charactersRead: Int = 0
        private set

    val isTracking: Boolean get() = foreground && !idle

    /** The reader is open and in front (opened, or back from the background). */
    fun resume() {
        foreground = true
        idle = false
        lastActivityMillis = clock.currentTimeMillis()
        tracker.start(charactersRead)
    }

    /** The reader went to the background or closed. */
    fun pause() {
        if (isTracking) tracker.pause(charactersRead)
        foreground = false
    }

    /** Pages now on screen, each with its Mokuro page (null when it has none). */
    fun pagesShown(pages: List<Pair<Int, MokuroPage?>>) {
        activity()
        for ((pageIndex, mokuro) in pages) {
            mokuro?.blocks?.forEachIndexed { blockIndex, block ->
                if (countedBoxes.add("$pageIndex:$blockIndex")) charactersRead += countReadingCharacters(block.text)
            }
        }
        if (isTracking) tracker.update(charactersRead)
    }

    /** A lookup, OCR or other interaction: the reader is still reading. */
    fun activity() {
        if (!foreground) return
        checkIdle()
        if (idle) {
            idle = false
            tracker.start(charactersRead)
        }
        lastActivityMillis = clock.currentTimeMillis()
    }

    /** Called now and then while the reader is open; stops the clock after [idleLimitMs]. */
    fun checkIdle() {
        if (!isTracking) return
        if (clock.currentTimeMillis() - lastActivityMillis >= idleLimitMs) {
            tracker.pause(charactersRead)
            idle = true
        } else {
            tracker.update(charactersRead)
        }
    }

    /** Sessions with new activity since the last [applySavedSessions], or null when none. */
    fun sessionsToSave(): ReadingSessions? {
        if (isTracking) tracker.update(charactersRead)
        return tracker.statisticsForPersistenceOrNull()
    }

    fun applySavedSessions(sessions: ReadingSessions) = tracker.applySessions(sessions)

    internal val trackerState get() = tracker.state

    companion object {
        const val DEFAULT_IDLE_LIMIT_MS = 5 * 60_000L

        /** Characters as Hoshi counts them in EPUB text: letters, kana, kanji, digits. */
        fun countReadingCharacters(text: String): Int =
            text.codePoints().filter { it.isReaderMatchableCodePoint() }.count().toInt()
    }
}
