package ch.novusopus.claustrum.guard

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import ch.novusopus.claustrum.block.Targets

/** The apps on the phone, as far as blocking is concerned. Cached briefly; package changes invalidate. */
object Apps {
    private const val CACHE_MS = 60_000L

    /**
     * Never blocked, whatever a schedule lists: Claustrum, the phone and
     * emergency apps, the system UI, keyboards, launchers and Proton VPN.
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
    @Volatile private var readAt = 0L

    fun invalidate() {
        launchable = null
        neverBlock = null
    }

    fun targets(context: Context) = Targets(launchable(context), neverBlock(context))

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

    private fun computeNeverBlock(context: Context): Set<String> {
        val dynamic = mutableSetOf(context.packageName)
        // Every launcher (Recents and the home screen are part of it).
        dynamic += query(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        // The phone app, whichever is set as the default.
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(dynamic::add)
        dynamic += query(context, Intent(Intent.ACTION_DIAL))
        // Keyboards: blocking one would leave nothing to type with.
        context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.forEach { dynamic += it.packageName }
        return NEVER_BLOCK + dynamic
    }

    private fun query(context: Context, intent: Intent): Set<String> =
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
}
