package ch.novusopus.claustrum

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import ch.novusopus.claustrum.block.Engine
import ch.novusopus.claustrum.block.Friction
import ch.novusopus.claustrum.block.QuickBlock
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.Schedule
import ch.novusopus.claustrum.block.StrictExtras
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.Health
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.guard.Notifier
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.guard.SecureSettings
import ch.novusopus.claustrum.guard.Signals
import ch.novusopus.claustrum.guard.Usage
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class DnsOutcome {
    OK,
    /** Android's check failed, but a host it accepted before was put back directly. */
    SET_UNCHECKED,
    HOST_NOT_SERVING,
    FAILURE_SETTING,
    INVALID_HOST,
    NOT_DEVICE_OWNER,
    REFUSED,
    ERROR,
    /** Guard mode: Private DNS isn't on the host, and Claustrum may not set it (no WRITE_SECURE_SETTINGS). */
    NO_PERMISSION,
}

/** What the screen shows. Read off the main thread, since it asks device policy and the usage database. */
data class Status(
    val configured: Boolean,
    val deviceOwner: Boolean,
    val host: String?,
    val unlockedForMs: Long,
    val waitMs: Long,
    val hardened: Boolean,
    val dnsMode: Int,
    val dnsHost: String?,
    /** Private DNS really is in strict mode on [host] right now. */
    val dnsIntact: Boolean,
    val restrictions: List<String>,
    val dnsOutcome: DnsOutcome?,
    val exactAlarms: Boolean,
    val health: Health.Report,
    val rules: Rules,
    /** Enabled schedules blocking their apps right now. */
    val blocking: List<Schedule>,
    /** The Quick Block, if one runs right now. */
    val quickBlock: QuickBlock?,
    /** A correct code waiting out Strict Mode's cooldown: ms until it unlocks; 0: none. */
    val pendingUnlockMs: Long,
    /** "Unlock only outside schedules" is on: when the code may unlock. Null: the extra is off. */
    val unlockOutside: Friction.Outside?,
    val onCharger: Boolean,
)

sealed interface Attempt {
    data object Correct : Attempt
    data class Wrong(val waitMs: Long) : Attempt
    data class TooSoon(val waitMs: Long) : Attempt
    data class Malformed(val valid: Int, val typed: Int) : Attempt
    data object NotUnlocked : Attempt

    // Strict Mode's unlock friction, on top of the code.
    /** The code was right; it unlocks after the cooldown, in [waitMs]. */
    data class Pending(val waitMs: Long) : Attempt
    /** Refused before the code was even checked: not on a charger. */
    data object NeedsCharger : Attempt
    /** Refused before the code was even checked: a schedule is in force until [freeAt]. */
    data class InSchedule(val freeAt: ZonedDateTime) : Attempt
}

/**
 * The lock: the code, the unlock window, and putting things back when it
 * closes. Two modes behind one state machine:
 *
 *  - **Guard mode** (the default): the accessibility service [ClaustrumGuard]
 *    keeps protected Settings screens closed and blocks apps while locked;
 *    Private DNS is put back with WRITE_SECURE_SETTINGS if ADB granted it.
 *  - **Device-owner mode**, only when [isDeviceOwner]: additionally the user
 *    restrictions and Private DNS through device policy ([Owner]).
 *
 * All changes run on one worker thread, one task at a time, so a relock
 * alarm and a tap on "Entsperren" can never interleave.
 */
object Locker {
    const val UNLOCK_MS = 20 * 60_000L

    private const val TAG = "Claustrum"
    private const val BROADCAST_BUDGET_MS = 45_000L
    private const val WATCH_MS = 15 * 60_000L
    private const val WATCH_WINDOW_MS = 5 * 60_000L
    /** After boot, Android takes a moment to start the accessibility service. */
    private const val GUARD_BIND_GRACE_MS = 3 * 60_000L
    private const val GUARD_MISSING_MS = 5 * 60_000L

