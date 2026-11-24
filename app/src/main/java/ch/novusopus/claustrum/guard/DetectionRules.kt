package ch.novusopus.claustrum.guard

/*
 * EVERY rule that recognises a screen of another app lives in this file:
 * the Settings pages the guard keeps closed while locked, the pages that are
 * never touched, and (for Phase B) the browsers' address bars. Nothing
 * else in Claustrum knows a Settings class, view ID or title.
 *
 * How a window is recognised, in this order (first hit wins):
 *   1. package + class: the window's package, and the class named by the
 *      last "window state changed" event for that window (an Activity or
 *      dialog class). Exact and language-independent, but Settings shows
 *      most pages inside the generic SubSettings, so this only works for
 *      dedicated activities.
 *   2. view IDs: a resource ID that exists only on that screen, e.g. the
 *      Private DNS dialog's radio buttons. Language-independent.
 *   3. titles: the window title or the text of the state-change event,
 *      in German and English, compared whole and ignoring case. The fallback,
 *      for Compose pages (no view IDs) and pages inside SubSettings.
 *   4. textContains: some text on screen contains one of these (any case).
 * A rule matches when its package matches, one of 1–4 hits, and every
 * entry of [ScreenRule.alsoTexts] appears on screen as a whole word. [SELF]
 * stands for Claustrum's own name ("Claustrum", or "Claustrum Debug").
 *
 * Android versions and GrapheneOS releases move these around. Calibrate on
 * the phone with the Inspector (debug build › Einstellungen › Inspector):
 * it logs package, class, titles, view IDs and texts of every window to
 * logcat (tag ClaustrumInspector) and shows them in the app.
 */

/** Placeholder for Claustrum's own label in titles and texts. */
const val SELF = "\u0000self"

enum class Screen(val label: String) {
    PRIVATE_DNS("Private DNS"),
    ACCESSIBILITY("Bedienungshilfen"),
    ACCESSIBILITY_SELF("Bedienungshilfe Claustrum"),
    DEVICE_ADMIN("Geräteadministratoren"),
    DEVICE_ADMIN_SELF("Geräteadministrator Claustrum"),
    APP_INFO_SELF("App-Info Claustrum"),
    UNINSTALL_SELF("Claustrum deinstallieren"),
    DEVELOPER_OPTIONS("Entwickleroptionen"),
    DATE_TIME("Datum & Uhrzeit"),

    // Never guarded, never blocked.
    WIFI("WLAN"),
    BLUETOOTH("Bluetooth"),
    VPN("VPN"),
}

/** Extra state a rule may depend on. */
enum class Precondition { ALWAYS, ADMIN_ACTIVE }

class ScreenRule(
    val screen: Screen,
    val packages: Set<String>,
    val classes: Set<String> = emptySet(),
    /** Full IDs ("com.android.settings:id/x"), or ":id/x" for that name in any package. */
    val ids: Set<String> = emptySet(),
    /** A node with this ID showing exactly this text (SELF allowed). */
    val idTexts: Map<String, String> = emptyMap(),
    val titles: Set<String> = emptySet(),
    val textContains: Set<String> = emptySet(),
    val alsoTexts: Set<String> = emptySet(),
    val onlyWhile: Precondition = Precondition.ALWAYS,
)

/** Phase B: where a browser shows the address. Logged by the Inspector already. */
class BrowserRule(val name: String, val packages: Set<String>, val urlBarIds: Set<String>)

object DetectionRules {
    const val SETTINGS = "com.android.settings"
    val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")
    val PERMISSION_CONTROLLERS = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")

