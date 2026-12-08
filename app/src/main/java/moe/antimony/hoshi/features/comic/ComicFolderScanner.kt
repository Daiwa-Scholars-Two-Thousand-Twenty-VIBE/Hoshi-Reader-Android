package moe.antimony.hoshi.features.comic

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.Locale

internal data class ComicFolderNode<T>(
    val key: T,
    val name: String,
    val isDirectory: Boolean,
    val isVirtual: Boolean = false,
)

internal interface ComicFolderTree<T> {
    fun children(directoryKey: T): List<ComicFolderNode<T>>
}

internal data class ComicFolderImage<T>(
    val key: T,
    val relativePath: String,
)

internal sealed interface ComicFolderImportItem<T> {
    data class ImageVolume<T>(
        val title: String,
        val images: List<ComicFolderImage<T>>,
        val mokuroKey: T? = null,
    ) : ComicFolderImportItem<T>

    data class ArchiveFile<T>(
        val fileKey: T,
        val displayName: String,
        val format: ComicFormat,
        val mokuroKey: T? = null,
    ) : ComicFolderImportItem<T>
}

/**
 * Plans imports from a picked SAF folder:
 * 1. If the folder directly contains images (e.g. a single manga volume of JPGs), imports it as one [ComicFolderImportItem.ImageVolume].
 * 2. Otherwise scans direct subfolders (e.g. a series folder with Vol 01/, Vol 02/ + sibling Vol 01.mokuro) and archives (.cbz/.pdf).
 */
internal class ComicFolderImportPlanner<T>(
    private val tree: ComicFolderTree<T>,
) {
    fun plan(rootKey: T, rootTitle: String): List<ComicFolderImportItem<T>> {
        val directChildren = tree.children(rootKey)
            .filter { !it.isVirtual && !isIgnoredName(it.name) }

        val directMokuroByStem = directChildren
            .filter { !it.isDirectory && isMokuroFile(it.name) }
            .associateBy { stemOf(it.name) }

        val directImages = directChildren
            .filter { !it.isDirectory && isComicImageFile(it.name) }

        val directArchives = directChildren
            .filter { !it.isDirectory && comicArchiveFormat(it.name) != null }

        val directSubdirs = directChildren
            .filter { it.isDirectory }
            .sortedWith { a, b -> NaturalSortComparator.compare(a.name, b.name) }

        // Avoid merging an entire series folder into one volume when the root only holds a cover/folder thumbnail.
        val hasChildVolumesOrArchives = directArchives.isNotEmpty() ||
            (directImages.size <= 2 && directSubdirs.any { collectImagesRecursively(it.key, prefix = "").isNotEmpty() })

        if (directImages.isNotEmpty() && !hasChildVolumesOrArchives) {
            val allImages = collectImagesRecursively(rootKey, prefix = "")
                .sortedWith { a, b -> NaturalSortComparator.compare(a.relativePath, b.relativePath) }
            val mokuroKey = directMokuroByStem[stemOf(rootTitle)]?.key
                ?: directMokuroByStem.values.firstOrNull()?.key
            return listOf(
                ComicFolderImportItem.ImageVolume(
                    title = rootTitle.trim().ifBlank { "Untitled" },
                    images = allImages,
                    mokuroKey = mokuroKey,
                ),
            )
        }

        val items = mutableListOf<ComicFolderImportItem<T>>()

        // Direct CBZ / ZIP / PDF archives inside the picked folder.
        directArchives
            .sortedWith { a, b -> NaturalSortComparator.compare(a.name, b.name) }
            .forEach { child ->
                val format = comicArchiveFormat(child.name) ?: return@forEach
                val mokuro = directMokuroByStem[stemOf(child.name)]?.key
                items += ComicFolderImportItem.ArchiveFile(
                    fileKey = child.key,
                    displayName = child.name,
                    format = format,
                    mokuroKey = mokuro,
                )
            }

        // Direct volume subfolders containing images (recursively).
        directSubdirs.forEach { subdir ->
                val images = collectImagesRecursively(subdir.key, prefix = "")
                    .sortedWith { a, b -> NaturalSortComparator.compare(a.relativePath, b.relativePath) }
                if (images.isEmpty()) return@forEach
                val siblingMokuro = directMokuroByStem[subdir.name.trim().lowercase(Locale.ROOT)]?.key
                    ?: directMokuroByStem[stemOf(subdir.name)]?.key
                val innerMokuro = if (siblingMokuro == null) {
                    tree.children(subdir.key)
                        .firstOrNull { !it.isDirectory && !it.isVirtual && isMokuroFile(it.name) }
                        ?.key
                } else {
                    null
                }
                items += ComicFolderImportItem.ImageVolume(
                    title = subdir.name.trim().ifBlank { "Untitled" },
                    images = images,
                    mokuroKey = siblingMokuro ?: innerMokuro,
                )
            }

        return items
    }

    private fun collectImagesRecursively(directoryKey: T, prefix: String): List<ComicFolderImage<T>> {
        val result = mutableListOf<ComicFolderImage<T>>()
        for (child in tree.children(directoryKey)) {
            if (child.isVirtual || isIgnoredName(child.name)) continue
            val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) {
                result += collectImagesRecursively(child.key, rel)
            } else if (isComicImageFile(child.name)) {
                result += ComicFolderImage(key = child.key, relativePath = rel)
            }
        }
        return result
    }

    companion object {
        internal val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp")

        internal fun isIgnoredName(name: String): Boolean {
            val trimmed = name.trim()
            return trimmed.isEmpty() || trimmed.startsWith(".") || trimmed.equals("__MACOSX", ignoreCase = true)
        }

        internal fun isComicImageFile(name: String): Boolean {
            val ext = name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
            return ext in IMAGE_EXTENSIONS
        }

        internal fun isMokuroFile(name: String): Boolean =
            name.lowercase(Locale.ROOT).endsWith(".mokuro")

        internal fun comicArchiveFormat(name: String): ComicFormat? =
            when (name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)) {
                "cbz", "zip" -> ComicFormat.Cbz
                "pdf" -> ComicFormat.Pdf
                else -> null
            }

        internal fun stemOf(name: String): String =
            name.substringAfterLast('/')
                .substringAfterLast('\\')
                .substringBeforeLast('.')
                .trim()
                .lowercase(Locale.ROOT)
    }
}