    // Pending alarms survive an app update and fire at the new version, so
    // these actions and RelockReceiver's class name must stay as they are.
    const val ACTION_RELOCK = "ch.novusopus.claustrum.RELOCK"
    const val ACTION_RETRY_DNS = "ch.novusopus.claustrum.RETRY_DNS"
    const val ACTION_CHECK = "ch.novusopus.claustrum.CHECK"
    const val ACTION_UNLOCK_DUE = "ch.novusopus.claustrum.UNLOCK_DUE"

    /** The longest cooldown; bounds the pending unlock's deadline. */
    private val MAX_COOLDOWN_MS = StrictExtras.COOLDOWNS.max() * 60_000L

    internal val worker = Executors.newSingleThreadExecutor()
    // Status reads only, so the screen never waits behind a slow lock.
    private val reader = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Runs [task] on the worker and hands its result (or failure) to [then] on the main thread. */
    fun <T> run(task: () -> T, then: (Result<T>) -> Unit) = submit(worker, task, then)

    /** Like [run], for reads that must not queue behind a lock in progress. */
    fun <T> peek(task: () -> T, then: (Result<T>) -> Unit) = submit(reader, task, then)

    private fun <T> submit(executor: java.util.concurrent.Executor, task: () -> T, then: (Result<T>) -> Unit) {
        executor.execute {
            val result = runCatching(task)
            result.exceptionOrNull()?.let { Log.e(TAG, "task failed", it) }
            main.post { then(result) }
        }
    }

    /**
     * For receivers: keeps the broadcast alive until the lock state is
     * settled, but not past [BROADCAST_BUDGET_MS] (a background broadcast
     * gets 60 s). If the reconcile hasn't even started by then, it is queued
     * behind something slow: a relock alarm a minute out makes sure it runs.
     */
    fun reconcileAsync(receiver: BroadcastReceiver, context: Context) {
        val pending = receiver.goAsync()
        val app = context.applicationContext
        val started = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val finish = Runnable {
            if (finished.compareAndSet(false, true)) {
                if (!started.get()) scheduleRelock(app, 60_000)
                pending.finish()
            }
        }
        main.postDelayed(finish, BROADCAST_BUDGET_MS)
        worker.execute {
            started.set(true)
            try {
                reconcile(app)
            } catch (e: RuntimeException) {
                Log.e(TAG, "reconcile failed", e)
            } finally {
                main.removeCallbacks(finish)
                finish.run()
            }
        }
    }

    fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    fun isDeviceOwner(context: Context) = dpm(context).isDeviceOwnerApp(context.packageName)

    /** Set up and outside the unlock window: guarding, blocking and Strict Mode apply. */
    fun isLocked(context: Context, store: Store = Store(context)) =
        store.isConfigured && unlockedForMs(context, store) <= 0

    /**
     * Brings the device in line with what's stored: still inside the unlock
     * window → make sure the relock alarm is set; otherwise → lock. Runs on
     * boot, after an update, from alarms and whenever the app opens.
     */
    fun reconcile(context: Context) {
        Owner.keepBackupServiceOn(context)
        val store = Store(context)
        if (!store.isConfigured) return
        val left = unlockedForMs(context, store)
        if (left > 0) {
            anchorToThisBoot(context, store, left)
            scheduleRelock(context, left)
        } else {
            lock(context)
            settlePending(context, store)
        }
    }

    fun lock(context: Context) {
        // Calibrating ends with the unlock window: off, and what it noted is gone.
        Inspector.stop()
        val store = Store(context)
        val host = store.host ?: return
        if (isDeviceOwner(context)) Owner.lock(context, store, host) else lockGuarded(context, store, host)
        checkGuard(context, store)
    }

    /** Guard mode: close the window and put Private DNS back, if Claustrum may. */
    private fun lockGuarded(context: Context, store: Store, host: String) {
        store.unlockUntil = null
        cancel(context, ACTION_RELOCK)
        cancel(context, ACTION_RETRY_DNS)
        store.dnsFailures = 0
        watch(context)
        store.dnsOutcome = restoreGuardDns(context, host)
    }

