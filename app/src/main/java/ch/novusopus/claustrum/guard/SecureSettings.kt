package ch.novusopus.claustrum.guard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.provider.Settings
import android.util.Log
import ch.novusopus.claustrum.ClaustrumGuard

/**
 * System settings Claustrum reads, and in Guard mode writes, without being
 * device owner. Writing needs WRITE_SECURE_SETTINGS, which only ADB can
 * grant ([grantCommand]); without it Claustrum still reads and reports.
 */
object SecureSettings {
    private const val TAG = "Claustrum"

    // Settings.Global.PRIVATE_DNS_MODE / PRIVATE_DNS_SPECIFIER are @hide (but readable); these are their names.
    const val PRIVATE_DNS_MODE = "private_dns_mode"
    const val PRIVATE_DNS_SPECIFIER = "private_dns_specifier"
    const val MODE_HOSTNAME = "hostname"

    fun grantCommand(context: Context) =
        "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    fun canWrite(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Private DNS as configured: mode ("off", "opportunistic", "hostname") and host. Null if unreadable. */
    data class PrivateDns(val mode: String?, val host: String?)

    fun privateDns(context: Context): PrivateDns? = try {
        val resolver = context.contentResolver
        PrivateDns(Settings.Global.getString(resolver, PRIVATE_DNS_MODE), Settings.Global.getString(resolver, PRIVATE_DNS_SPECIFIER))
    } catch (e: SecurityException) {
        null
    }

    fun isPrivateDnsSetTo(context: Context, host: String): Boolean {
        val dns = privateDns(context) ?: return activeDnsServer(context).equals(host, ignoreCase = true)
        return dns.mode == MODE_HOSTNAME && host.equals(dns.host, ignoreCase = true)
    }

    /** The Private DNS server the active network uses right now (null: none, or no network). */
    fun activeDnsServer(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName
        } catch (e: SecurityException) {
            null
        }
    }

    /**
     * Puts Private DNS on [host] in strict mode. Specifier first, then the
     * mode, so there's never a moment with "hostname" and the wrong host.
     * Read back, since a refused write can pass silently.
     */
    fun setPrivateDns(context: Context, host: String): Boolean {
        if (!canWrite(context)) return false
        // Only ever a NextDNS hostname, whatever handed it in: this is a system-wide setting.
        if (ch.novusopus.claustrum.Hostname.normalize(host) != host) return false
        return try {
            val resolver = context.contentResolver
            Settings.Global.putString(resolver, PRIVATE_DNS_SPECIFIER, host)
            Settings.Global.putString(resolver, PRIVATE_DNS_MODE, MODE_HOSTNAME)
            isPrivateDnsSetTo(context, host)
        } catch (e: RuntimeException) {
            Log.e(TAG, "writing Private DNS failed", e)
            false
        }
    }

    /** Claustrum's accessibility service is switched on in Settings (whether or not it runs yet). */
    fun guardEnabled(context: Context): Boolean {
        val enabled = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        } catch (e: SecurityException) {
            null
        } ?: return false
        val me = ClaustrumGuard.component(context)
        return enabled.split(':').any { entry ->
            entry.equals(me.flattenToString(), ignoreCase = true) || entry.equals(me.flattenToShortString(), ignoreCase = true)
        }
    }

    /**
     * Switches the service back on after something switched it off (Safe
     * Mode can). Only possible with WRITE_SECURE_SETTINGS; true if it's on now.
     */
    fun enableGuard(context: Context): Boolean {
        if (guardEnabled(context)) return true
        if (!canWrite(context)) return false
        return try {
            val resolver = context.contentResolver
            val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val entries = current.split(':').filter { it.isNotBlank() } + ClaustrumGuard.component(context).flattenToString()
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, entries.joinToString(":"))
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            guardEnabled(context)
        } catch (e: RuntimeException) {
            Log.e(TAG, "re-enabling the accessibility service failed", e)
            false
        }
    }
}
