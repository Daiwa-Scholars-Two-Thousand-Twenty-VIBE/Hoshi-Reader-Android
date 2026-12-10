package moe.antimony.hoshi.features.comic

import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPageToneTest {
    private fun applyMatrix(m: FloatArray, value: Int): Float = (m[0] * value + m[4]).coerceIn(0f, 255f)

    @Test
    fun contrastOneIsIdentityAndKeepsMidGrey() {
        val identity = ComicPageToneMath.contrastMatrix(1f)
        assertEquals(1f, identity[0], 0f)
        assertEquals(0f, identity[4], 0f)
        val strong = ComicPageToneMath.contrastMatrix(2f)
        assertEquals(128f, applyMatrix(strong, 128), 1f)
        // Light grey gets lighter, dark grey darker.
        assertTrue(applyMatrix(strong, 200) > 200f)
        assertTrue(applyMatrix(strong, 60) < 60f)
        // Alpha row untouched.
        assertEquals(1f, strong[18], 0f)
        assertEquals(0f, strong[19], 0f)
    }

    @Test
    fun gammaLutKeepsEndpointsAndDarkensGreysAboveOne() {
        val lut = ComicPageToneMath.gammaLut(2f)
        assertEquals(0, lut[0])
        assertEquals(255, lut[255])
        assertEquals(64, lut[128]) // 255 * (128/255)^2 = 64.25
        assertTrue(ComicPageToneMath.gammaLut(0.5f)[128] > 128)
        assertArrayEquals(IntArray(256) { it }, ComicPageToneMath.gammaLut(1f))
    }

    @Test
    fun applyLutKeepsAlphaAndMapsEachChannel() {
        val lut = IntArray(256) { 255 - it }
        val pixels = intArrayOf(0xFF102030.toInt(), 0x80FFFFFF.toInt(), 0x12345678)
        ComicPageToneMath.applyLut(pixels, 2, lut)
        assertEquals(0xFFEFDFCF.toInt(), pixels[0])
        assertEquals(0x80000000.toInt(), pixels[1])
        assertEquals(0x12345678, pixels[2]) // beyond count: untouched
    }

    @Test
    fun toneClampsAndReportsWhatIsActive() {
        val tone = ComicPageTone(contrast = 9f, gamma = 0f).clamped()
        assertEquals(ComicPageTone.CONTRAST_MAX, tone.contrast, 0f)
        assertEquals(ComicPageTone.GAMMA_MIN, tone.gamma, 0f)
        assertFalse(ComicPageTone().hasContrast)
        assertFalse(ComicPageTone().hasGamma)
        assertTrue(ComicPageTone(gamma = 1.2f).hasGamma)
    }

    @Test
    fun oldIndexEntriesWithoutToneStillDecode() {
        val json = Json { ignoreUnknownKeys = true }
        val entry = json.decodeFromString(
            ComicBookEntry.serializer(),
            """{"id":"a","title":"t","format":"Cbz","fileName":"book.cbz","pageCount":3}""",
        )
        assertNull(entry.pageTone)
    }

    @Test
    fun settingsStoreRoundTripsThroughItsFile() = runTest {
        val dir = Files.createTempDirectory("comic-settings").toFile()
        try {
            val store = ComicReaderSettingsStore(dir, Dispatchers.IO)
            assertEquals(ComicReaderSettings(), store.load())
            store.update { it.copy(pageTone = ComicPageTone(contrast = 1.4f, gamma = 1.6f)) }
            val reloaded = ComicReaderSettingsStore(dir, Dispatchers.IO).load()
            assertEquals(ComicPageTone(contrast = 1.4f, gamma = 1.6f), reloaded.pageTone)
        } finally {
            dir.deleteRecursively()
        }
    }
}
