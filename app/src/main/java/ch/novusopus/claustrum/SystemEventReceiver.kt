package ch.novusopus.claustrum

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Reboots and updates both drop the app's alarms. Reconcile afterwards:
 * relock if the unlock window is over, otherwise re-arm its relock alarm.
 */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                Locker.reconcileAsync(this, context)
        }
    }
}
