package moe.antimony.hoshi.features.comic

import org.junit.Assert.assertEquals
import org.junit.Test

class ComicTitleTest {
    @Test
    fun stripsExtensionAndMokuroTag() {
        assertEquals("Vol 01", comicTitleFromFileName("Vol 01.mokuro.cbz"))
        assertEquals("Vol. 02", comicTitleFromFileName("/sdcard/Manga/Vol. 02.cbz"))
        assertEquals("Untitled", comicTitleFromFileName(".cbz"))
    }
}