    private fun restoreGuardDns(context: Context, host: String): DnsOutcome = when {
        SecureSettings.isPrivateDnsSetTo(context, host) -> DnsOutcome.OK
        !SecureSettings.canWrite(context) -> DnsOutcome.NO_PERMISSION
        SecureSettings.setPrivateDns(context, host) -> DnsOutcome.OK
        else -> DnsOutcome.FAILURE_SETTING
    }

    /** The guard saw Private DNS change: while locked (Guard mode), put the host back at once. */
    fun onPrivateDnsChanged(context: Context) {
        val store = Store(context)
        val host = store.host ?: return
        if (!isLocked(context, store) || isDeviceOwner(context)) return
        store.dnsOutcome = restoreGuardDns(context, host)
    }

    /**
     * While locked, the guard must run. Switched off (Safe Mode can do that):
     * switch it back on if Claustrum may. Switched on but not running (it
     * keeps crashing, say): off too, once two looks at least
     * [GUARD_MISSING_MS] apart agree, since Android may just be about to
     * rebind it (after boot, or after restarting this process). Off: note
     * since when, and say so.
     */
    private fun checkGuard(context: Context, store: Store) {
        val now = System.currentTimeMillis()
        val fine = when {
            !SecureSettings.guardEnabled(context) -> SecureSettings.enableGuard(context)
            ClaustrumGuard.running -> true.also { if (store.guardMissingAt != null) store.guardMissingAt = null }
            SystemClock.elapsedRealtime() < GUARD_BIND_GRACE_MS -> true
            else -> {
                val first = store.guardMissingAt ?: now.also { store.guardMissingAt = it }
                now - first < GUARD_MISSING_MS
            }
        }
        if (fine) {
            Notifier.cancelGuardOff(context)
            return
        }
        if (store.guardOffSince == null) store.guardOffSince = store.guardMissingAt ?: now
        Notifier.guardOff(context)
    }

    /**
     * First run: store the code's hash and the hostname, then lock. Refuses
     * once set up, so the code can only ever be replaced while unlocked, and
     * refuses until every required setup step is green. Strict Mode starts on.
     */
    fun setUp(context: Context, host: String, code: String): Boolean {
        val store = Store(context)
        if (store.isConfigured || !Health.requiredOk(context)) return false
        RulesStore.replace(context, RulesStore.get(context).copy(strict = true))
        store.codeHash = CodeHash.create(code)
        store.host = host
        store.failures = 0
        store.nextAttempt = null
        store.guardOffSince = null
        store.guardGap = null
        lock(context)
        return true
    }

    fun replaceCode(context: Context, code: String): Boolean {
        val hash = CodeHash.create(code)
        return whileUnlocked(context) { it.codeHash = hash }
    }

    /** Checks [input] against the stored hash, counting wrong codes and enforcing the wait between tries. */
    fun checkCode(context: Context, input: String): Attempt {
        val store = Store(context)
        val wait = store.nextAttempt?.remaining(Now.read(context), Backoff.MAX_MS) ?: 0
        if (wait > 0) return Attempt.TooSoon(wait)
        val code = Code.normalize(input)
        if (!Code.isWellFormed(code)) {
            return Attempt.Malformed(valid = code.count { it in Code.ALPHABET }, typed = code.length)
        }
        if (store.codeHash?.matches(code) == true) {
            store.failures = 0
            store.nextAttempt = null
            return Attempt.Correct
        }
        val failures = store.failures + 1
        val waitMs = Backoff.waitMs(failures)
        store.failures = failures
        store.nextAttempt = Deadline.after(Now.read(context), waitMs)
        return Attempt.Wrong(waitMs)
    }

