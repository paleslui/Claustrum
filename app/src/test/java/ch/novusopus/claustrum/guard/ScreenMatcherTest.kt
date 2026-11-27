package ch.novusopus.claustrum.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMatcherTest {
    private val self = "Claustrum"
    private val settings = DetectionRules.SETTINGS

    private fun window(
        pkg: String = settings,
        className: String? = null,
        titles: List<String> = emptyList(),
        ids: Map<String, List<String>> = emptyMap(),
        texts: List<String> = emptyList(),
    ) = WindowSnapshot(pkg, className, titles, ids, texts)

    private fun guarded(w: WindowSnapshot, adminActive: Boolean = true) = ScreenMatcher.guarded(w, self, adminActive)

    @Test
    fun privateDnsDialogByViewIdInAnyLanguage() {
        val dialog = window(ids = mapOf("$settings:id/private_dns_mode_provider_hostname" to listOf("abc.dns.nextdns.io")))
        assertEquals(Screen.PRIVATE_DNS, guarded(dialog))
    }

    @Test
    fun privateDnsByGermanOrEnglishTitle() {
        assertEquals(Screen.PRIVATE_DNS, guarded(window(titles = listOf("Privates DNS"))))
        assertEquals(Screen.PRIVATE_DNS, guarded(window(titles = listOf("  private dns "))))
        assertNull("only in Settings", guarded(window(pkg = "com.example.notes", titles = listOf("Private DNS"))))
    }

    @Test
    fun packageAndClassComeFirst() {
        val accessibility = window(className = "com.android.settings.Settings\$AccessibilitySettingsActivity", titles = listOf("Irgendwas"))
        assertEquals(Screen.ACCESSIBILITY, guarded(accessibility))
        assertEquals(Screen.DEVELOPER_OPTIONS, guarded(window(titles = listOf("Entwickleroptionen"))))
        assertEquals(Screen.DATE_TIME, guarded(window(titles = listOf("Datum & Uhrzeit"))))
    }

    @Test
    fun claustrumsOwnAccessibilityPageButNotOthers() {
        assertEquals(Screen.ACCESSIBILITY_SELF, guarded(window(titles = listOf("Claustrum"))))
        assertNull(guarded(window(titles = listOf("TalkBack"))))
    }

    @Test
    fun appInfoOnlyForClaustrum() {
        val classic = window(ids = mapOf("$settings:id/entity_header_title" to listOf("Claustrum")), texts = listOf("Claustrum", "Beenden erzwingen"))
        assertEquals(Screen.APP_INFO_SELF, guarded(classic))
        val compose = window(titles = listOf("App-Info"), texts = listOf("App-Info", "Claustrum", "Deinstallieren"))
        assertEquals(Screen.APP_INFO_SELF, guarded(compose))
        val other = window(titles = listOf("App-Info"), texts = listOf("App-Info", "Signal", "Deinstallieren"))
        assertNull(guarded(other))
        val storage = window(titles = listOf("Speicher und Cache"), texts = listOf("Claustrum", "Speicherinhalt löschen"))
        assertEquals(Screen.APP_INFO_SELF, guarded(storage))
    }

    @Test
    fun uninstallPromptOnlyForClaustrum() {
        val installer = DetectionRules.INSTALLERS.first()
        val mine = window(pkg = installer, texts = listOf("Claustrum", "Möchtest du diese App deinstallieren?"))
        assertEquals(Screen.UNINSTALL_SELF, guarded(mine))
        val quoted = window(pkg = installer, texts = listOf("„Claustrum“ deinstallieren?"))
        assertEquals(Screen.UNINSTALL_SELF, guarded(quoted))
        assertNull(guarded(window(pkg = installer, texts = listOf("Signal", "Do you want to uninstall this app?"))))
        assertNull("an update of Claustrum is no uninstall",
            guarded(window(pkg = installer, texts = listOf("Claustrum", "Möchtest du diese App aktualisieren?"))))
    }

    @Test
    fun deviceAdminPageOnlyWhileClaustrumIsAdmin() {
        val page = window(className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd", texts = listOf("Claustrum"))
        assertEquals(Screen.DEVICE_ADMIN_SELF, guarded(page, adminActive = true))
        assertNull("needed to activate it again", guarded(page, adminActive = false))
        val otherAdmin = window(className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd", texts = listOf("Mein Gerät finden"))
        assertNull(guarded(otherAdmin))
        assertEquals(Screen.DEVICE_ADMIN, guarded(window(titles = listOf("Geräteadministrator-Apps"))))
    }

    @Test
    fun wifiBluetoothAndVpnAreNeverGuarded() {
        assertNull(guarded(window(titles = listOf("Wi‑Fi"))))
        assertNull(guarded(window(titles = listOf("Internet"))))
        assertNull(guarded(window(className = "com.android.settings.Settings\$VpnSettingsActivity")))
        // Even if a guarded rule would also match, the allowed page wins.
        assertNull(guarded(window(titles = listOf("Bluetooth"), ids = mapOf("$settings:id/private_dns_mode_off" to emptyList()))))
    }

    @Test
    fun ordinarySettingsPagesPass() {
        assertNull(guarded(window(titles = listOf("Display"), texts = listOf("Helligkeit"))))
        assertNull(guarded(window(titles = listOf("Netzwerk & Internet"))))
    }

    @Test
    fun mentionsMatchesWholeWordsOnly() {
        assertTrue(ScreenMatcher.mentions("Claustrum", "Claustrum"))
        assertTrue(ScreenMatcher.mentions("„claustrum“ deinstallieren?", "Claustrum"))
        assertFalse(ScreenMatcher.mentions("Claustrumfoo", "Claustrum"))
        assertFalse(ScreenMatcher.mentions("Signal", "Claustrum"))
    }

    @Test
    fun urlBarOfKnownBrowsers() {
        val vanadium = window(pkg = "app.vanadium.browser", ids = mapOf("app.vanadium.browser:id/url_bar" to listOf("youtube.com")))
        assertEquals("youtube.com", ScreenMatcher.urlBar(vanadium))
        assertNull(ScreenMatcher.urlBar(window(pkg = "com.example.notes", ids = mapOf("x:id/url_bar" to listOf("a")))))
        assertTrue("app.vanadium.browser" in DetectionRules.WATCHED)
    }

    // Phase B

    private fun with(vararg on: Precondition) = { p: Precondition -> p in on }
    private fun guardedWith(w: WindowSnapshot, vararg on: Precondition) = ScreenMatcher.guarded(w, self, with(*on))
    private val installer = DetectionRules.INSTALLERS.first()

    @Test
    fun installPromptOnlyWithTheExtraAndNotForUpdates() {
        val prompt = window(pkg = installer, texts = listOf("Signal", "Möchtest du diese App installieren?"))
        assertEquals(Screen.INSTALL_PROMPT, guardedWith(prompt, Precondition.NO_INSTALL))
        assertNull(guardedWith(prompt))
        val update = window(pkg = installer, texts = listOf("Signal", "Do you want to update this app?"))
        assertNull(guardedWith(update, Precondition.NO_INSTALL))
    }

    @Test
    fun storeInstallButtonsButNotUpdateOrInstalled() {
        val page = window(pkg = "com.aurora.store", texts = listOf("Signal", "Install"))
        assertEquals(Screen.STORE_INSTALL, guardedWith(page, Precondition.NO_INSTALL))
        assertNull(guardedWith(window(pkg = "com.aurora.store", texts = listOf("Signal", "Update", "Installed")), Precondition.NO_INSTALL))
        assertNull(guardedWith(window(pkg = "app.grapheneos.apps", texts = listOf("Vanadium", "Öffnen")), Precondition.NO_INSTALL))
        assertEquals(Screen.STORE_INSTALL, guardedWith(window(pkg = "app.grapheneos.apps", texts = listOf("Installieren")), Precondition.NO_INSTALL))
    }

    @Test
    fun uninstallAnyAppWithTheExtra() {
        val other = window(pkg = installer, texts = listOf("Signal", "Do you want to uninstall this app?"))
        assertNull(guardedWith(other))
        assertEquals(Screen.UNINSTALL_ANY, guardedWith(other, Precondition.NO_UNINSTALL))
        val mine = window(pkg = installer, texts = listOf("Claustrum", "Möchtest du diese App deinstallieren?"))
        assertEquals("Claustrum's own is guarded anyway", Screen.UNINSTALL_SELF, guardedWith(mine))
    }

    @Test
    fun recentsByItsActivityOrItsVisibleButtons() {
        val launcher = "com.android.launcher3"
        val overview = window(pkg = launcher, ids = mapOf("$launcher:id/clear_all" to listOf("Alle löschen")))
        assertEquals(Screen.RECENTS, guardedWith(overview, Precondition.NO_RECENTS))
        assertNull(guardedWith(overview))
        assertEquals(Screen.RECENTS, guardedWith(window(pkg = launcher, className = "com.android.quickstep.RecentsActivity"), Precondition.NO_RECENTS))
        assertNull("the home screen", guardedWith(window(pkg = launcher, ids = mapOf("$launcher:id/workspace" to emptyList())), Precondition.NO_RECENTS))
    }

    @Test
    fun allOfSettingsExceptTheAlwaysAllowedPages() {
        val display = window(titles = listOf("Display"), texts = listOf("Helligkeit"))
        assertNull(guardedWith(display))
        assertEquals(Screen.SETTINGS_ALL, guardedWith(display, Precondition.NO_SETTINGS))
        assertEquals(Screen.SETTINGS_ALL, guardedWith(window(), Precondition.NO_SETTINGS))
        for (open in listOf("WLAN", "Bluetooth", "VPN", "Netzwerk & Internet", "Network & internet", "Internet")) {
            assertNull(open, guardedWith(window(titles = listOf(open)), Precondition.NO_SETTINGS))
        }
        assertEquals("a specific rule still names the screen", Screen.PRIVATE_DNS,
            guardedWith(window(titles = listOf("Privates DNS")), Precondition.NO_SETTINGS))
    }

    @Test
    fun notificationAccessOnlyWhileClaustrumHasIt() {
        val list = window(titles = listOf("Zugriff auf Benachrichtigungen"))
        assertEquals(Screen.NOTIFICATION_ACCESS, guardedWith(list, Precondition.LISTENER_ENABLED))
        assertNull("the way to switch it on", guardedWith(list))
        val page = window(texts = listOf("Claustrum", "Benachrichtigungszugriff zulassen"))
        assertEquals(Screen.NOTIFICATION_ACCESS_SELF, guardedWith(page, Precondition.LISTENER_ENABLED))
        assertNull(guardedWith(window(texts = listOf("Signal", "Benachrichtigungszugriff zulassen")), Precondition.LISTENER_ENABLED))
    }

    @Test
    fun locationPermissionPageOnlyOnceAllowedAllTheTime() {
        val page = window(pkg = DetectionRules.PERMISSION_CONTROLLERS.first(), texts = listOf("Claustrum", "Standortzugriff für diese App"))
        assertEquals(Screen.PERMISSION_SELF, guardedWith(page, Precondition.LOCATION_GRANTED))
        assertNull("the way to allow it", guardedWith(page))
    }

    @Test
    fun guardPackagesFollowTheExtras() {
        val none = DetectionRules.guardPackages { false }
        assertTrue(settings in none)
        assertTrue(installer in none)
        assertFalse("the launcher only for Recents", "com.android.launcher3" in none)
        assertFalse("stores only for installs", "com.aurora.store" in none)
        val all = DetectionRules.guardPackages { true }
        assertTrue("com.android.launcher3" in all)
        assertTrue("com.aurora.store" in all)
    }

    @Test
    fun browsersAreKnownByPackage() {
        assertEquals("Vanadium", DetectionRules.browser("app.vanadium.browser")?.name)
        assertEquals("Firefox", DetectionRules.browser("org.mozilla.fennec_fdroid")?.name)
        assertNull(DetectionRules.browser("com.duckduckgo.mobile.android"))
    }
}
