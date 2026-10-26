package ch.novusopus.claustrum

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Our own alarms (not exported): the relock at the end of the unlock window,
 * and retries of a Private DNS change that failed. Both just reconcile —
 * which relocks only if the window really is over.
 */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Locker.ACTION_RELOCK || intent.action == Locker.ACTION_RETRY_DNS) {
            Locker.reconcileAsync(this, context)
        }
    }
}