    /**
     * The code, plus Strict Mode's friction: charger and schedules are
     * checked first (a refusal costs no attempt), then the code; with a
     * cooldown a correct code unlocks only once it's over ([settlePending]).
     */
    fun unlockWithCode(context: Context, input: String): Attempt {
        val store = Store(context)
        pendingLeft(context, store).takeIf { it > 0 }?.let { return Attempt.Pending(it) }
        friction(context)?.let { return it }
        val attempt = checkCode(context, input)
        if (attempt != Attempt.Correct) return attempt
        val cooldownMs = RulesStore.get(context).activeExtras.cooldownMinutes * 60_000L
        if (cooldownMs > 0 && isLocked(context, store)) {
            store.pendingUnlock = Deadline.after(Now.read(context), cooldownMs)
            scheduleExact(context, ACTION_UNLOCK_DUE, cooldownMs)
            return Attempt.Pending(cooldownMs)
        }
        unlock(context)
        return attempt
    }

    /**
     * Charger and schedules, if Strict Mode's extras ask for them; null:
     * nothing in the way. [schedules] false at the end of a cooldown: the
     * code was let through only at the start of a free stretch long enough
     * for the whole wait, so checking again could only turn a short gap
     * between schedules into a refusal every time.
     */
    private fun friction(context: Context, schedules: Boolean = true): Attempt? {
        val rules = RulesStore.get(context)
        val extras = rules.activeExtras
        if (extras.needsCharger && !onCharger(context)) return Attempt.NeedsCharger
        if (schedules && extras.outsideSchedulesOnly) {
            val outside = outsideSchedules(rules, ZonedDateTime.now())
            if (outside is Friction.Outside.At) return Attempt.InSchedule(outside.at)
        }
        return null
    }

    /** When the code may unlock: at the start of a free stretch that holds the cooldown too. */
    private fun outsideSchedules(rules: Rules, now: ZonedDateTime) =
        Friction.outsideSchedules(rules, now, minFreeMinutes = rules.activeExtras.cooldownMinutes + 1)

    /** Plugged in, charging or not (GrapheneOS pauses charging at its limit). */
    fun onCharger(context: Context): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    private fun pendingLeft(context: Context, store: Store): Long {
        val pending = store.pendingUnlock ?: return 0
        val now = Now.read(context)
        // A reboot ends the wait: only this boot's monotonic clock can be trusted with it.
        if (pending.bootCount != now.bootCount) return 0
        return pending.remaining(now, MAX_COOLDOWN_MS)
    }

    /**
     * A correct code waiting out the cooldown: once it's over (and the
     * charger and schedules still allow it), unlock and say so; until then
     * keep its alarm set. After a reboot the wait is simply dropped.
     */
    private fun settlePending(context: Context, store: Store) {
        val pending = store.pendingUnlock ?: return
        if (pending.bootCount != Now.read(context).bootCount) {
            store.pendingUnlock = null
            return
        }
        val left = pendingLeft(context, store)
        if (left > 0) {
            scheduleExact(context, ACTION_UNLOCK_DUE, left)
            return
        }
        store.pendingUnlock = null
        when (val refusal = friction(context, schedules = false)) {
            null -> {
                unlock(context)
                Notifier.unlocked(context)
            }
            Attempt.NeedsCharger -> Notifier.unlockRefused(context, context.getString(R.string.unlock_needs_charger))
            is Attempt.InSchedule -> Notifier.unlockRefused(
                context, context.getString(R.string.unlock_in_schedule, BlockText.at(context, refusal.freeAt, ZonedDateTime.now())),
            )
            else -> Unit
        }
    }

    /** Gives up a correct code's wait. */
    fun cancelPending(context: Context) {
        Store(context).pendingUnlock = null
        cancel(context, ACTION_UNLOCK_DUE)
    }

