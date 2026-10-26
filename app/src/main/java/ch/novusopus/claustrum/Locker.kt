package ch.novusopus.claustrum

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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
}

/** What the screen shows. Read off the main thread, since it asks device policy. */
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
)

sealed interface Attempt {
    data object Correct : Attempt
    data class Wrong(val waitMs: Long) : Attempt
    data class TooSoon(val waitMs: Long) : Attempt
    data class Malformed(val valid: Int, val typed: Int) : Attempt
    data object NotUnlocked : Attempt
}

/**
 * Everything that touches device policy and alarms. All changes run on one
 * worker thread, one task at a time, so a relock alarm and a tap on
 * "Entsperren" can never interleave.
 */
object Locker {
    const val UNLOCK_MS = 20 * 60_000L

    /** The one restriction an unlock lifts: Private DNS can be changed for the window. */
    const val DNS_RESTRICTION = UserManager.DISALLOW_CONFIG_PRIVATE_DNS
    /**
     * Kept while unlocked too, and cleared only by Remove: safe mode would
     * stop Claustrum from running (so nothing relocks), and a new user would
     * outlive the window.
     */
    val ALWAYS_RESTRICTIONS = listOf(UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_ADD_USER)
    /** Only in hardened mode, and only while locked: ADB off. */
    const val HARDENED_RESTRICTION = UserManager.DISALLOW_DEBUGGING_FEATURES
    /** Everything Claustrum ever sets, in display order. Nothing else on the phone is restricted. */
    val ALL_RESTRICTIONS = listOf(DNS_RESTRICTION) + ALWAYS_RESTRICTIONS + HARDENED_RESTRICTION

    private const val TAG = "Claustrum"
    private const val BROADCAST_BUDGET_MS = 45_000L
    private const val DNS_CHECK_BUDGET_MS = 20_000L
    private const val WATCH_MS = 15 * 60_000L
    private const val WATCH_WINDOW_MS = 5 * 60_000L

    // Pending alarms survive an app update and fire at the new version, so
    // these actions and RelockReceiver's class name must stay as they are.
    const val ACTION_RELOCK = "ch.novusopus.claustrum.RELOCK"
    const val ACTION_RETRY_DNS = "ch.novusopus.claustrum.RETRY_DNS"
    const val ACTION_CHECK = "ch.novusopus.claustrum.CHECK"

    private val worker = Executors.newSingleThreadExecutor()
    // Status reads only, so the screen never waits behind a slow lock.
    private val reader = Executors.newSingleThreadExecutor()
    // Android's DNS check has no connect timeout; it runs here, and is waited for only so long.
    private val prober = Executors.newCachedThreadPool()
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

    /**
     * Brings the device in line with what's stored: still inside the unlock
     * window → make sure the relock alarm is set; otherwise → lock. Runs on
     * boot, after an update, from alarms and whenever the app opens.
     */
    fun reconcile(context: Context) {
        keepBackupServiceOn(context)
        val store = Store(context)
        if (!store.isConfigured) return
        val left = unlockedForMs(context, store)
        if (left > 0) {
            anchorToThisBoot(context, store, left)
            scheduleRelock(context, left)
        } else {
            lock(context)
        }
    }

    fun lock(context: Context) {
        val store = Store(context)
        val host = store.host ?: return
        if (!isDeviceOwner(context)) {
            store.unlockUntil = null
            cancel(context, ACTION_RELOCK)
            store.dnsOutcome = DnsOutcome.NOT_DEVICE_OWNER
            return
        }
        // Restrictions first: instant and offline, so the lock holds even if
        // the DNS step below is slow, fails, or the process dies during it.
        // Only once they are back is the unlock window closed.
        val restricted = setRestrictions(context, lockedSet(store.hardened))
        store.unlockUntil = null
        cancel(context, ACTION_RELOCK)
        watch(context)

        val outcome = if (dnsIsSetTo(context, host)) {
            // In effect already (e.g. set by hand before setup): as good as accepted.
            if (store.verifiedHost != host) store.verifiedHost = host
            DnsOutcome.OK
        } else {
            // Arm the retry first, so a process killed mid-way still gets another go.
            scheduleDnsRetry(context, Backoff.dnsRetryMs(store.dnsFailures + 1))
            putDns(context, store, host)
        }
        store.dnsOutcome = outcome
        val dnsDone = outcome == DnsOutcome.OK || outcome == DnsOutcome.SET_UNCHECKED
        // Retrying can't fix an invalid host; the screen says what's wrong.
        if ((dnsDone || outcome == DnsOutcome.INVALID_HOST) && restricted) {
            cancel(context, ACTION_RETRY_DNS)
            store.dnsFailures = 0
        } else {
            val attempt = store.dnsFailures + 1
            store.dnsFailures = attempt
            scheduleDnsRetry(context, Backoff.dnsRetryMs(attempt))
        }
    }

