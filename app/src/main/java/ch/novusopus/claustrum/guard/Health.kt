package ch.novusopus.claustrum.guard

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import ch.novusopus.claustrum.ClaustrumGuard
import ch.novusopus.claustrum.ClaustrumNotifications
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R

/**
 * What the guard needs from Android, each item green or red. Setup lists
 * them, the lock only starts once every required one is green, and the
 * health screen keeps showing them afterwards. Some items become required
 * only once a schedule needs them (notification access, location).
 */
object Health {

    enum class Check(val required: Boolean) {
        /** Android 13+: sideloaded apps may only get accessibility after "Allow restricted settings". */
        RESTRICTED_SETTINGS(false),
        ACCESSIBILITY(true),
        DEVICE_ADMIN(true),
        USAGE_ACCESS(true),
        NOTIFICATIONS(true),
        /** Optional: lets Claustrum put Private DNS back and switch the guard back on. ADB only. */
        SECURE_SETTINGS(false),
        EXACT_ALARMS(false),
        /** Needed once a schedule blocks notifications. */
        NOTIFICATION_ACCESS(false),
        /** Needed once a schedule has a place or Wi-Fi condition: location, allowed all the time. */
        LOCATION(false),
    }

    /** [ok] null: Android doesn't say (then the item doesn't block anything). [required]: by itself, or because a schedule needs it. */
    data class Item(val check: Check, val ok: Boolean?, val required: Boolean = check.required)

    data class Report(
        val items: List<Item>,
        /** The service is switched on and connected in this process right now. */
        val guardRunning: Boolean,
        val guardEnabled: Boolean,
        /** The last stretch without the guard (wall times), until acknowledged. */
        val gap: LongRange?,
        val offSince: Long?,
    ) {
        val requiredOk: Boolean get() = items.all { !it.required || it.ok != false }
        val problems: List<Check> get() = items.filter { it.required && it.ok == false }.map { it.check }
    }

    fun check(context: Context): Report {
        val enabled = SecureSettings.guardEnabled(context)
        val store = ch.novusopus.claustrum.Store(context)
        val rules = RulesStore.get(context)
        val items = Check.entries.map { check ->
            val needed = when (check) {
                Check.NOTIFICATION_ACCESS -> rules.blocksNotifications
                Check.LOCATION -> rules.needsLocation || rules.needsWifi
                else -> false
            }
            Item(check, ok(context, check, enabled), check.required || needed)
        }
        return Report(items, ClaustrumGuard.running, enabled, store.guardGap, store.guardOffSince)
    }

    /** Claustrum's notification listener is switched on in Settings. */
    fun listenerEnabled(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, ClaustrumNotifications::class.java))

    fun requiredOk(context: Context) = check(context).requiredOk

    private fun ok(context: Context, check: Check, guardEnabled: Boolean): Boolean? = when (check) {
        Check.RESTRICTED_SETTINGS -> if (guardEnabled) true else restrictedSettingsAllowed(context)
        Check.ACCESSIBILITY -> guardEnabled
        // A device owner is an active admin anyway.
        Check.DEVICE_ADMIN -> context.getSystemService(DevicePolicyManager::class.java).isAdminActive(Locker.admin(context))
        Check.USAGE_ACCESS -> opAllowed(context, AppOpsManager.OPSTR_GET_USAGE_STATS)
        Check.NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        Check.SECURE_SETTINGS -> SecureSettings.canWrite(context)
        Check.EXACT_ALARMS -> context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        Check.NOTIFICATION_ACCESS -> listenerEnabled(context)
        // Wi-Fi names need the location switched on too.
        Check.LOCATION -> Signals.hasBackgroundLocation(context) && Signals.locationEnabled(context)
    }

    /**
     * Android has no public call for this. The app-op behind it is read by
     * name; if this Android doesn't know the name, the answer is "unknown".
     */
    private fun restrictedSettingsAllowed(context: Context): Boolean? = try {
        opAllowed(context, "android:access_restricted_settings")
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: SecurityException) {
        // Reading this op for ourselves needs a privileged permission on some
        // builds (seen on GrapheneOS): the answer is "unknown", not a crash.
        null
    }

    private fun opAllowed(context: Context, op: String): Boolean {
        val mode = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(op, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Where to fix [check]; null if only ADB can (WRITE_SECURE_SETTINGS) or nothing needs doing. */
    fun intent(context: Context, check: Check): Intent? {
        val pkg = Uri.fromParts("package", context.packageName, null)
        return when (check) {
            Check.RESTRICTED_SETTINGS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
            // Claustrum's own page there can't be deep-linked by an ordinary app.
            Check.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            Check.DEVICE_ADMIN -> Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, Locker.admin(context))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.admin_explanation))
            Check.USAGE_ACCESS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, pkg)
            Check.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            Check.NOTIFICATION_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, ClaustrumNotifications::class.java).flattenToString())
            // The permission itself is asked for in the schedule editor; here: its page, or the location switch.
            Check.LOCATION -> if (Signals.hasBackgroundLocation(context)) {
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
            }
            Check.SECURE_SETTINGS, Check.EXACT_ALARMS -> null
        }
    }

    /** Fallbacks for deep links an Android version doesn't take. */
    fun fallback(check: Check): Intent? = when (check) {
        Check.USAGE_ACCESS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        Check.NOTIFICATION_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        else -> null
    }
}
