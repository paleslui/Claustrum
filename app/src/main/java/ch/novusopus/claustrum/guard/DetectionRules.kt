package ch.novusopus.claustrum.guard

/*
 * EVERY rule that recognises a screen of another app lives in this file:
 * the Settings pages the guard keeps closed while locked, the pages that are
 * never touched, the install, uninstall and Recents screens of Strict
 * Mode's extras, and the browsers' address bars. Nothing else in Claustrum
 * knows a Settings class, view ID or title.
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
 *   4. textContains: some text on screen contains one of these (any case);
 *      exactTexts: some text on screen is exactly one of these (a button).
 *   ([ScreenRule.anyScreen]: every window of the package, for "all of Settings".)
 * View IDs count only on nodes visible to the user, so a view kept hidden
 * in the background (the launcher's overview buttons) doesn't match.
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
    NOTIFICATION_ACCESS("Benachrichtigungszugriff"),
    NOTIFICATION_ACCESS_SELF("Benachrichtigungszugriff Claustrum"),
    PERMISSION_SELF("Berechtigung Claustrum"),

    // Strict Mode's extras.
    INSTALL_PROMPT("App installieren"),
    STORE_INSTALL("App-Store: Installieren"),
    UNINSTALL_ANY("App deinstallieren"),
    RECENTS("Übersicht"),
    SETTINGS_ALL("Einstellungen"),

    // Never guarded, never blocked.
    WIFI("WLAN"),
    BLUETOOTH("Bluetooth"),
    VPN("VPN"),
    NETWORK("Netzwerk & Internet"),
}

/** Extra state a rule may depend on. */
enum class Precondition {
    ALWAYS,
    /** Claustrum is device admin (otherwise its admin page is the way to activate it again). */
    ADMIN_ACTIVE,
    /** Claustrum's notification listener is switched on (otherwise its page is the way to switch it on). */
    LISTENER_ENABLED,
    /** Claustrum may use the location all the time (otherwise its permission page is the way to allow that). */
    LOCATION_GRANTED,
    // Strict Mode's extras, each while switched on.
    NO_INSTALL,
    NO_UNINSTALL,
    NO_RECENTS,
    NO_SETTINGS,
}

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
    /** Some text on screen is exactly this (ignoring case and surrounding space). */
    val exactTexts: Set<String> = emptySet(),
    val alsoTexts: Set<String> = emptySet(),
    /** Every window of [packages] matches (still after [DetectionRules.ALWAYS_ALLOWED]). */
    val anyScreen: Boolean = false,
    val onlyWhile: Precondition = Precondition.ALWAYS,
)

/**
 * Where a browser shows the address: the first of [urlBarIds] that is on
 * screen. Its text is the address while the bar isn't being edited (often
 * without "https://" and "www."), or what's being typed into it.
 */
class BrowserRule(val name: String, val packages: Set<String>, val urlBarIds: List<String>)

object DetectionRules {
    const val SETTINGS = "com.android.settings"
    val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")
    val PERMISSION_CONTROLLERS = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")

    /** Recents is the system launcher's (Quickstep), even with another launcher as the default. */
    val RECENTS_PROVIDERS = setOf("com.android.launcher3", "com.google.android.apps.nexuslauncher")

    /**
     * App stores. GrapheneOS's Apps and Play may install without the system's
     * prompt, so their own "Install" button is what's guarded; for the
     * others it's an extra layer on top of the prompt.
     */
    val STORES = setOf(
        "app.grapheneos.apps", "com.android.vending", "com.aurora.store", "org.fdroid.fdroid", "org.fdroid.basic",
        "com.looker.droidify", "com.machiav3lli.fdroid", "app.accrescent.client", "dev.imranr.obtainium",
    )

