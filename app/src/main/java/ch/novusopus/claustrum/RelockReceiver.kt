package ch.novusopus.claustrum

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Our own alarms (not exported): the relock at the end of the unlock window,
 * retries of a Private DNS change that failed, the periodic check while
 * locked, and the end of a cooldown after a correct code. All just
 * reconcile, which relocks only if the window is over and unlocks once a
 * cooldown is.
 */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Locker.ACTION_RELOCK, Locker.ACTION_RETRY_DNS, Locker.ACTION_CHECK, Locker.ACTION_UNLOCK_DUE ->
                Locker.reconcileAsync(this, context)
        }
    }
}
