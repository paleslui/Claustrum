package ch.novusopus.claustrum

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import ch.novusopus.claustrum.guard.TestBuild
import ch.novusopus.claustrum.block.Engine
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.guard.Signals
import ch.novusopus.claustrum.guard.Usage
import java.time.ZonedDateTime

/**
 * Notification blocking: while locked, dismisses the notifications of apps
 * a schedule with "block notifications" applies to, as they arrive and
 * (once a minute, and whenever the rules or the surroundings change) those
 * already there. Nothing of a notification is kept but the count per app
 * and hour. Ongoing notifications (calls, media, a running service) can't
 * be dismissed by anyone and stay. Its class name is stored in Settings as
 * the enabled listener: it must never change.
 */
class ClaustrumNotifications : NotificationListenerService() {

    companion object {
        private const val SWEEP_MS = 60_000L

        fun component(context: Context) = ComponentName(context, ClaustrumNotifications::class.java)
    }

    private val main = Handler(Looper.getMainLooper())
    private var connected = false
    private lateinit var store: Store

    private val sweep = object : Runnable {
        override fun run() {
            sweepNow()
            main.removeCallbacks(this)
            if (connected && RulesStore.get(this@ClaustrumNotifications).blocksNotifications) main.postDelayed(this, SWEEP_MS)
        }
    }
    private val changed: () -> Unit = { main.removeCallbacks(sweep); main.post(sweep) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (TestBuild.refusedHere(this)) {
            requestUnbind()
            return
        }
        store = Store(this)
        connected = true
        RulesStore.addListener(changed)
        Signals.addListener(changed)
        Signals.attach(this)
        main.post(sweep)
    }

    override fun onListenerDisconnected() {
        disconnect()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (!connected) return
        connected = false
        main.removeCallbacksAndMessages(null)
        RulesStore.removeListener(changed)
        Signals.removeListener(changed)
        Signals.detach()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (TestBuild.refusedHere(this)) return
        if (!connected) return
        safely {
            val now = ZonedDateTime.now()
            if (silenced(sbn, now)) dismiss(sbn, now)
        }
    }

    private fun sweepNow() {
        if (!connected) return
        safely {
            if (!RulesStore.get(this).blocksNotifications || !Locker.isLocked(this, store)) return@safely
            val now = ZonedDateTime.now()
            val active = try {
                activeNotifications.orEmpty()
            } catch (e: RuntimeException) {
                emptyArray()
            }
            for (sbn in active) if (silenced(sbn, now)) dismiss(sbn, now)
        }
    }

    private fun silenced(sbn: StatusBarNotification, now: ZonedDateTime): Boolean {
        if (!sbn.isClearable || (sbn.notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return false
        if (sbn.packageName == packageName) return false
        val rules = RulesStore.get(this)
        if (!rules.blocksNotifications || !Locker.isLocked(this, store)) return false
        val usage = Usage.get(this).snapshot(now)
        return Engine.silencing(rules, sbn.packageName, now, usage, Apps.targets(this), Signals.current()) != null
    }

    private fun dismiss(sbn: StatusBarNotification, now: ZonedDateTime) {
        cancelNotification(sbn.key)
        // A group's summary and its children arrive separately; each counts once.
        Usage.get(this).addNotification(sbn.packageName, now)
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.e("Claustrum", "notifications", e)
        }
    }
}
