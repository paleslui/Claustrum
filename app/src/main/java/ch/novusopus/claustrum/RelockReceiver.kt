package ch.novusopus.claustrum

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Our own alarms (not exported): the relock at the end of the unlock window,
 * retries of a Private DNS change that failed, and the periodic check while
 * locked. All just reconcile, which relocks only if the window is over.
 */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Locker.ACTION_RELOCK, Locker.ACTION_RETRY_DNS, Locker.ACTION_CHECK ->
                Locker.reconcileAsync(this, context)
        }
    }
}
