package moe.antimony.hoshi.features.comic

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.antimony.hoshi.R
import moe.antimony.hoshi.epub.BookSortOption
import moe.antimony.hoshi.features.bookshelf.BookActionItem
import moe.antimony.hoshi.features.bookshelf.BookCoverCard
import moe.antimony.hoshi.features.bookshelf.BookCoverSource
import moe.antimony.hoshi.features.bookshelf.BookImportItem
import moe.antimony.hoshi.features.bookshelf.BookshelfCoverMode
import moe.antimony.hoshi.features.bookshelf.BookshelfSectionHeader
import moe.antimony.hoshi.features.bookshelf.MainShellLayoutSpec
import moe.antimony.hoshi.features.bookshelf.bookshelfProgressText
import moe.antimony.hoshi.ui.HoshiAlertDialog
import moe.antimony.hoshi.ui.HoshiBlockingProgressOverlay
import moe.antimony.hoshi.ui.HoshiMenuGroup
import moe.antimony.hoshi.ui.HoshiMenuPopup
import moe.antimony.hoshi.ui.theme.LocalHoshiEInkMode
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

/**
 * Manga and PDFs on Hoshi's main bookshelf. Upstream's bookshelf creates this once
 * ([rememberComicShelfState]), routes imports through it and draws [comicShelfSection]; everything
 * else (menus, dialogs, import progress) lives here.
 */
@Stable
internal class ComicShelfState(
    private val viewModel: ComicShelfViewModel,
    private val contentResolver: ContentResolver,
    val onOpenComic: (String) -> Unit,
) {
    var items by mutableStateOf<List<ComicShelfItem>>(emptyList())
        internal set
    var expanded by mutableStateOf(true)
        private set
    var menuTargetId by mutableStateOf<String?>(null)
    var deleteCandidate by mutableStateOf<ComicShelfItem?>(null)
    internal var requestMokuroFor: (String) -> Unit = {}

    val isEmpty: Boolean get() = items.isEmpty()

    fun toggleExpanded() {
        expanded = !expanded
    }

    /** Sends comic picks to the comic importer and returns the rest for upstream's EPUB importer. */
    fun routeImports(imports: List<BookImportItem>): List<BookImportItem> {
        val (comics, others) = ComicImportRouting.split(imports) { it.displayName ?: it.uri.lastPathSegment }
        viewModel.importFiles(contentResolver, comics.map { it.uri })
        return others
    }

    /** Imports a picked folder's comics; [importEpubs] runs upstream's EPUB folder import when needed. */
    fun routeFolder(treeUri: Uri, importEpubs: () -> Unit) {
        viewModel.importFolder(contentResolver, treeUri, importEpubs)
    }

    fun attachMokuro(id: String) {
        menuTargetId = null
        requestMokuroFor(id)
    }

    fun confirmDelete(item: ComicShelfItem) {
        menuTargetId = null
        deleteCandidate = item
    }

    fun delete(item: ComicShelfItem) {
        deleteCandidate = null
        viewModel.delete(item.id)
    }
}

