package moe.antimony.hoshi.features.comic

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.importing.ImportFileType
import moe.antimony.hoshi.importing.SafImportDirectoryScanner

/** A manga or PDF as the bookshelf shows it. */
internal data class ComicShelfItem(
    val id: String,
    val title: String,
    val coverPath: String?,
    val coverCacheKey: String?,
    val progress: Double,
    val lastAccess: Long,
    val hasMokuro: Boolean,
)

internal fun ComicBookEntry.toShelfItem(cover: File?): ComicShelfItem = ComicShelfItem(
    id = id,
    title = title,
    coverPath = cover?.absolutePath,
    coverCacheKey = cover?.let { "${it.absolutePath}:${it.lastModified()}:${it.length()}" },
    progress = shelfProgress(currentPage, pageCount),
    lastAccess = lastAccess,
    hasMokuro = hasMokuro,
)

/** Progress as the bookshelf shows it: the last page counts as finished (1.0). */
internal fun shelfProgress(currentPage: Int, pageCount: Int): Double = when {
    pageCount <= 0 -> 0.0
    pageCount == 1 -> if (currentPage >= 0) 1.0 else 0.0
    else -> ((currentPage + 1).toDouble() / pageCount.toDouble()).coerceIn(0.0, 1.0)
}

/**
 * The comic shelf next to the EPUB shelves: filtered by the bookshelf search, ordered like the
 * EPUBs (recent first, or by title), and reversed when the bookshelf's sort is reversed.
 */
internal fun comicShelfItems(
    items: List<ComicShelfItem>,
    searchTerm: String,
    sortByTitle: Boolean,
    reversed: Boolean,
): List<ComicShelfItem> {
    val term = searchTerm.trim()
    val matching = if (term.isEmpty()) items else items.filter { it.title.contains(term, ignoreCase = true) }
    val ordered = if (sortByTitle) {
        matching.sortedWith(compareBy(NaturalSortComparator) { it.title })
    } else {
        matching.sortedByDescending { it.lastAccess }
    }
    return if (reversed) ordered.asReversed() else ordered
}

@HiltViewModel
internal class ComicShelfViewModel @Inject constructor(
    private val repository: ComicRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    val items: StateFlow<List<ComicShelfItem>> = repository.books
        .map { books -> books.map { it.toShelfItem(repository.coverFile(it)) } }
        .flowOn(io)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        viewModelScope.launch { runCatching { repository.loadBooks() } }
    }

    fun clearError() {
        _error.value = null
    }

    fun importFiles(contentResolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return
        runBusy { repository.importFilesBatch(contentResolver, uris) }
    }

    /**
     * Imports the comics in a picked folder and calls [importEpubs] when the EPUB importer should
     * run too (see [ComicImportRouting.folderPlan]).
     */
    fun importFolder(contentResolver: ContentResolver, treeUri: Uri, importEpubs: () -> Unit) {
        runBusy {
            val route = withContext(io) {
                val hasComics = runCatching {
                    val tree = SafComicFolderTree(contentResolver, treeUri)
                    ComicFolderImportPlanner(tree).plan(tree.rootDocumentUri(), tree.rootDisplayName()).isNotEmpty()
                }.getOrDefault(false)
                val hasEpubs = !hasComics || runCatching {
                    SafImportDirectoryScanner(contentResolver).scan(treeUri, ImportFileType.Epub).isNotEmpty()
                }.getOrDefault(true)
                ComicImportRouting.folderPlan(hasComics, hasEpubs)
            }
            if (route.importEpubs) importEpubs()
            if (route.importComics) repository.importFolderFromTreeUri(contentResolver, treeUri)
        }
    }

    fun attachMokuro(comicId: String, contentResolver: ContentResolver, uri: Uri) {
        runBusy { repository.attachMokuro(comicId, contentResolver, uri) }
    }

    fun delete(comicId: String) {
        viewModelScope.launch {
            runCatching { repository.deleteBook(comicId) }
                .onFailure { _error.value = it.message ?: "Failed to delete book." }
        }
    }

    private fun runBusy(block: suspend () -> Unit) {
        viewModelScope.launch {
            _busy.value = true
            _error.value = null
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _error.value = error.message ?: "Import failed."
            } finally {
                _busy.value = false
            }
        }
    }
}
