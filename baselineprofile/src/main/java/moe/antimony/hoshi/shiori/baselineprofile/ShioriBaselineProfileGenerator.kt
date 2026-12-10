package moe.antimony.hoshi.shiori.baselineprofile

import android.content.res.Resources
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records which code Shiori runs at startup and on the screens opened right after, so release
 * builds ship it precompiled (Baseline Profile; ProfileInstaller applies it on sideloaded
 * installs). Runs out of process against the `nonMinifiedRelease` build the plugin makes.
 *
 * Paths: cold start to the bookshelf, the four main tabs, the settings list scrolled to the
 * bottom and back, Advanced → Sentence Translation, and the manga library from the + menu.
 */
@RunWith(AndroidJUnit4::class)
class ShioriBaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    private val packageName: String =
        InstrumentationRegistry.getArguments().getString("targetAppId") ?: "moe.antimony.hoshi.shiori"

    /** Cold start to the bookshelf. Also the startup profile, which R8 uses to lay out the dex. */
    @Test
    fun startup() = offline {
        rule.collect(packageName = packageName, includeInStartupProfile = true) {
            launch()
        }
    }

    /** The screens opened right after start. Baseline profile only. */
    @Test
    fun mainScreens() = offline {
        rule.collect(packageName = packageName) {
            launch()
            listOf("main_tab_dictionary", "main_tab_statistics", "main_tab_settings").forEach { tab ->
                tab(tab).click()
                device.waitForIdle()
            }
            scrollThrough()
            scrollTo(text("settings_advanced")).click()
            scrollTo(text("translation_title")).click()
            find(text("translation_offline_enabled"))
            device.pressBack()
            device.pressBack()

            tab("main_tab_books").click()
            find(By.desc(string("bookshelf_add_to_library"))).click()
            find(text("comic_library_menu_item")).click()
            find(text("comic_library_title"))
            device.pressBack()
            device.waitForIdle()
        }
    }

    private fun MacrobenchmarkScope.launch() {
        pressHome()
        startActivityAndWait()
        dismissUpdatePrompt()
        find(text("main_tab_books"))
    }

    /** Offline, so the launch-time update check cannot open a dialog over the screens. */
    private fun offline(block: () -> Unit) {
        shell("svc wifi disable", "svc data disable")
        try {
            block()
        } finally {
            shell("svc wifi enable", "svc data enable")
        }
    }

    private fun MacrobenchmarkScope.dismissUpdatePrompt() {
        if (device.wait(Until.hasObject(text("update_available_title")), 3_000)) {
            find(text("action_later")).click()
        }
    }

    /** The Dictionary tab focuses its search field; the keyboard then covers the tab bar. */
    private fun MacrobenchmarkScope.tab(name: String): UiObject2 =
        device.wait(Until.findObject(text(name)), 3_000) ?: run {
            device.pressBack()
            find(text(name))
        }

    private fun MacrobenchmarkScope.scrollThrough() {
        val list = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() } ?: return
        list.setGestureMargin(device.displayWidth / 10)
        repeat(3) { list.scroll(Direction.DOWN, 0.9f) }
        repeat(3) { list.scroll(Direction.UP, 0.9f) }
    }

    private fun MacrobenchmarkScope.scrollTo(selector: androidx.test.uiautomator.BySelector): UiObject2 {
        repeat(8) {
            device.wait(Until.findObject(selector), 1_000)?.let { return it }
            device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
                ?.scroll(Direction.DOWN, 0.7f)
        }
        return find(selector)
    }

    private fun MacrobenchmarkScope.find(selector: androidx.test.uiautomator.BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), 15_000)) { "Not found: $selector" }

    private fun text(name: String) = By.text(string(name))

    /** The app's own strings, read from its resources, so the steps follow copy changes. */
    private fun string(name: String): String {
        val resources: Resources = InstrumentationRegistry.getInstrumentation().context
            .packageManager.getResourcesForApplication(packageName)
        val id = listOf(packageName, "moe.antimony.hoshi")
            .map { resources.getIdentifier(name, "string", it) }
            .firstOrNull { it != 0 }
        return resources.getString(checkNotNull(id) { "String resource $name not found" })
    }

    private fun shell(vararg commands: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        commands.forEach { command ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
        }
    }
}
