package moe.antimony.hoshi.shiori

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device smoke test for Shiori's own screens, run on an emulator in CI (shiori-smoke.yml).
 *
 * It drives the real app only through what a user sees (UI Automator reads the accessibility
 * tree), so it runs unchanged against the debug build and the R8-minified `shioriMinified`
 * build. It needs no network and no API keys: the manga is a CBZ generated here, and the
 * system file picker is answered by an [Instrumentation.ActivityMonitor] instead of a person.
 */
@RunWith(AndroidJUnit4::class)
class ShioriSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context: Context = instrumentation.targetContext
    private val packageName: String = context.packageName
    private var pickerMonitor: Instrumentation.ActivityMonitor? = null

    @Before
    fun launchApp() {
        if (Build.VERSION.SDK_INT >= 33) {
            // Keep the notification permission dialog from covering the first screen.
            instrumentation.uiAutomation.grantRuntimePermission(packageName, "android.permission.POST_NOTIFICATIONS")
        }
        device.pressHome()
        val launch = checkNotNull(context.packageManager.getLaunchIntentForPackage(packageName)) {
            "No launcher activity for $packageName"
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(launch)
        check(device.wait(Until.hasObject(By.pkg(packageName).depth(0)), LAUNCH_TIMEOUT_MS)) {
            "Shiori did not open within ${LAUNCH_TIMEOUT_MS / 1000} s"
        }
        dismissUpdatePrompt()
        waitFor(By.text(string("main_tab_books")), "the Books tab")
    }

    /** Debug builds are older than the newest release, so a launch can offer the update. */
    private fun dismissUpdatePrompt() {
        if (device.wait(Until.hasObject(By.text(string("update_available_title"))), UPDATE_PROMPT_WAIT_MS)) {
            waitFor(By.text(string("action_later")), "the update prompt's Later button").click()
            device.wait(Until.gone(By.text(string("update_available_title"))), UI_TIMEOUT_MS)
        }
    }

    @After
    fun tearDown() {
        pickerMonitor?.let(instrumentation::removeMonitor)
    }

    @Test
    fun sentenceTranslationSettingsOpen() {
        waitFor(By.text(string("main_tab_settings")), "the Settings tab").click()
        scrollTo(By.text(string("settings_advanced")), "Settings → Advanced").click()
        scrollTo(By.text(string("translation_title")), "Advanced → Sentence Translation").click()
        // A setting that only exists on the Sentence Translation page.
        scrollTo(By.text(string("translation_offline_enabled")), "the offline translation switch")
    }

    @Test
    fun nhkNewsSettingsOpenOffline() {
        waitFor(By.text(string("main_tab_settings")), "the Settings tab").click()
        scrollTo(By.text(string("settings_advanced")), "Settings → Advanced").click()
        scrollTo(By.text(string("news_title")), "Advanced → NHK News").click()
        // Offline: the page loads with its switch and the manual action, and no error dialog.
        scrollTo(By.text(string("news_enabled")), "the daily NHK news switch")
        scrollTo(By.text(string("news_get_today")), "the Get today's news button")
    }

    @Test
    fun cbzImportsOpensAndTurnsPage() {
        val title = "shiori-smoke-${System.currentTimeMillis()}"
        val cbz = writeCbz(File(context.cacheDir, "$title.cbz"), pages = 3)
        answerFilePicker(Uri.fromFile(cbz))

        // Manga import through the bookshelf's normal Import files button, like EPUBs.
        waitFor(By.desc(string("bookshelf_add_to_library")), "the add (+) button").click()
        waitFor(By.text(string("bookshelf_import_files")), "the Import files menu item").click()

        // The CBZ shows on the main bookshelf, in the Manga & PDFs shelf.
        device.wait(Until.hasObject(By.text(title)), IMPORT_TIMEOUT_MS)
        scrollTo(By.text(string("comic_library_title")), "the Manga & PDFs shelf")
        scrollTo(By.text(title), "the imported CBZ on the bookshelf").click()
        val pageOne = string("comic_page_progress", 1, 3)
        val pageTwo = string("comic_page_progress", 2, 3)
        showReaderChrome(pageOne)

        // CBZ volumes read right to left: the left edge turns to the next page.
        device.click(device.displayWidth / 10, device.displayHeight / 2)
        if (!device.wait(Until.hasObject(By.text(pageTwo)), PAGE_TIMEOUT_MS)) {
            showReaderChrome(pageTwo)
        }

        // Offline OCR on a box around the page's text. ML Kit finds its parts by reflection,
        // so this is what breaks first if R8 strips too much.
        waitFor(By.desc(string("comic_ocr_region_action")), "the OCR region button").click()
        waitFor(By.text(string("comic_ocr_drag_hint")), "the OCR drag hint")
        val (width, height) = device.displayWidth to device.displayHeight
        device.drag(width / 10, height * 3 / 10, width * 9 / 10, height * 7 / 10, DRAG_STEPS)
        waitFor(By.textContains(PAGE_TEXT.take(2)), "the OCR result \"$PAGE_TEXT\"", OCR_TIMEOUT_MS)
    }

    /** The reader hides its bar while reading; a tap in the middle of the page shows it. */
    private fun showReaderChrome(expectedPage: String) {
        if (device.wait(Until.hasObject(By.text(expectedPage)), PAGE_TIMEOUT_MS)) return
        device.click(device.displayWidth / 2, device.displayHeight / 2)
        waitFor(By.text(expectedPage), "\"$expectedPage\" in the reader")
    }

    private fun answerFilePicker(uri: Uri) {
        // The bookshelf opens ACTION_GET_CONTENT. Answer it in-process, as if the file was picked.
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_GET_CONTENT) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                } else {
                    null
                }
        }
        instrumentation.addMonitor(monitor)
        pickerMonitor = monitor
    }

    private fun writeCbz(file: File, pages: Int): File {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 180f
            textAlign = Paint.Align.CENTER
        }
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            repeat(pages) { index ->
                val bitmap = Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).apply {
                    drawColor(PageColors[index % PageColors.size])
                    drawText(PAGE_TEXT, 400f, 660f, paint)
                    drawText("${index + 1}", 400f, 1100f, paint)
                }
                zip.putNextEntry(ZipEntry("%03d.png".format(index + 1)))
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
                bitmap.recycle()
            }
        }
        return file
    }

    /** UI text by resource name, so the test follows copy changes and works on minified builds. */
    private fun string(name: String, vararg args: Any): String {
        val id = listOf(packageName, NAMESPACE)
            .map { context.resources.getIdentifier(name, "string", it) }
            .firstOrNull { it != 0 }
        checkNotNull(id) { "String resource $name not found" }
        return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    }

    private fun waitFor(selector: BySelector, what: String, timeoutMs: Long = UI_TIMEOUT_MS): UiObject2 =
        device.wait(Until.findObject(selector), timeoutMs) ?: fail("Did not find $what")

    private fun scrollTo(selector: BySelector, what: String, direction: Direction = Direction.DOWN): UiObject2 {
        repeat(MAX_SCROLLS) {
            device.wait(Until.findObject(selector), SCROLL_SETTLE_MS)?.let { return it }
            val scrollable = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
                ?: return waitFor(selector, what)
            if (!scrollable.scroll(direction, 0.7f)) return waitFor(selector, what)
        }
        return waitFor(selector, what)
    }

    private fun fail(message: String): Nothing {
        // Saved by the shell user, so it outlives the app's uninstall; CI pulls it on failure.
        runCatching { shell("screencap -p $FAILURE_SCREENSHOT") }
        Log.e(TAG, "$message. Window hierarchy follows on stderr; screenshot: $FAILURE_SCREENSHOT")
        runCatching { device.dumpWindowHierarchy(System.err) }
        throw AssertionError("$message (screenshot: $FAILURE_SCREENSHOT)")
    }

    companion object {
        /**
         * No network: the test must not depend on it, and the launch-time update check would
         * otherwise cover the screen with an "Update available" dialog.
         */
        @JvmStatic
        @BeforeClass
        fun goOffline() = shell("svc wifi disable", "svc data disable")

        @JvmStatic
        @AfterClass
        fun goOnline() = shell("svc wifi enable", "svc data enable")

        /** Runs shell commands as the shell user and waits for each to finish. */
        private fun shell(vararg commands: String) {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            commands.forEach { command ->
                ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
            }
        }

        private const val TAG = "ShioriSmokeTest"
        private const val FAILURE_SCREENSHOT = "/data/local/tmp/shiori-smoke-failure.png"
        private const val NAMESPACE = "moe.antimony.hoshi"
        private const val LAUNCH_TIMEOUT_MS = 30_000L
        private const val UI_TIMEOUT_MS = 15_000L
        private const val IMPORT_TIMEOUT_MS = 30_000L
        private const val UPDATE_PROMPT_WAIT_MS = 2_000L
        private const val OCR_TIMEOUT_MS = 45_000L
        private const val DRAG_STEPS = 30
        private const val PAGE_TEXT = "日本語"
        private const val PAGE_TIMEOUT_MS = 3_000L
        private const val SCROLL_SETTLE_MS = 1_000L
        private const val MAX_SCROLLS = 8
        private val PageColors = intArrayOf(0xFFFFE0E0.toInt(), 0xFFE0FFE0.toInt(), 0xFFE0E0FF.toInt())
    }
}