    /**
     * First run: store the code's hash and the hostname, then lock. Refuses
     * once set up, so the code can only ever be replaced while unlocked.
     */
    fun setUp(context: Context, host: String, code: String): Boolean {
        val store = Store(context)
        if (store.isConfigured) return false
        store.codeHash = CodeHash.create(code)
        store.host = host
        store.failures = 0
        store.nextAttempt = null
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

    fun unlockWithCode(context: Context, input: String): Attempt {
        val attempt = checkCode(context, input)
        if (attempt == Attempt.Correct) unlock(context)
        return attempt
    }

    /**
     * Opens the window: relock alarm first, restrictions lifted last, so
     * there's never a moment without a way back to locked. Lifts only the
     * Private DNS lock (and ADB's, in hardened mode, so updates over ADB
     * work); safe mode and new users stay blocked. The DNS setting stays as
     * it is; the relock puts it back if it was changed.
     */
    private fun unlock(context: Context) {
        val store = Store(context)
        store.unlockUntil = Deadline.after(Now.read(context), UNLOCK_MS)
        scheduleRelock(context, UNLOCK_MS)
        cancel(context, ACTION_RETRY_DNS)
        cancel(context, ACTION_CHECK)
        store.dnsFailures = 0
        if (isDeviceOwner(context)) setRestrictions(context, ALWAYS_RESTRICTIONS)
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
     * Applies a new hostname right away (that also proves it serves DNS over
     * TLS) and only then stores it. Without device owner it is just stored.
     */
    fun changeHost(context: Context, host: String): DnsOutcome? {
        val store = Store(context)
        if (unlockedForMs(context, store) <= 0) return null
        val owner = isDeviceOwner(context)
        val outcome = if (owner) setDns(context, host) else DnsOutcome.OK
        if (outcome == DnsOutcome.OK) {
            store.host = host
            // Only a host that passed Android's check may later be put back without it.
            if (owner) store.verifiedHost = host
            store.dnsOutcome = DnsOutcome.OK
        }
        return outcome
    }

    sealed interface Removal {
        data class Code(val attempt: Attempt) : Removal
        data object Removed : Removal
        data class Failed(val message: String) : Removal
    }

    /**
     * The way out, behind the code: clear our restrictions, give up device
     * ownership, forget everything. The Private DNS setting stays as it is.
     */
    fun removeWithCode(context: Context, input: String): Removal {
        if (unlockedForMs(context) <= 0) return Removal.Code(Attempt.NotUnlocked)
        val attempt = checkCode(context, input)
        if (attempt != Attempt.Correct) return Removal.Code(attempt)
        if (isDeviceOwner(context)) {
            val dpm = dpm(context)
            val admin = admin(context)
            setRestrictions(context, emptyList())
            try {
                @Suppress("DEPRECATION")
                dpm.clearDeviceOwnerApp(context.packageName)
            } catch (e: RuntimeException) {
                return Removal.Failed(e.message ?: e.javaClass.simpleName)
            }
            // The admin itself goes away a moment later, after our onDisabled
            // has run; an uninstall before that is refused. Wait for it here,
            // off the main thread where onDisabled runs.
            var waitedMs = 0
            while (dpm.isAdminActive(admin) && waitedMs < 5_000) {
                Thread.sleep(100)
                waitedMs += 100
            }
        }
        cancel(context, ACTION_RELOCK)
        cancel(context, ACTION_RETRY_DNS)
        cancel(context, ACTION_CHECK)
        Store(context).clear()
        return Removal.Removed
    }

    fun status(context: Context): Status {
        val store = Store(context)
        val owner = isDeviceOwner(context)
        val dpm = dpm(context)
        val admin = admin(context)
        val active = if (owner) {
            val set = dpm.getUserRestrictions(admin)
            ALL_RESTRICTIONS.filter { set.getBoolean(it, false) }
        } else {
            emptyList()
        }
        val host = store.host
        return Status(
            configured = store.isConfigured,
            deviceOwner = owner,
            host = host,
            unlockedForMs = unlockedForMs(context, store),
            waitMs = store.nextAttempt?.remaining(Now.read(context), Backoff.MAX_MS) ?: 0,
            hardened = store.hardened,
            dnsMode = if (owner) dpm.getGlobalPrivateDnsMode(admin) else DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN,
            dnsHost = if (owner) dpm.getGlobalPrivateDnsHost(admin) else null,
            dnsIntact = owner && host != null && dnsIsSetTo(context, host),
            restrictions = active,
            dnsOutcome = store.dnsOutcome,
            exactAlarms = context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
        )
    }

    private fun lockedSet(hardened: Boolean) =
        ALL_RESTRICTIONS.filter { it != HARDENED_RESTRICTION || hardened }

    /**
     * Sets exactly [wanted] among Claustrum's restrictions and clears the
     * rest, each on its own, so one refusal doesn't skip the others. True if
     * all went through.
     */
    private fun setRestrictions(context: Context, wanted: List<String>): Boolean {
        val dpm = dpm(context)
        val admin = admin(context)
        var ok = true
        for (restriction in ALL_RESTRICTIONS) {
            val on = restriction in wanted
            try {
                if (on) dpm.addUserRestriction(admin, restriction) else dpm.clearUserRestriction(admin, restriction)
            } catch (e: RuntimeException) {
                Log.e(TAG, "user restriction $restriction failed", e)
                ok = false
            }
        }
        return ok
    }

    private fun dnsIsSetTo(context: Context, host: String): Boolean {
        val dpm = dpm(context)
        val admin = admin(context)
        return dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
            host.equals(dpm.getGlobalPrivateDnsHost(admin), ignoreCase = true)
    }

    /**
     * The relock's DNS step. The documented way first. If that fails and
     * [host] is one Android accepted before, write the two settings directly:
     * a device owner may (they are on setGlobalSetting's allowlist), and that
     * path has neither the in-process reachability check nor the "all users
     * affiliated" check. So the host comes back even if Claustrum is offline
     * or has lost its network permission, or if the Private DNS server chosen
     * while unlocked can't resolve NextDNS.
     */
    private fun putDns(context: Context, store: Store, host: String): DnsOutcome {
        val outcome = setDns(context, host)
        if (outcome == DnsOutcome.OK) {
            store.verifiedHost = host
            return outcome
        }
        val retryable = outcome != DnsOutcome.INVALID_HOST && outcome != DnsOutcome.NOT_DEVICE_OWNER
        if (retryable && host == store.verifiedHost && writeDnsDirectly(context, host)) return DnsOutcome.SET_UNCHECKED
        return outcome
    }

    /**
     * Android first checks, from this process, that [host] answers DNS over
     * TLS on port 853. That check has no connect timeout, so it is given
     * [DNS_CHECK_BUDGET_MS]; if it hangs longer it counts as not serving.
     * Blocking socket calls can't be interrupted, so the abandoned call may
     * still set its host minutes later: when it finishes, a reconcile on the
     * worker puts the stored state back in place.
     */
    private fun setDns(context: Context, host: String): DnsOutcome {
        val abandoned = AtomicBoolean(false)
        val settleLateResult = { worker.execute { runCatching { reconcile(context) } } }
        val call = prober.submit<DnsOutcome> {
            callSetDns(context, host).also { if (abandoned.get()) settleLateResult() }
        }
        return try {
            call.get(DNS_CHECK_BUDGET_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            abandoned.set(true)
            // It may have finished between the timeout and the line above.
            if (call.isDone) settleLateResult()
            DnsOutcome.HOST_NOT_SERVING
        } catch (e: ExecutionException) {
            Log.e(TAG, "DNS check failed", e.cause)
            DnsOutcome.ERROR
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            DnsOutcome.ERROR
        }
    }

    /** NO_ERROR isn't proof (the system ignores a refused settings write), so the result is read back. */
    private fun callSetDns(context: Context, host: String): DnsOutcome = try {
        when (dpm(context).setGlobalPrivateDnsModeSpecifiedHost(admin(context), host)) {
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR ->
                if (dnsIsSetTo(context, host)) DnsOutcome.OK else DnsOutcome.FAILURE_SETTING
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> DnsOutcome.HOST_NOT_SERVING
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING -> DnsOutcome.FAILURE_SETTING
            else -> DnsOutcome.ERROR
        }
    } catch (e: IllegalArgumentException) {
        DnsOutcome.INVALID_HOST
    } catch (e: SecurityException) {
        if (isDeviceOwner(context)) DnsOutcome.REFUSED else DnsOutcome.NOT_DEVICE_OWNER
    } catch (e: RuntimeException) {
        Log.e(TAG, "setGlobalPrivateDnsModeSpecifiedHost failed", e)
        DnsOutcome.ERROR
    }

    // Settings.Global.PRIVATE_DNS_SPECIFIER / PRIVATE_DNS_MODE are @hide; these are their values.
    private fun writeDnsDirectly(context: Context, host: String): Boolean = try {
        val dpm = dpm(context)
        val admin = admin(context)
        dpm.setGlobalSetting(admin, "private_dns_specifier", host)
        dpm.setGlobalSetting(admin, "private_dns_mode", "hostname")
        dnsIsSetTo(context, host)
    } catch (e: RuntimeException) {
        Log.e(TAG, "direct Private DNS write failed", e)
        false
    }

    /**
     * Becoming device owner makes Android switch the phone's backup service
     * (Seedvault) off. Claustrum restricts nothing beyond its list, so it
     * turns it back on; its own data stays out of backups regardless.
     */
    private fun keepBackupServiceOn(context: Context) {
        if (!isDeviceOwner(context)) return
        try {
            val dpm = dpm(context)
            val admin = admin(context)
            if (!dpm.isBackupServiceEnabled(admin)) dpm.setBackupServiceEnabled(admin, true)
        } catch (e: RuntimeException) {
            Log.e(TAG, "re-enabling the backup service failed", e)
        }
    }

    // Lint only knows SCHEDULE_EXACT_ALARM; USE_EXACT_ALARM (declared) covers
    // it, and canScheduleExactAlarms() guards the call anyway.
    @SuppressLint("MissingPermission")
    private fun scheduleRelock(context: Context, inMs: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val at = SystemClock.elapsedRealtime() + inMs
        val intent = pending(context, ACTION_RELOCK)
        // Monotonic clock: moving the wall clock can't postpone the relock.
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        }
    }

    private fun scheduleDnsRetry(context: Context, inMs: Long) {
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + inMs,
            pending(context, ACTION_RETRY_DNS),
        )
    }

    /**
     * While locked, a look every 15 to 20 minutes, only when the phone is
     * awake anyway (no wakeups). It catches what Android doesn't block: a
     * Private DNS dialog opened while unlocked can still be saved after the
     * relock, since Settings checks the restriction only when it opens.
     * One-shot: the reconcile it triggers ends in lock(), which re-arms it.
     */
    private fun watch(context: Context) {
        context.getSystemService(AlarmManager::class.java).setWindow(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + WATCH_MS,
            WATCH_WINDOW_MS,
            pending(context, ACTION_CHECK),
        )
    }

    private fun cancel(context: Context, action: String) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, action))
    }

    private fun pending(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, RelockReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
