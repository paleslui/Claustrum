package ch.novusopus.claustrum.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import ch.novusopus.claustrum.MainActivity
import ch.novusopus.claustrum.R

/** Claustrum's notifications: limits, the guard, the unlock after a cooldown. Nothing is stored or sent anywhere. */
object Notifier {
    private const val LIMITS = "limits"
    private const val GUARD = "guard"
    private const val UNLOCK = "unlock"
    private const val GUARD_OFF_ID = 1
    private const val UNLOCK_ID = 2
    private const val LIMIT_ID_BASE = 1000

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(LIMITS, context.getString(R.string.channel_limits), NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(GUARD, context.getString(R.string.channel_guard), NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(UNLOCK, context.getString(R.string.channel_unlock), NotificationManager.IMPORTANCE_HIGH)
        )
    }

    /** The cooldown after a correct code is over: unlocked. */
    fun unlocked(context: Context) {
        channels(context)
        post(context, UNLOCK_ID, UNLOCK, context.getString(R.string.unlocked_title), context.getString(R.string.unlocked_text))
    }

    /** The cooldown is over, but the charger or a schedule doesn't allow the unlock any more. */
    fun unlockRefused(context: Context, why: String) {
        channels(context)
        post(context, UNLOCK_ID, UNLOCK, context.getString(R.string.unlock_refused_title), why)
    }

    /** One minute before a usage limit runs out. */
    fun limitEndingSoon(context: Context, scheduleId: String, name: String, at: String) {
        channels(context)
        post(context, LIMIT_ID_BASE + (scheduleId.hashCode() and 0xFFFF), LIMITS,
            context.getString(R.string.limit_warning_title),
            context.getString(R.string.limit_warning_text, name, at))
    }

    /** The guard isn't running although Claustrum is set up. */
    fun guardOff(context: Context) {
        channels(context)
        post(context, GUARD_OFF_ID, GUARD,
            context.getString(R.string.guard_off_title),
            context.getString(R.string.guard_off_text), ongoing = true)
    }

    fun cancelGuardOff(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(GUARD_OFF_ID)
    }

    private fun post(context: Context, id: Int, channel: String, title: String, text: String, ongoing: Boolean = false) {
        // The debug build on a real phone switched itself off on purpose: no "guard is off" alarms.
        if (TestBuild.refusedHere(context)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(!ongoing)
            .setOngoing(ongoing)
            .setCategory(if (ongoing) Notification.CATEGORY_ERROR else Notification.CATEGORY_REMINDER)
            .build()
        try {
            nm.notify(id, notification)
        } catch (e: SecurityException) {
            // Notifications not allowed: the health screen says so.
        }
    }
}