internal class SafComicFolderTree(
    private val contentResolver: ContentResolver,
    private val treeUri: Uri,
) : ComicFolderTree<Uri> {
    fun rootDocumentUri(): Uri {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
    }

    fun rootDisplayName(): String {
        val rootUri = rootDocumentUri()
        val queried = runCatching {
            contentResolver.query(rootUri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.string(Document.COLUMN_DISPLAY_NAME) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        return docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Manga Folder" }
    }

    override fun children(directoryKey: Uri): List<ComicFolderNode<Uri>> {
        val dirId = DocumentsContract.getDocumentId(directoryKey)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
        return contentResolver.query(
            childrenUri,
            ChildProjection,
            null,
            null,
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val docId = cursor.string(Document.COLUMN_DOCUMENT_ID) ?: continue
                    val name = cursor.string(Document.COLUMN_DISPLAY_NAME)
                        ?: docId.substringAfterLast('/')
                    val mime = cursor.string(Document.COLUMN_MIME_TYPE)
                    val flags = cursor.int(Document.COLUMN_FLAGS)
                    add(
                        ComicFolderNode(
                            key = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                            name = name,
                            isDirectory = mime == Document.MIME_TYPE_DIR,
                            isVirtual = flags and Document.FLAG_VIRTUAL_DOCUMENT != 0,
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    private companion object {
        val ChildProjection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS,
        )

        fun Cursor.string(columnName: String): String? {
            val index = getColumnIndex(columnName)
            return if (index >= 0 && !isNull(index)) getString(index) else null
        }

        fun Cursor.int(columnName: String): Int {
            val index = getColumnIndex(columnName)
            return if (index >= 0 && !isNull(index)) getInt(index) else 0
        }
    }
}