    /** Wi-Fi, Bluetooth and VPN stay reachable no matter what. Checked before [GUARDED]. */
    val ALWAYS_ALLOWED = listOf(
        ScreenRule(
            Screen.WIFI, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$WifiSettingsActivity",
                "com.android.settings.Settings\$NetworkProviderSettingsActivity",
                "com.android.settings.wifi.WifiPickerActivity",
                // Joining a network: the password dialog (also from quick settings), QR codes.
                "com.android.settings.wifi.WifiDialogActivity",
                "com.android.settings.wifi.dpp.WifiDppConfiguratorActivity",
                "com.android.settings.wifi.dpp.WifiDppEnrolleeActivity",
            ),
            // The password dialog's fields, wherever it opens.
            ids = setOf("$SETTINGS:id/password", "$SETTINGS:id/wifi_advanced_togglebox"),
            // "Wi‑Fi" with a non-breaking hyphen is how AOSP spells it.
            titles = setOf("Wi-Fi", "Wi‑Fi", "WLAN", "Internet"),
        ),
        ScreenRule(
            Screen.BLUETOOTH, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$BluetoothSettingsActivity",
                "com.android.settings.Settings\$ConnectedDeviceDashboardActivity",
                // Pairing a device.
                "com.android.settings.bluetooth.BluetoothPairingDialog",
                "com.android.settings.bluetooth.BluetoothPermissionActivity",
            ),
            ids = setOf("$SETTINGS:id/pairing_code_message", "$SETTINGS:id/pin_values_hint"),
            titles = setOf("Bluetooth", "Connected devices", "Verbundene Geräte", "Pair new device", "Neues Gerät koppeln"),
        ),
        ScreenRule(
            Screen.VPN, setOf(SETTINGS),
            classes = setOf(
                "com.android.settings.Settings\$VpnSettingsActivity",
                "com.android.settings.vpn2.ConfigDialog",
                "com.android.settings.vpn2.AppDialog",
            ),
            titles = setOf("VPN"),
        ),
        // The way to Wi-Fi and VPN when all of Settings is closed. Private DNS opens as a dialog,
        // a window of its own, so allowing this page doesn't open it.
        ScreenRule(
            Screen.NETWORK, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$NetworkDashboardActivity"),
            titles = setOf("Network & internet", "Network and internet", "Netzwerk & Internet", "Netzwerk und Internet"),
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
        // Notification access, from which Claustrum's notification blocking can be switched off: the list …
        ScreenRule(
            Screen.NOTIFICATION_ACCESS, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$NotificationAccessSettingsActivity"),
            titles = setOf(
                "Notification access", "Device & app notifications", "Device and app notifications",
                "Zugriff auf Benachrichtigungen", "Benachrichtigungszugriff",
                "Benachrichtigungen auf Geräten und in Apps", "Geräte- und App-Benachrichtigungen",
            ),
            onlyWhile = Precondition.LISTENER_ENABLED,
        ),
        // … and Claustrum's page in it. Only while it's on: otherwise this is the way to switch it on.
        ScreenRule(
            Screen.NOTIFICATION_ACCESS_SELF, setOf(SETTINGS),
            classes = setOf("com.android.settings.Settings\$NotificationAccessDetailsActivity"),
            textContains = setOf("notification access", "Benachrichtigungszugriff", "Zugriff auf Benachrichtigungen"),
            alsoTexts = setOf(SELF),
            onlyWhile = Precondition.LISTENER_ENABLED,
        ),
        // One of Claustrum's permissions (location: "Allow all the time" off makes places unknown).
        // Only once it's allowed all the time: until then this page is the way to allow it.
        ScreenRule(
            Screen.PERMISSION_SELF, PERMISSION_CONTROLLERS,
            textContains = setOf("access for this app", "Zugriff für diese App", "Standortzugriff", "location permission", "Standortberechtigung"),
            alsoTexts = setOf(SELF),
            onlyWhile = Precondition.LOCATION_GRANTED,
        ),

        // Strict Mode's extras.

        // The system's prompt for a new app. An update ("update this app") stays allowed.
        ScreenRule(
            Screen.INSTALL_PROMPT, INSTALLERS,
            textContains = setOf("install this app", "diese App installieren"),
            onlyWhile = Precondition.NO_INSTALL,
        ),
        // A store showing an "Install" button (an app's page; "Update" and "Open" stay).
        ScreenRule(
            Screen.STORE_INSTALL, STORES,
            exactTexts = setOf("Install", "Installieren"),
            onlyWhile = Precondition.NO_INSTALL,
        ),
        // The system's uninstall prompt for any app (from the launcher, App info or a store).
        ScreenRule(
            Screen.UNINSTALL_ANY, INSTALLERS,
            textContains = setOf("uninstall", "deinstallieren"),
            onlyWhile = Precondition.NO_UNINSTALL,
        ),
        // Recents: Quickstep's own activity (with another default launcher) or the overview's
        // buttons, which are only visible there.
        ScreenRule(
            Screen.RECENTS, RECENTS_PROVIDERS,
            classes = setOf("com.android.quickstep.RecentsActivity"),
            ids = setOf(":id/overview_actions_view", ":id/clear_all", ":id/action_screenshot"),
            onlyWhile = Precondition.NO_RECENTS,
        ),
        // Everything else in Settings (Wi-Fi, Bluetooth, VPN and the network page stay open).
        ScreenRule(Screen.SETTINGS_ALL, setOf(SETTINGS), anyScreen = true, onlyWhile = Precondition.NO_SETTINGS),
    )

    /**
     * The browsers whose address Claustrum reads, for website and keyword
     * blocking. Any other browser is "unsupported" (a schedule may block it
     * as an app). Only browsers whose address bar is known belong here: one
     * listed wrongly would escape both.
     */
    val BROWSERS = listOf(
        BrowserRule("Vanadium", setOf("app.vanadium.browser"), listOf(":id/url_bar")),
        BrowserRule("Brave", setOf("com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly"), listOf(":id/url_bar")),
        BrowserRule(
            "Chromium",
            setOf(
                "org.chromium.chrome", "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
                "org.cromite.cromite", "org.bromite.bromite", "com.kiwibrowser.browser",
                "com.vivaldi.browser", "com.microsoft.emmx",
            ),
            listOf(":id/url_bar"),
        ),
        BrowserRule(
            "Firefox",
            setOf(
                "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus",
                "org.mozilla.fennec_fdroid", "us.spotco.fennec_dos", "io.github.forkmaintainers.iceraven",
                "org.ironfoxoss.ironfox", "org.torproject.torbrowser",
            ),
            listOf(":id/mozac_browser_toolbar_url_view", ":id/mozac_browser_toolbar_edit_url_view", ":id/url_bar_title"),
        ),
    )

    val BROWSER_PACKAGES: Set<String> = BROWSERS.flatMapTo(mutableSetOf()) { it.packages }

    fun browser(pkg: String): BrowserRule? = BROWSERS.firstOrNull { pkg in it.packages }

    /**
     * Packages whose window contents the guard reads while locked, given
     * which of Strict Mode's extras are on ([extra]). Everything else it
     * only sees as "app X in front" (and browsers, for their address bar).
     */
    fun guardPackages(extra: (Precondition) -> Boolean): Set<String> =
        GUARDED.filter { it.onlyWhile !in EXTRAS || extra(it.onlyWhile) }.flatMapTo(mutableSetOf()) { it.packages }

    /** Preconditions that are Strict Mode's extras. */
    val EXTRAS = setOf(Precondition.NO_INSTALL, Precondition.NO_UNINSTALL, Precondition.NO_RECENTS, Precondition.NO_SETTINGS)

    /** Everything any rule looks at, browsers included: what the Inspector logs. */
    val WATCHED: Set<String> =
        (ALWAYS_ALLOWED + GUARDED).flatMap { it.packages }.toSet() + BROWSER_PACKAGES
}
