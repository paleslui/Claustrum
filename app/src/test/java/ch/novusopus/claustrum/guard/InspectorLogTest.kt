package ch.novusopus.claustrum.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorLogTest {

    private fun win(pkg: String, className: String? = null, ids: List<String> = emptyList(), texts: List<String> = emptyList()) =
        WindowSnapshot(pkg, className, titles = emptyList(), ids = ids.associateWith { emptyList() }, texts = texts)

    private fun InspectorLog.look(vararg windows: WindowSnapshot) {
        beginLook()
        windows.forEach { window(it, url = null, matches = emptyList(), verdict = null, time = "12:00:00") }
    }

    @Test
    fun keepsTheLast200NewestFirst() {
        val log = InspectorLog()
        repeat(250) { log.look(win("app.$it")) }
        val lines = log.lines()
        assertEquals(InspectorLog.KEEP, lines.size)
        assertTrue(lines.first().contains("pkg=app.249"))
        assertTrue(lines.last().contains("pkg=app.50 "))
    }

    @Test
    fun aWindowIsNotedAgainOnlyWhenItChangedSinceTheLastLook() {
        val log = InspectorLog()
        val settings = win("com.android.settings", ".SubSettings")
        val launcher = win("com.android.launcher3")
        log.look(settings)
        log.look(settings)
        assertEquals("unchanged: once", 1, log.lines().size)
        log.look(settings, launcher)
        log.look(settings, launcher)
        assertEquals("split screen: each once, not on every look", 2, log.lines().size)
        log.look(launcher)
        log.look(settings)
        assertEquals("back to a window seen two looks ago: noted again", 3, log.lines().size)
        log.look(win("com.android.settings", ".Settings"))
        assertEquals("a new class", 4, log.lines().size)
    }

    @Test
    fun newViewIdsCountOutsideBrowsersOnly() {
        val log = InspectorLog()
        log.look(win("com.android.launcher3", ids = listOf("com.android.launcher3:id/workspace")))
        log.look(win("com.android.launcher3", ids = listOf("com.android.launcher3:id/overview_actions_view")))
        assertEquals("Recents opened in the same launcher window", 2, log.lines().size)

        val browser = InspectorLog()
        browser.look(win("app.vanadium.browser", ids = listOf("org.chromium.chrome:id/url_bar")))
        browser.look(win("app.vanadium.browser", ids = listOf("org.chromium.chrome:id/url_bar", "some-html-id")))
        assertEquals("a page's own IDs aren't a new window", 1, browser.lines().size)
        browser.beginLook()
        browser.window(win("app.vanadium.browser"), url = "example.com", matches = emptyList(), verdict = null, time = "12:00:01")
        assertEquals("a new address is", 2, browser.lines().size)
    }

    @Test
    fun describesIdsGroupedByPrefixAndNoOtherTexts() {
        val window = WindowSnapshot(
            pkg = "app.vanadium.browser",
            className = "org.chromium.chrome.browser.ChromeTabbedActivity",
            titles = listOf("Vanadium"),
            ids = mapOf(
                "org.chromium.chrome:id/url_bar" to listOf("example.com"),
                "org.chromium.chrome:id/toolbar" to emptyList(),
                "android:id/content" to emptyList(),
            ),
            texts = listOf("a private message"),
        )
        val text = InspectorLog.describe(window, url = "example.com", matches = listOf(Screen.PRIVATE_DNS), verdict = "wäre gesperrt: Private DNS")
        assertTrue(text, text.startsWith("pkg=app.vanadium.browser class=org.chromium.chrome.browser.ChromeTabbedActivity"))
        assertTrue(text, text.contains("titles=[Vanadium]"))
        assertTrue(text, text.contains("url=example.com"))
        assertTrue(text, text.contains("rules=[PRIVATE_DNS] → wäre gesperrt: Private DNS"))
        assertTrue(text, text.contains("ids android:id/ = content"))
        assertTrue(text, text.contains("ids org.chromium.chrome:id/ = toolbar, url_bar"))
        assertFalse(text, text.contains("private message"))
    }

    @Test
    fun longIdListsAreCut() {
        val text = InspectorLog.describe(win("x.y", ids = (1..150).map { "x.y:id/v$it" }), null, emptyList(), null)
        assertTrue(text, text.endsWith("… und 30 weitere"))
    }

    @Test
    fun clearDropsEverything() {
        val log = InspectorLog()
        val settings = win("com.android.settings")
        log.look(settings)
        log.changed("Vanadium: Adresse=example.com", "12:00:00")
        val before = log.version
        log.clear()
        assertTrue(log.lines().isEmpty())
        assertTrue(log.version > before)
        log.look(settings)
        log.changed("Vanadium: Adresse=example.com", "12:00:01")
        assertEquals("nothing remembered from before: both noted afresh", 2, log.lines().size)
    }

    @Test
    fun aRepeatedReadingIsNotedOnce() {
        val log = InspectorLog()
        log.changed("Vanadium: keine Adressleiste", "12:00:00")
        log.changed("Vanadium: keine Adressleiste", "12:00:01")
        log.changed("Vanadium: Adresse=example.com", "12:00:02")
        assertEquals(2, log.lines().size)
    }
}
