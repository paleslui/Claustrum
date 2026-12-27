package ch.novusopus.claustrum.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import ch.novusopus.claustrum.block.Targets

/** The apps on the phone, as far as blocking is concerned. Cached briefly; package changes invalidate. */
object Apps {
    private const val CACHE_MS = 60_000L

    /**
     * Never blocked, whatever a schedule lists: Claustrum, the phone and
     * emergency apps, the system UI, the keyboard and launcher in use
     * ([computeNeverBlock]) and Proton VPN.
     * Settings itself isn't blocked as an app either (in Phase A); its
     * sensitive pages are guarded one by one ([DetectionRules]), and Wi-Fi,
     * Bluetooth and VPN always stay reachable.
     */
    private val NEVER_BLOCK = setOf(
        "ch.novusopus.claustrum", "ch.novusopus.claustrum.debug",
        "android", "com.android.systemui",
        DetectionRules.SETTINGS,
        "com.android.phone", "com.android.dialer", "com.google.android.dialer", "com.android.server.telecom",
        "com.android.emergency", "com.android.cellbroadcastreceiver", "com.google.android.cellbroadcastreceiver",
        "com.android.intentresolver",
        "ch.protonvpn.android",
    ) + DetectionRules.INSTALLERS + DetectionRules.PERMISSION_CONTROLLERS

    data class App(val pkg: String, val label: String)

    @Volatile private var launchable: Set<String>? = null
    @Volatile private var neverBlock: Set<String>? = null
    @Volatile private var browsers: Set<String>? = null
    @Volatile private var readAt = 0L

    fun invalidate() {
        launchable = null
        neverBlock = null
        browsers = null
    }

    fun targets(context: Context) = Targets(launchable(context), neverBlock(context), unsupportedBrowsers(context))

    /** Every app that opens any web address: a browser. */
    fun browsers(context: Context): Set<String> {
        fresh()
        return browsers ?: query(
            context,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE),
        ).also { browsers = it; readAt = SystemClock.elapsedRealtime() }
    }

    /** Browsers whose address bar Claustrum can't read ([DetectionRules.BROWSERS] lists the ones it can). */
    fun unsupportedBrowsers(context: Context): Set<String> =
        browsers(context) - DetectionRules.BROWSER_PACKAGES - neverBlock(context)

    /** Every app that can be the home screen (launchers): not apps anyone "uses", so statistics leave them out. */
    fun homeApps(context: Context): Set<String> =
        query(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    /** Apps with a launcher icon. */
    fun launchable(context: Context): Set<String> {
        fresh()
        return launchable ?: query(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
            .also { launchable = it; readAt = SystemClock.elapsedRealtime() }
    }

    fun neverBlock(context: Context): Set<String> {
        fresh()
        return neverBlock ?: computeNeverBlock(context).also { neverBlock = it; readAt = SystemClock.elapsedRealtime() }
    }

    /** What the app pickers offer: every launchable app that can be blocked, by name. */
    fun pickable(context: Context): List<App> {
        val never = neverBlock(context)
        return launchable(context).filter { it !in never }.map { App(it, label(context, it)) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun label(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun fresh() {
        if (SystemClock.elapsedRealtime() - readAt > CACHE_MS) invalidate()
    }

    /**
     * Any app can declare itself a launcher, a dialer or a keyboard, so only
     * the ones in use are exempt: the default launcher, the default phone app
     * and the current keyboard, plus those that came with the system. A
     * third-party launcher that isn't the default is blocked like any app.
     */
    private fun computeNeverBlock(context: Context): Set<String> {
        val pm = context.packageManager
        val dynamic = mutableSetOf(context.packageName)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        // With no default chosen this is Android's chooser ("android"), which is on the list anyway.
        pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(dynamic::add)
        dynamic += query(context, home, systemOnly = true)
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(dynamic::add)
        dynamic += query(context, Intent(Intent.ACTION_DIAL), systemOnly = true)
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let(ComponentName::unflattenFromString)?.packageName?.let(dynamic::add)
        context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList
            ?.filter { (it.serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
            ?.forEach { dynamic += it.packageName }
        return NEVER_BLOCK + dynamic
    }

    private fun query(context: Context, intent: Intent, systemOnly: Boolean = false): Set<String> =
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .filter { !systemOnly || (it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
}
