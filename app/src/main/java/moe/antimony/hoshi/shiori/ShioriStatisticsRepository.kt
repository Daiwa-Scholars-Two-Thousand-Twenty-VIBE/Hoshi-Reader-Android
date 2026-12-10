package moe.antimony.hoshi.shiori

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import moe.antimony.hoshi.epub.StatisticsArchiveSummary
import moe.antimony.hoshi.epub.StatisticsDay
import moe.antimony.hoshi.features.comic.ComicRepository
import moe.antimony.hoshi.features.comic.ComicStatisticsBook
import moe.antimony.hoshi.features.comic.ComicStatisticsStore
import moe.antimony.hoshi.features.statistics.AndroidStatisticsRepository
import moe.antimony.hoshi.features.statistics.StatisticsBookContribution
import moe.antimony.hoshi.features.statistics.StatisticsBookRecords
import moe.antimony.hoshi.features.statistics.StatisticsDayAggregate
import moe.antimony.hoshi.features.statistics.StatisticsRepository
import moe.antimony.hoshi.features.statistics.StatisticsSnapshot

/**
 * Hoshi's statistics repository with manga and PDFs added: their reading sessions count in the
 * daily totals, the charts and the per-book list, and open in the per-book view like EPUBs.
 * Bound in place of [AndroidStatisticsRepository] (one line in upstream's HoshiBindingsModule).
 */
@Singleton
internal class ShioriStatisticsRepository @Inject constructor(
    private val upstream: AndroidStatisticsRepository,
    private val comicStatistics: ComicStatisticsStore,
    private val comics: ComicRepository,
) : StatisticsRepository {
    override suspend fun loadSnapshot(): StatisticsSnapshot {
        val snapshot = upstream.loadSnapshot()
        val books = runCatching { comicStatistics.loadAll() }.getOrDefault(emptyList())
        if (books.isEmpty()) return snapshot
        val library = runCatching { comics.loadBooks() }.getOrDefault(emptyList()).associateBy { it.id }
        val resetMinutes = comicStatistics.resetMinutes()
        val contributions = books.flatMap { book ->
            val live = library[book.comicId]
            comicContributions(
                book = book,
                title = live?.title,
                liveCoverPath = live?.let { comics.coverFile(it)?.absolutePath },
                archived = live == null,
                resetMinutes = resetMinutes,
            )
        }
        return mergeComicStatistics(snapshot, contributions)
    }

    override suspend fun loadBookStatistics(folder: String): StatisticsBookRecords? {
        val comicId = ComicStatisticsFolders.comicId(folder) ?: return upstream.loadBookStatistics(folder)
        val book = comicStatistics.loadBook(comicId) ?: return null
        val live = runCatching { comics.getBook(comicId) }.getOrNull()
        return StatisticsBookRecords(
            folder = folder,
            title = live?.title ?: book.title.ifBlank { comicId },
            isArchived = live == null,
            sessions = book.sessions,
        )
    }

    override suspend fun editSession(folder: String, id: String, characters: Int?, readingTime: Double?) {
        val comicId = ComicStatisticsFolders.comicId(folder) ?: return upstream.editSession(folder, id, characters, readingTime)
        comicStatistics.edit(comicId, id, characters, readingTime)
    }

    override suspend fun deleteSessions(folder: String, ids: Collection<String>) {
        val comicId = ComicStatisticsFolders.comicId(folder) ?: return upstream.deleteSessions(folder, ids)
        comicStatistics.delete(comicId, ids)
    }

    override suspend fun loadArchiveSummary(): StatisticsArchiveSummary = upstream.loadArchiveSummary()

    override suspend fun clearArchive() = upstream.clearArchive()
}

/**
 * Statistics "folders" for comics. Upstream folders are single path components (never contain
 * '/'), so this prefix can never name an EPUB.
 */
internal object ComicStatisticsFolders {
    private const val PREFIX = "shiori/comic/"

    fun folder(comicId: String): String = PREFIX + comicId

    fun comicId(folder: String): String? =
        folder.removePrefix(PREFIX).takeIf { folder.startsWith(PREFIX) && ComicStatisticsStore.isValidId(it) }
}

/** One day's contribution per day the comic was read, in the statistics screen's model. */
internal fun comicContributions(
    book: ComicStatisticsBook,
    title: String?,
    liveCoverPath: String?,
    archived: Boolean,
    resetMinutes: Int,
): List<Pair<LocalDate, StatisticsBookContribution>> =
    StatisticsDay.grouped(book.sessions, resetMinutes)
        .filter { it.total.charactersRead > 0 || it.total.readingTime > 0 }
        .map { day ->
            day.date to StatisticsBookContribution(
                bookId = "shiori-comic:${book.comicId}",
                folder = ComicStatisticsFolders.folder(book.comicId),
                isArchived = archived,
                title = (title ?: book.title).ifBlank { book.comicId },
                coverPath = liveCoverPath ?: book.coverPath,
                characters = day.total.charactersRead,
                readingSeconds = day.total.readingTime,
            )
        }

/** Adds comic contributions to upstream's snapshot, recomputing each day's totals. */
internal fun mergeComicStatistics(
    snapshot: StatisticsSnapshot,
    contributions: List<Pair<LocalDate, StatisticsBookContribution>>,
): StatisticsSnapshot {
    if (contributions.isEmpty()) return snapshot
    val byDate = snapshot.days.associateBy { it.date }.mapValues { it.value.bookContributions }.toMutableMap()
    contributions.forEach { (date, contribution) -> byDate[date] = byDate[date].orEmpty() + contribution }
    val days = byDate.toSortedMap().map { (date, all) ->
        StatisticsDayAggregate(
            date = date,
            totalCharacters = all.sumOf { it.characters },
            readingSeconds = all.sumOf { it.readingSeconds },
            activeBookCount = all.size,
            bookContributions = all.sortedBy { it.title.lowercase() },
        )
    }
    return snapshot.copy(days = days, availableYears = days.map { it.date.year }.distinct().sortedDescending())
}