/** Creates the shelf state and draws its dialogs (delete, errors, import progress). */
@Composable
internal fun rememberComicShelfState(onOpenComic: (String) -> Unit): ComicShelfState {
    val viewModel: ComicShelfViewModel = hiltViewModel()
    val context = LocalContext.current
    val state = remember(viewModel, onOpenComic) { ComicShelfState(viewModel, context.contentResolver, onOpenComic) }
    val items by viewModel.items.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    state.items = items

    var mokuroTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    val mokuroLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = mokuroTargetId
        mokuroTargetId = null
        if (uri != null && target != null) viewModel.attachMokuro(target, context.contentResolver, uri)
    }
    state.requestMokuroFor = { id ->
        mokuroTargetId = id
        mokuroLauncher.launch(arrayOf("*/*"))
    }

    state.deleteCandidate?.let { item ->
        HoshiAlertDialog(
            onDismissRequest = { state.deleteCandidate = null },
            title = { Text(stringResource(R.string.comic_delete_title)) },
            text = { Text(stringResource(R.string.comic_delete_confirm, item.title)) },
            confirmButton = {
                TextButton(onClick = { state.delete(item) }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { state.deleteCandidate = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    error?.let { message ->
        HoshiAlertDialog(
            onDismissRequest = viewModel::clearError,
            title = { Text(stringResource(R.string.comic_import_failed)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = viewModel::clearError) { Text(stringResource(R.string.action_ok)) } },
        )
    }
    if (busy) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
            ),
        ) {
            HoshiBlockingProgressOverlay(
                message = stringResource(R.string.comic_importing),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    return state
}

internal const val ComicShelfKey = "shiori-comics"

/**
 * The "Manga & PDFs" shelf in upstream's bookshelf grid. [itemSpan] is the span of one book
 * cell; [enabled] is false while upstream blocks the shelf (imports, selection).
 */
internal fun LazyGridScope.comicShelfSection(
    state: ComicShelfState,
    layoutSpec: MainShellLayoutSpec,
    coverMode: BookshelfCoverMode,
    listLayout: Boolean,
    itemSpan: Int,
    searchTerm: String,
    sortOption: BookSortOption,
    reversed: Boolean,
    enabled: Boolean,
) {
    val shown = comicShelfItems(state.items, searchTerm, sortOption == BookSortOption.Title, reversed)
    if (shown.isEmpty()) return
    val searching = searchTerm.isNotBlank()
    val expanded = searching || state.expanded
    item(key = "header:$ComicShelfKey", contentType = "sectionHeader", span = { GridItemSpan(maxLineSpan) }) {
        BookshelfSectionHeader(
            title = stringResource(R.string.comic_library_title),
            count = shown.size,
            layoutSpec = layoutSpec,
            showChevron = !searching,
            isExpanded = expanded,
            modifier = if (searching) Modifier else Modifier.clickable(enabled = enabled) { state.toggleExpanded() },
        )
    }
    if (!expanded) return
    items(shown, key = { "$ComicShelfKey:${it.id}" }, span = { GridItemSpan(itemSpan) }, contentType = { "comic" }) { item ->
        ComicShelfCell(
            item = item,
            coverMode = coverMode,
            listLayout = listLayout,
            enabled = enabled,
            menuExpanded = state.menuTargetId == item.id,
            onOpen = { state.onOpenComic(item.id) },
            onShowMenu = { state.menuTargetId = item.id },
            onDismissMenu = { state.menuTargetId = null },
            onAttachMokuro = { state.attachMokuro(item.id) },
            onDelete = { state.confirmDelete(item) },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComicShelfCell(
    item: ComicShelfItem,
    coverMode: BookshelfCoverMode,
    listLayout: Boolean,
    enabled: Boolean,
    menuExpanded: Boolean,
    onOpen: () -> Unit,
    onShowMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onAttachMokuro: () -> Unit,
    onDelete: () -> Unit,
) {
    val cover = item.coverPath?.let { path -> BookCoverSource(path, item.coverCacheKey ?: path) }
    val modifier = Modifier
        .alpha(if (enabled) 1f else 0.5f)
        .combinedClickable(enabled = enabled, onClick = onOpen, onLongClick = onShowMenu)
    Box {
        if (listLayout) {
            Column(modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.width(44.dp)) {
                        BookCoverCard(item.id, item.title, null, cover, coverMode, neutralFallback = true)
                    }
                    ComicShelfTitle(item.title, Modifier.weight(1f).padding(vertical = 2.dp))
                    Text(
                        text = bookshelfProgressText(item.progress, wholePercent = true),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hoshiSurfaces.muted,
                        maxLines = 1,
                    )
                }
                HorizontalDivider(Modifier.padding(start = 56.dp), color = hoshiSurfaces.divider)
            }
        } else {
            Column(modifier) {
                BookCoverCard(item.id, item.title, null, cover, coverMode, neutralFallback = true)
                Spacer(Modifier.height(4.dp))
                ComicProgressPill(item.progress)
                Spacer(Modifier.height(4.dp))
                ComicShelfTitle(item.title)
            }
        }
        HoshiMenuPopup(expanded = menuExpanded, onDismissRequest = onDismissMenu) {
            HoshiMenuGroup(index = 0, count = 2) {
                BookActionItem(R.string.comic_attach_mokuro, Icons.Rounded.Subtitles, onClick = onAttachMokuro)
            }
            HoshiMenuGroup(index = 1, count = 2) {
                BookActionItem(
                    R.string.action_delete,
                    Icons.Rounded.Delete,
                    contentColor = MaterialTheme.colorScheme.error,
                    onClick = onDelete,
                )
            }
        }
    }
}

@Composable
private fun ComicShelfTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Same look as the EPUB cells' progress pill (private in upstream's BookshelfView). */
@Composable
private fun ComicProgressPill(progress: Double) {
    val clamped = progress.coerceIn(0.0, 1.0).toFloat()
    val eInk = LocalHoshiEInkMode.current
    val colors = MaterialTheme.colorScheme
    val track = if (eInk) hoshiSurfaces.group else hoshiSurfaces.nested
    val fill = if (eInk) colors.onSurface else colors.primary
    val border = if (eInk) colors.outline else Color.Transparent
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .height(5.dp)
                .weight(1f)
                .clip(RoundedCornerShape(100))
                .background(track)
                .border(BorderStroke(1.dp, border), RoundedCornerShape(100)),
        ) {
            if (clamped > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(clamped)
                        .height(5.dp)
                        .clip(RoundedCornerShape(100))
                        .background(fill),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = bookshelfProgressText(progress),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
        )
    }
}
