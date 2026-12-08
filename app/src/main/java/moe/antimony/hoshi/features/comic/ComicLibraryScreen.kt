package moe.antimony.hoshi.features.comic

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.rememberAsyncImagePainter
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderSheetErrorMessage
import moe.antimony.hoshi.features.reader.ReaderSheetTheme
import moe.antimony.hoshi.features.settings.StaticSettingsDetailScaffold
import moe.antimony.hoshi.ui.HoshiAlertDialog
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.HoshiOutlinedButton
import moe.antimony.hoshi.ui.theme.hoshiContainerBorder
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

@Composable
internal fun ComicLibraryScreen(
    onOpenComic: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ComicViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val books by viewModel.books.collectAsStateWithLifecycle()
    val busy by viewModel.libraryBusy.collectAsStateWithLifecycle()
    val error by viewModel.libraryError.collectAsStateWithLifecycle()
    var mokuroTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteCandidate by remember { mutableStateOf<ComicBookEntry?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshLibrary()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importFiles(context.contentResolver, uris)
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            viewModel.importFolder(context.contentResolver, uri)
        }
    }

    val mokuroLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val targetId = mokuroTargetId
        mokuroTargetId = null
        if (uri != null && targetId != null) {
            viewModel.attachMokuro(targetId, context.contentResolver, uri)
        }
    }

    ReaderSheetTheme {
        StaticSettingsDetailScaffold(
            title = stringResource(R.string.comic_library_title),
            onClose = onClose,
            modifier = modifier,
            actions = {
                IconButton(
                    onClick = { folderLauncher.launch(null) },
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = stringResource(R.string.comic_import_folder_action),
                    )
                }
                IconButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.comic_import_action),
                    )
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                error?.let { err ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ReaderSheetErrorMessage(err)
                    }
                }
                if (books.isEmpty() && !busy) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = hoshiSurfaces.muted,
                            )
                            Text(
                                text = stringResource(R.string.comic_library_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.comic_library_empty_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = hoshiSurfaces.muted,
                            )
                            Spacer(Modifier.height(4.dp))
                            HoshiButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.comic_import_action))
                            }
                            HoshiOutlinedButton(onClick = { folderLauncher.launch(null) }) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.comic_import_folder_action))
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(books, key = { it.id }) { entry ->
                            ComicBookRow(
                                entry = entry,
                                coverFile = viewModel.coverFile(entry),
                                onOpen = { onOpenComic(entry.id) },
                                onAttachMokuro = {
                                    mokuroTargetId = entry.id
                                    mokuroLauncher.launch(arrayOf("*/*"))
                                },
                                onDelete = { deleteCandidate = entry },
                            )
                        }
                    }
                }
            }
        }
    }

    deleteCandidate?.let { entry ->
        HoshiAlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.comic_delete_title)) },
            text = { Text(stringResource(R.string.comic_delete_confirm, entry.title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteBook(entry.id)
                        deleteCandidate = null
                    },
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ComicBookRow(
    entry: ComicBookEntry,
    coverFile: java.io.File?,
    onOpen: () -> Unit,
    onAttachMokuro: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        color = hoshiSurfaces.group,
        border = hoshiContainerBorder(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(56.dp)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (coverFile != null) {
                    Image(
                        painter = rememberAsyncImagePainter(coverFile),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = hoshiSurfaces.muted,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val formatLabel = when (entry.format) {
                    ComicFormat.Cbz -> "CBZ"
                    ComicFormat.Pdf -> "PDF"
                    ComicFormat.ImageFolder -> "IMG"
                }
                val badges = buildString {
                    append(formatLabel)
                    if (entry.hasMokuro) append(" · Mokuro")
                    append(" · ")
                    append(if (entry.readingDirection == ComicReadingDirection.Rtl) "RTL" else "LTR")
                }
                Text(
                    text = badges,
                    style = MaterialTheme.typography.labelSmall,
                    color = hoshiSurfaces.muted,
                )
                Text(
                    text = stringResource(R.string.comic_page_progress, entry.currentPage + 1, entry.pageCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = hoshiSurfaces.muted,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.action_more),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.comic_attach_mokuro)) },
                        leadingIcon = { Icon(Icons.Rounded.Subtitles, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onAttachMokuro()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete)) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}