    /**
     * Opens the window: relock alarm first, restrictions lifted last, so
     * there's never a moment without a way back to locked. While it's open
     * the guard and all blocking pause and every rule can be changed. In
     * device-owner mode only the Private DNS lock is lifted (and ADB's, in
     * hardened mode); safe mode and new users stay blocked. The DNS setting
     * stays as it is; the relock puts it back if it was changed.
     */
    private fun unlock(context: Context) {
        val store = Store(context)
        store.pendingUnlock = null
        cancel(context, ACTION_UNLOCK_DUE)
        store.unlockUntil = Deadline.after(Now.read(context), UNLOCK_MS)
        scheduleRelock(context, UNLOCK_MS)
        cancel(context, ACTION_RETRY_DNS)
        cancel(context, ACTION_CHECK)
        store.dnsFailures = 0
        if (isDeviceOwner(context)) Owner.unlock(context)
    }

    /** Remaining unlock time in ms; 0 means locked. Only reads. */
    fun unlockedForMs(context: Context, store: Store = Store(context)): Long =
        store.unlockUntil?.remaining(Now.read(context), UNLOCK_MS) ?: 0

    /**
     * After a reboot inside the window only the wall clock is left to go by.
     * Move the rest of the window onto this boot's monotonic clock right
     * away, so changing the time afterwards can't stretch it.
     */
    private fun anchorToThisBoot(context: Context, store: Store, left: Long) {
        val now = Now.read(context)
        if (store.unlockUntil?.bootCount != now.bootCount) store.unlockUntil = Deadline.after(now, left)
    }

    /** Settings may only change inside the unlock window; this guards each change. */
    fun whileUnlocked(context: Context, change: (Store) -> Unit): Boolean {
        val store = Store(context)
        if (unlockedForMs(context, store) <= 0) return false
        change(store)
        return true
    }

    /**
     * Applies a new hostname right away and only then stores it. In Guard
     * mode without WRITE_SECURE_SETTINGS it's stored, and Private DNS has to
     * be set by hand ([DnsOutcome.NO_PERMISSION]).
     */
    fun changeHost(context: Context, host: String): DnsOutcome? {
        val store = Store(context)
        if (unlockedForMs(context, store) <= 0) return null
        val outcome = when {
            isDeviceOwner(context) -> Owner.applyHost(context, store, host)
            !SecureSettings.canWrite(context) -> DnsOutcome.NO_PERMISSION
            SecureSettings.setPrivateDns(context, host) -> DnsOutcome.OK
            else -> DnsOutcome.FAILURE_SETTING
        }
        if (outcome == DnsOutcome.OK || outcome == DnsOutcome.NO_PERMISSION) {
            store.host = host
            store.dnsOutcome = outcome
        }
        return outcome
    }

    sealed interface Removal {
        data class Code(val attempt: Attempt) : Removal
        data object Removed : Removal
        data class Failed(val message: String) : Removal
    }

    /**
     * The way out, behind the code: give up device ownership or device
     * admin, forget the code, the rules and the counters. The Private DNS
     * setting stays as it is.
     */
    fun removeWithCode(context: Context, input: String): Removal {
        if (unlockedForMs(context) <= 0) return Removal.Code(Attempt.NotUnlocked)
        val attempt = checkCode(context, input)
        if (attempt != Attempt.Correct) return Removal.Code(attempt)
        if (isDeviceOwner(context)) {
            Owner.remove(context)?.let { return Removal.Failed(it) }
        } else {
            removeAdmin(context)
        }
        cancel(context, ACTION_RELOCK)
        cancel(context, ACTION_RETRY_DNS)
        cancel(context, ACTION_CHECK)
        cancel(context, ACTION_UNLOCK_DUE)
        Store(context).clear()
        RulesStore.clear(context)
        Usage.get(context).clear()
        Notifier.cancelGuardOff(context)
        Inspector.stop()
        return Removal.Removed
    }

    /** Plain device admin (Guard mode): deactivate, so the uninstall prompt that follows is allowed. */
    private fun removeAdmin(context: Context) {
        val dpm = dpm(context)
        val admin = admin(context)
        if (!dpm.isAdminActive(admin)) return
        dpm.removeActiveAdmin(admin)
        var waitedMs = 0
        while (dpm.isAdminActive(admin) && waitedMs < 5_000) {
            Thread.sleep(100)
            waitedMs += 100
        }
    }