    /** Wi-Fi, Bluetooth and VPN stay reachable no matter what. Checked before [GUARDED]. */
    val ALWAYS_ALLOWED = listOf(
        ScreenRule(
            Screen.WIFI, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$WifiSettingsActivity",
                "com.android.settings.Settings\$NetworkProviderSettingsActivity",
                "com.android.settings.wifi.WifiPickerActivity",
            ),
            // "Wi‑Fi" with a non-breaking hyphen is how AOSP spells it.
            titles = setOf("Wi-Fi", "Wi‑Fi", "WLAN", "Internet"),
        ),
        ScreenRule(
            Screen.BLUETOOTH, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$BluetoothSettingsActivity",
                "com.android.settings.Settings\$ConnectedDeviceDashboardActivity",
            ),
            titles = setOf("Bluetooth", "Connected devices", "Verbundene Geräte", "Pair new device", "Neues Gerät koppeln"),
        ),
        ScreenRule(
            Screen.VPN, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$VpnSettingsActivity"),
            titles = setOf("VPN"),
        ),
    )

    /** Closed while locked: bounced to the home screen with "Gesperrt – Code nötig". */
    val GUARDED = listOf(
        // Settings › Network & internet › Private DNS: a dialog on most versions.
        ScreenRule(
            Screen.PRIVATE_DNS, setOf(SETTINGS),
            classes = setOf("com.android.settings.network.PrivateDnsModeDialogActivity"),
            ids = setOf(
                "$SETTINGS:id/private_dns_mode_off",
                "$SETTINGS:id/private_dns_mode_opportunistic",
                "$SETTINGS:id/private_dns_mode_provider",
                "$SETTINGS:id/private_dns_mode_provider_hostname",
            ),
            titles = setOf("Private DNS", "Privates DNS", "Privater DNS"),
        ),
        // Accessibility: the overview (from which Claustrum's service can be switched off) …
        ScreenRule(
            Screen.ACCESSIBILITY, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$AccessibilitySettingsActivity",
                "com.android.settings.accessibility.AccessibilitySettingsActivity",
            ),
            titles = setOf("Accessibility", "Bedienungshilfen", "Barrierefreiheit"),
        ),
        // … and Claustrum's own page in it (also reachable by deep link). Its title is the service's label.
        ScreenRule(
            Screen.ACCESSIBILITY_SELF, setOf(SETTINGS),
            classes = setOf("com.android.settings.accessibility.AccessibilityDetailsSettingsActivity"),
            titles = setOf(SELF),
        ),
        // Device admin apps: the list …
        ScreenRule(
            Screen.DEVICE_ADMIN, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$DeviceAdminSettingsActivity"),
            titles = setOf(
                "Device admin apps", "Device administrators", "Geräteadministrator-Apps",
                "Apps zur Geräteverwaltung", "Geräteadministratoren",
            ),
        ),
        // … and the page that deactivates Claustrum. Only while Claustrum is
        // admin: if it isn't, the same page is the way to activate it again.
        ScreenRule(
            Screen.DEVICE_ADMIN_SELF, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                "com.android.settings.DeviceAdminAdd",
            ),
            alsoTexts = setOf(SELF),
            onlyWhile = Precondition.ADMIN_ACTIVE,
        ),
        // Claustrum's App info (force stop, uninstall) and its sub-pages with
        // the app header (storage: clear data). Classic pages carry the header
        // ID; the Compose ones (Android 14+) only the title and the name.
        ScreenRule(
            Screen.APP_INFO_SELF, setOf(SETTINGS) + PERMISSION_CONTROLLERS,
            idTexts = mapOf(":id/entity_header_title" to SELF),
            titles = setOf(
                "App info", "App-Info", "App-Infos", "App-Informationen",
                "Storage & cache", "Storage and cache", "Speicher & Cache", "Speicher und Cache",
                "App permissions", "App-Berechtigungen",
            ),
            alsoTexts = setOf(SELF),
        ),
        // The uninstall prompt for Claustrum (from the launcher, an app store or App info).
        // Device admin already makes Android refuse it; this keeps the prompt from showing.
        ScreenRule(
            Screen.UNINSTALL_SELF, INSTALLERS,
            textContains = setOf("uninstall", "deinstallieren"),
            alsoTexts = setOf(SELF),
        ),
        ScreenRule(
            Screen.DEVELOPER_OPTIONS, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity",
                "com.android.settings.Settings\$DevelopmentSettingsActivity",
                "com.android.settings.Settings\$WirelessDebuggingActivity",
                "com.android.settings.development.DevelopmentSettingsDashboardActivity",
            ),
            titles = setOf(
                "Developer options", "Entwickleroptionen",
                "Wireless debugging", "Debugging über WLAN", "Kabelloses Debugging",
            ),
        ),
        // Beyond the spec's list: moving the clock would end time windows and reset usage limits.
        ScreenRule(
            Screen.DATE_TIME, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$DateTimeSettingsActivity"),
            titles = setOf("Date & time", "Date and time", "Datum & Uhrzeit", "Datum und Uhrzeit"),
        ),
    )

    /** Phase B (website blocking); the Inspector logs these fields now, for calibration. */
    val BROWSERS = listOf(
        BrowserRule("Vanadium", setOf("app.vanadium.browser"), setOf(":id/url_bar")),
        BrowserRule("Brave", setOf("com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly"), setOf(":id/url_bar")),
        BrowserRule(
            "Chromium",
            setOf(
                "org.chromium.chrome", "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
                "org.cromite.cromite", "org.bromite.bromite", "com.kiwibrowser.browser",
                "com.vivaldi.browser", "com.microsoft.emmx",
            ),
            setOf(":id/url_bar"),
        ),
        BrowserRule(
            "Firefox",
            setOf(
                "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus",
                "org.mozilla.fennec_fdroid", "us.spotco.fennec_dos", "io.github.forkmaintainers.iceraven",
                "org.ironfoxoss.ironfox", "org.torproject.torbrowser",
            ),
            setOf(":id/mozac_browser_toolbar_url_view", ":id/mozac_browser_toolbar_edit_url_view", ":id/url_bar_title"),
        ),
    )

    /** Packages whose window contents the guard reads while locked. Everything else it only sees as "app X in front". */
    val GUARD_PACKAGES: Set<String> = GUARDED.flatMap { it.packages }.toSet()

    /** Everything any rule looks at, browsers included. */
    val WATCHED: Set<String> =
        (ALWAYS_ALLOWED + GUARDED).flatMap { it.packages }.toSet() + BROWSERS.flatMap { it.packages }
}
