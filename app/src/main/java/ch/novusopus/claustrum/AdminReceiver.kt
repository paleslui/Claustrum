package ch.novusopus.claustrum

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * Device admin. In Guard mode a plain admin, activated during setup: while it
 * is active Android refuses to uninstall Claustrum, and the page that would
 * deactivate it is guarded while locked. In device-owner mode it is the
 * device-owner component (`dpm set-device-owner <package>/.AdminReceiver`).
 */
class AdminReceiver : DeviceAdminReceiver() {
    /** Just became admin (or device owner): if setup is already done, lock right away. */
    override fun onEnabled(context: Context, intent: Intent) {
        Locker.reconcileAsync(this, context)
    }

    /** Shown on the deactivation page (which is only reachable while unlocked). */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        context.getString(R.string.admin_disable_warning)
}