    fun status(context: Context): Status {
        val store = Store(context)
        val owner = isDeviceOwner(context)
        val host = store.host
        val rules = RulesStore.get(context)
        val now = ZonedDateTime.now()
        val usage = Usage.get(context).snapshot(now)
        val targets = Apps.targets(context)
        val guardDns = if (owner) null else SecureSettings.privateDns(context)
        return Status(
            configured = store.isConfigured,
            deviceOwner = owner,
            host = host,
            unlockedForMs = unlockedForMs(context, store),
            waitMs = store.nextAttempt?.remaining(Now.read(context), Backoff.MAX_MS) ?: 0,
            hardened = store.hardened,
            dnsMode = if (owner) Owner.dnsMode(context) else guardDnsMode(guardDns, context),
            dnsHost = if (owner) Owner.dnsHost(context) else guardDns?.host ?: SecureSettings.activeDnsServer(context),
            dnsIntact = host != null &&
                (if (owner) Owner.dnsIsSetTo(context, host) else SecureSettings.isPrivateDnsSetTo(context, host)),
            restrictions = if (owner) Owner.activeRestrictions(context) else emptyList(),
            dnsOutcome = store.dnsOutcome,
            exactAlarms = context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
            health = Health.check(context),
            rules = rules,
            blocking = Signals.current().let { env -> rules.schedules.filter { Engine.isBlocking(it, now, usage, targets, env) } },
            quickBlock = rules.quickBlock?.takeIf { it.isActive(System.currentTimeMillis()) },
            pendingUnlockMs = pendingLeft(context, store),
            unlockOutside = if (rules.activeExtras.outsideSchedulesOnly) outsideSchedules(rules, now) else null,
            onCharger = onCharger(context),
        )
    }

    /** Settings' mode names as device policy's constants, so both modes render alike. Unset means the default, "automatic". */
    private fun guardDnsMode(dns: SecureSettings.PrivateDns?, context: Context): Int = when (dns?.mode) {
        "off" -> DevicePolicyManager.PRIVATE_DNS_MODE_OFF
        SecureSettings.MODE_HOSTNAME -> DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
        "opportunistic" -> DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC
        null -> when {
            dns != null -> DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC
            SecureSettings.activeDnsServer(context) != null -> DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
            else -> DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN
        }
        else -> DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN
    }

    // Lint only knows SCHEDULE_EXACT_ALARM; USE_EXACT_ALARM (declared) covers
    // it, and canScheduleExactAlarms() guards the call anyway.
    @SuppressLint("MissingPermission")
    private fun scheduleRelock(context: Context, inMs: Long) = scheduleExact(context, ACTION_RELOCK, inMs)

    @SuppressLint("MissingPermission")
    private fun scheduleExact(context: Context, action: String, inMs: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val at = SystemClock.elapsedRealtime() + inMs
        val intent = pending(context, action)
        // Monotonic clock: moving the wall clock can't postpone the relock.
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        }
    }

    internal fun scheduleDnsRetry(context: Context, inMs: Long) {
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + inMs,
            pending(context, ACTION_RETRY_DNS),
        )
    }

    /**
     * While locked, a look every 15 to 20 minutes, only when the phone is
     * awake anyway (no wakeups). It catches what nothing else sees: a
     * Private DNS dialog opened while unlocked and saved after the relock
     * (device-owner mode; the guard sees that itself), or the guard switched
     * off. One-shot: the reconcile it triggers ends in lock(), which re-arms it.
     */
    internal fun watch(context: Context) {
        context.getSystemService(AlarmManager::class.java).setWindow(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + WATCH_MS,
            WATCH_WINDOW_MS,
            pending(context, ACTION_CHECK),
        )
    }

    internal fun cancel(context: Context, action: String) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, action))
    }

    private fun pending(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, RelockReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
