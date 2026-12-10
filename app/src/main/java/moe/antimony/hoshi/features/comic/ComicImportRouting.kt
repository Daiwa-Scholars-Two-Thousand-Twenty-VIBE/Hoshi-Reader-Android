package moe.antimony.hoshi.features.comic

/**
 * Splits what the bookshelf's normal import flow picked into comic files (CBZ, PDF, page images,
 * Mokuro sidecars) and everything else (EPUBs and unknown files, which upstream's importer
 * handles and reports). Keeps the routing out of upstream's bookshelf code.
 */
internal object ComicImportRouting {
    /** Added to the EPUB picker's MIME filter so the same "Import files" button offers manga and PDFs. */
    val pickerMimeTypes: Array<String> = arrayOf(
        "application/pdf",
        "application/vnd.comicbook+zip",
        "application/x-cbz",
        "application/zip",
        "application/x-zip-compressed",
        "image/*",
    )

    /** True when [displayName] belongs to the comic library rather than the EPUB library. */
    fun isComicFile(displayName: String?): Boolean {
        val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')?.trim().orEmpty()
        if (name.isEmpty()) return false
        return ComicFolderImportPlanner.comicArchiveFormat(name) != null ||
            ComicFolderImportPlanner.isComicImageFile(name) ||
            ComicFolderImportPlanner.isMokuroFile(name)
    }

    /** Splits picks into (comic, other), keeping the picked order inside each group. */
    fun <T> split(items: List<T>, displayName: (T) -> String?): Pair<List<T>, List<T>> =
        items.partition { isComicFile(displayName(it)) }

    /**
     * What a picked folder should import. Comics go to the comic library; the EPUB importer runs
     * when the folder has EPUBs, or when it has nothing for the comic library either (so upstream
     * still reports "no EPUB files found").
     */
    fun folderPlan(hasComics: Boolean, hasEpubs: Boolean): ComicFolderRoute = ComicFolderRoute(
        importComics = hasComics,
        importEpubs = hasEpubs || !hasComics,
    )
}

internal data class ComicFolderRoute(
    val importComics: Boolean,
    val importEpubs: Boolean,
)
