package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicShelfTest {
    private fun item(id: String, title: String, lastAccess: Long) = ComicShelfItem(
        id = id, title = title, coverPath = null, coverCacheKey = null, progress = 0.0,
        lastAccess = lastAccess, hasMokuro = false,
    )

    private val shelf = listOf(
        item("a", "Yotsuba 10", lastAccess = 100),
        item("b", "Yotsuba 2", lastAccess = 300),
        item("c", "Frieren 1", lastAccess = 200),
    )

    @Test
    fun recentFirstLikeTheEpubShelves() {
        assertEquals(listOf("b", "c", "a"), comicShelfItems(shelf, "", sortByTitle = false, reversed = false).map { it.id })
        assertEquals(listOf("a", "c", "b"), comicShelfItems(shelf, "", sortByTitle = false, reversed = true).map { it.id })
    }

    @Test
    fun titleSortIsNatural() {
        // "Yotsuba 2" before "Yotsuba 10".
        assertEquals(listOf("c", "b", "a"), comicShelfItems(shelf, "", sortByTitle = true, reversed = false).map { it.id })
    }

    @Test
    fun bookshelfSearchFiltersComicsByTitle() {
        assertEquals(listOf("b", "a"), comicShelfItems(shelf, "  yotsuba ", sortByTitle = false, reversed = false).map { it.id })
        assertTrue(comicShelfItems(shelf, "Dune", sortByTitle = false, reversed = false).isEmpty())
    }

    @Test
    fun lastPageCountsAsFinished() {
        assertEquals(0.0, shelfProgress(currentPage = 0, pageCount = 0), 0.0)
        assertEquals(1.0, shelfProgress(currentPage = 0, pageCount = 1), 0.0)
        assertEquals(0.5, shelfProgress(currentPage = 9, pageCount = 20), 1e-9)
        assertEquals(1.0, shelfProgress(currentPage = 19, pageCount = 20), 0.0)
    }

    @Test
    fun importPicksSplitBetweenComicAndEpubLibraries() {
        val picks = listOf("novel.epub", "vol1.cbz", "Vol1.mokuro", "scan.PDF", "page01.jpg", "notes.txt", "box.zip", null)
        val (comics, others) = ComicImportRouting.split(picks) { it }
        assertEquals(listOf("vol1.cbz", "Vol1.mokuro", "scan.PDF", "page01.jpg", "box.zip"), comics)
        assertEquals(listOf("novel.epub", "notes.txt", null), others)
        assertFalse(ComicImportRouting.isComicFile("folder/book.epub"))
        assertTrue(ComicImportRouting.isComicFile("content/primary:Manga/v1.cbz"))
    }

    @Test
    fun folderRouting() {
        assertEquals(ComicFolderRoute(importComics = true, importEpubs = false), ComicImportRouting.folderPlan(hasComics = true, hasEpubs = false))
        assertEquals(ComicFolderRoute(importComics = true, importEpubs = true), ComicImportRouting.folderPlan(hasComics = true, hasEpubs = true))
        // Nothing for either library: upstream's importer still runs and reports "no EPUB files".
        assertEquals(ComicFolderRoute(importComics = false, importEpubs = true), ComicImportRouting.folderPlan(hasComics = false, hasEpubs = false))
    }
}
