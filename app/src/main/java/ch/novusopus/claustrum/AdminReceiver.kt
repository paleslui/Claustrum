package ch.novusopus.claustrum

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/** The device-owner component (`dpm set-device-owner <package>/.AdminReceiver`). */
class AdminReceiver : DeviceAdminReceiver() {
    /** Just became device owner: if setup is already done, lock right away. */
    override fun onEnabled(context: Context, intent: Intent) {
        Locker.reconcileAsync(this, context)
    }
}
