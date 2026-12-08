package moe.antimony.hoshi.features.comic

import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicFolderImportTest {
    private class FakeFolderTree(
        private val map: Map<String, List<ComicFolderNode<String>>>,
    ) : ComicFolderTree<String> {
        override fun children(directoryKey: String): List<ComicFolderNode<String>> = map[directoryKey].orEmpty()
    }

    @Test
    fun plansSingleVolumeFolderOfJpgsWithNaturalSortAndMokuro() {
        val tree = FakeFolderTree(
            mapOf(
                "root" to listOf(
                    ComicFolderNode("p10", "page10.jpg", isDirectory = false),
                    ComicFolderNode("p2", "page2.JPG", isDirectory = false),
                    ComicFolderNode("p1", "page1.jpg", isDirectory = false),
                    ComicFolderNode("dot", ".DS_Store", isDirectory = false),
                    ComicFolderNode("mac", "__MACOSX", isDirectory = true),
                    ComicFolderNode("mok", "yotsuba_01.mokuro", isDirectory = false),
                ),
            ),
        )

        val plan = ComicFolderImportPlanner(tree).plan("root", "Yotsuba Vol 01")
        assertEquals(1, plan.size)
        val volume = plan.single() as ComicFolderImportItem.ImageVolume
        assertEquals("Yotsuba Vol 01", volume.title)
        assertEquals("mok", volume.mokuroKey)
        assertEquals(listOf("page1.jpg", "page2.JPG", "page10.jpg"), volume.images.map { it.relativePath })
    }

    @Test
    fun plansMultiVolumeSeriesFolderAndAutoPairsSiblingMokuroFiles() {
        val tree = FakeFolderTree(
            mapOf(
                "series" to listOf(
                    ComicFolderNode("v2", "Vol 2", isDirectory = true),
                    ComicFolderNode("v1", "Vol 1", isDirectory = true),
                    ComicFolderNode("v1m", "Vol 1.mokuro", isDirectory = false),
                    ComicFolderNode("v3cbz", "Vol 3.cbz", isDirectory = false),
                    ComicFolderNode("v3m", "Vol 3.mokuro", isDirectory = false),
                    ComicFolderNode("empty", "Extras", isDirectory = true),
                ),
                "v1" to listOf(
                    ComicFolderNode("v1_2", "002.jpg", isDirectory = false),
                    ComicFolderNode("v1_1", "001.jpg", isDirectory = false),
                ),
                "v2" to listOf(
                    ComicFolderNode("v2_ch1", "ch01", isDirectory = true),
                    ComicFolderNode("v2_m", "Vol 2.mokuro", isDirectory = false),
                ),
                "v2_ch1" to listOf(
                    ComicFolderNode("v2_p1", "01.png", isDirectory = false),
                    ComicFolderNode("v2_p2", "02.webp", isDirectory = false),
                ),
                "empty" to listOf(
                    ComicFolderNode("readme", "notes.txt", isDirectory = false),
                ),
            ),
        )

        val plan = ComicFolderImportPlanner(tree).plan("series", "Series")
        assertEquals(3, plan.size)

        val archive = plan[0] as ComicFolderImportItem.ArchiveFile
        assertEquals("Vol 3.cbz", archive.displayName)
        assertEquals(ComicFormat.Cbz, archive.format)
        assertEquals("v3m", archive.mokuroKey)

        val vol1 = plan[1] as ComicFolderImportItem.ImageVolume
        assertEquals("Vol 1", vol1.title)
        assertEquals("v1m", vol1.mokuroKey)
        assertEquals(listOf("001.jpg", "002.jpg"), vol1.images.map { it.relativePath })

        val vol2 = plan[2] as ComicFolderImportItem.ImageVolume
        assertEquals("Vol 2", vol2.title)
        assertEquals("v2_m", vol2.mokuroKey)
        assertEquals(listOf("ch01/01.png", "ch01/02.webp"), vol2.images.map { it.relativePath })
    }

    @Test
    fun seriesRootWithCoverThumbnailAndDottedFolderNamePairsCorrectly() {
        val tree = FakeFolderTree(
            mapOf(
                "series" to listOf(
                    ComicFolderNode("cov", "cover.jpg", isDirectory = false),
                    ComicFolderNode("v1", "Vol. 01", isDirectory = true),
                    ComicFolderNode("v1m", "Vol. 01.mokuro", isDirectory = false),
                    ComicFolderNode("v2", "Vol. 02", isDirectory = true),
                    ComicFolderNode("v2m", "Vol. 02.mokuro", isDirectory = false),
                ),
                "v1" to listOf(ComicFolderNode("v1p1", "001.jpg", isDirectory = false)),
                "v2" to listOf(ComicFolderNode("v2p1", "001.jpg", isDirectory = false)),
            ),
        )
        val plan = ComicFolderImportPlanner(tree).plan("series", "My Series")
        assertEquals(2, plan.size)
        val v1 = plan[0] as ComicFolderImportItem.ImageVolume
        val v2 = plan[1] as ComicFolderImportItem.ImageVolume
        assertEquals("Vol. 01", v1.title)
        assertEquals("v1m", v1.mokuroKey)
        assertEquals("Vol. 02", v2.title)
        assertEquals("v2m", v2.mokuroKey)
    }

    @Test
    fun repositoryImportsImageFolderWithNaturalOrderingAndMokuroMatching() = runTest {
        val tempDir = Files.createTempDirectory("hoshi-comic-folder-test").toFile()
        try {
            val repo = ComicRepository(tempDir, Dispatchers.IO)
            val mokuro = """
                {
                  "version": "0.1.8",
                  "title": "Test Manga",
                  "pages": [
                    {"img_path": "001.jpg", "img_width": 800, "img_height": 1200, "blocks": [{"box": [10,10,100,100], "lines": ["テスト"]}]},
                    {"img_path": "002.jpg", "img_width": 800, "img_height": 1200, "blocks": []},
                    {"img_path": "010.jpg", "img_width": 800, "img_height": 1200, "blocks": []}
                  ]
                }
            """.trimIndent()
            val entry = repo.importImageFolder(
                title = "Loose JPG Release",
                images = listOf(
                    "010.jpg" to { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                    "001.jpg" to { ByteArrayInputStream(byteArrayOf(4, 5, 6)) },
                    "002.jpg" to { ByteArrayInputStream(byteArrayOf(7, 8, 9)) },
                ),
                mokuroJson = mokuro,
            )

            assertEquals(ComicFormat.ImageFolder, entry.format)
            assertEquals(ComicReadingDirection.Rtl, entry.readingDirection)
            assertEquals(3, entry.pageCount)
            assertTrue(entry.hasMokuro)

            val pageNames = repo.pageEntryNames(entry)
            assertEquals(listOf("001.jpg", "002.jpg", "010.jpg"), pageNames)

            val loadedMokuro = repo.loadMokuro(entry)
            assertNotNull(loadedMokuro)
            val matchedPage = MokuroParser.findPage(loadedMokuro!!, 0, pageNames.first())
            assertEquals("テスト", matchedPage?.blocks?.firstOrNull()?.text)

            // Verify title derivation helper for multi-selected loose JPGs
            assertEquals(
                "Yotsuba_v01",
                ComicRepository.deriveVolumeTitleFromImageNames(listOf("Yotsuba_v01_001.jpg", "Yotsuba_v01_002.jpg")),
            )
            assertEquals(
                "001 (3 pages)",
                ComicRepository.deriveVolumeTitleFromImageNames(listOf("001.jpg", "002.jpg", "003.jpg")),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
