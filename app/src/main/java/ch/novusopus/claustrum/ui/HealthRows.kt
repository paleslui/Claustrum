package ch.novusopus.claustrum.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.widget.LinearLayout
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.guard.Health
import ch.novusopus.claustrum.guard.SecureSettings
import ch.novusopus.claustrum.ui.Ui.add

/** The setup checklist: one row per [Health.Check], green or red, with the way to fix it. */
class HealthRows(private val activity: Activity, private val container: LinearLayout) {

    companion object {
        const val NOTIFICATION_REQUEST = 7
    }

    fun render(report: Health.Report) {
        container.removeAllViews()
        for (item in report.items) {
            // Location is asked for only once a schedule needs it.
            if (item.check == Health.Check.LOCATION && !item.required && item.ok != true) continue
            row(item, report)
        }
    }

    private fun row(item: Health.Item, report: Health.Report) {
        val check = item.check
        val mark = when (item.ok) {
            true -> "✓"
            false -> "✗"
            null -> "?"
        }
        val tag = activity.getString(
            when {
                check.required -> R.string.health_required
                item.required -> R.string.health_needed
                else -> R.string.health_optional
            }
        )
        val title = Ui.text(activity, "$mark  ${activity.getString(title(check))}  ($tag)", bold = true).apply {
            when (item.ok) {
                true -> setTextColor(Ui.okColor(activity))
                false -> if (item.required) setTextColor(Ui.errorColor(activity))
                null -> Unit
            }
        }
        container.add(title, topDp = 16)
        val explain = when {
            check == Health.Check.ACCESSIBILITY && item.ok == true && !report.guardRunning ->
                activity.getString(R.string.health_accessibility_not_running)
            check == Health.Check.SECURE_SETTINGS && item.ok == true -> activity.getString(R.string.health_secure_ok)
            else -> activity.getString(explanation(check))
        }
        container.add(Ui.small(activity, explain), topDp = 2)

        if (check == Health.Check.SECURE_SETTINGS && item.ok != true) {
            val command = SecureSettings.grantCommand(activity)
            container.add(Ui.small(activity, command).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            }, topDp = 4)
            container.add(Ui.button(activity, activity.getString(R.string.inspector_copy), borderless = true) {
                activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
            }, wrap = true)
            return
        }
        if (item.ok == true || Health.intent(activity, check) == null) return
        val label = when (check) {
            Health.Check.DEVICE_ADMIN -> R.string.health_activate
            Health.Check.NOTIFICATIONS, Health.Check.USAGE_ACCESS, Health.Check.NOTIFICATION_ACCESS, Health.Check.LOCATION -> R.string.health_allow
            else -> R.string.health_open
        }
        container.add(Ui.button(activity, activity.getString(label)) { open(check) }, topDp = 4, wrap = true)
    }

    private fun open(check: Health.Check) {
        if (check == Health.Check.NOTIFICATIONS &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // After a second refusal Android shows nothing; onPermissionResult then opens the settings page.
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
            return
        }
        openSettings(check)
    }

    /** The settings page for [check], or its fallback. */
    fun openSettings(check: Health.Check) {
        val intent = Health.intent(activity, check) ?: return
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Health.fallback(check)?.let { runCatching { activity.startActivity(it) } }
        }
    }

    private fun title(check: Health.Check) = when (check) {
        Health.Check.RESTRICTED_SETTINGS -> R.string.health_restricted
        Health.Check.ACCESSIBILITY -> R.string.health_accessibility
        Health.Check.DEVICE_ADMIN -> R.string.health_admin
        Health.Check.USAGE_ACCESS -> R.string.health_usage
        Health.Check.NOTIFICATIONS -> R.string.health_notifications
        Health.Check.SECURE_SETTINGS -> R.string.health_secure
        Health.Check.EXACT_ALARMS -> R.string.health_exact
        Health.Check.NOTIFICATION_ACCESS -> R.string.health_listener
        Health.Check.LOCATION -> R.string.health_location
    }

    private fun explanation(check: Health.Check) = when (check) {
        Health.Check.RESTRICTED_SETTINGS -> R.string.health_restricted_explain
        Health.Check.ACCESSIBILITY -> R.string.health_accessibility_explain
        Health.Check.DEVICE_ADMIN -> R.string.health_admin_explain
        Health.Check.USAGE_ACCESS -> R.string.health_usage_explain
        Health.Check.NOTIFICATIONS -> R.string.health_notifications_explain
        Health.Check.SECURE_SETTINGS -> R.string.health_secure_explain
        Health.Check.EXACT_ALARMS -> R.string.health_exact_explain
        Health.Check.NOTIFICATION_ACCESS -> R.string.health_listener_explain
        Health.Check.LOCATION -> R.string.health_location_explain
    }

    /** Names of the required items still red, for the banner. */
    fun problemNames(report: Health.Report) = report.problems.joinToString(", ") { activity.getString(title(it)) }

    /** After the system's notification prompt: if still refused, the settings page is the only way. */
    fun onPermissionResult(granted: Boolean) {
        if (!granted) openSettings(Health.Check.NOTIFICATIONS)
    }
}
