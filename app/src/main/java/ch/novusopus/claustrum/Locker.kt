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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class DnsOutcome { OK, HOST_NOT_SERVING, FAILURE_SETTING, INVALID_HOST, NOT_DEVICE_OWNER, REFUSED, ERROR }

/** What the screen shows. Read on the worker, since it asks device policy. */
data class Status(
    val configured: Boolean,
    val deviceOwner: Boolean,
    val host: String?,
    val unlockedForMs: Long,
    val waitMs: Long,
    val hardened: Boolean,
    val dnsMode: Int,
    val dnsHost: String?,
    val restrictions: List<String>,
    val dnsOutcome: DnsOutcome?,
    val exactAlarms: Boolean,
) {
    val unlocked get() = unlockedForMs > 0
}

sealed interface Attempt {
    data object Correct : Attempt
    data class Wrong(val waitMs: Long) : Attempt
    data class TooSoon(val waitMs: Long) : Attempt
    data class Malformed(val valid: Int, val typed: Int) : Attempt
    data object NotUnlocked : Attempt
}

/**
 * Everything that touches device policy and alarms. All of it runs on one
 * worker thread, one task at a time, so a relock alarm and a tap on
 * "Entsperren" can never interleave.
 */
object Locker {
    const val UNLOCK_MS = 20 * 60_000L

    /** Applied by a lock, cleared by an unlock. Nothing else on the phone is restricted. */
    val BASE_RESTRICTIONS = listOf(
        UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_ADD_USER,
    )
    /** Only in hardened mode: it also turns ADB off while locked. */
    const val HARDENED_RESTRICTION = UserManager.DISALLOW_DEBUGGING_FEATURES

    private const val TAG = "Claustrum"
    private const val BROADCAST_BUDGET_MS = 45_000L

    // Pending alarms survive an app update and fire at the new version, so
    // these actions and RelockReceiver's class name must stay as they are.
    const val ACTION_RELOCK = "ch.novusopus.claustrum.RELOCK"
    const val ACTION_RETRY_DNS = "ch.novusopus.claustrum.RETRY_DNS"

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Runs [task] on the worker and hands its result to [then] on the main thread. */
    fun <T> run(task: () -> T, then: (T) -> Unit) {
        worker.execute {
            val result = try {
                task()
            } catch (e: RuntimeException) {
                Log.e(TAG, "worker task failed", e)
                return@execute
            }
            main.post { then(result) }
        }
    }

    /**
     * For receivers: keeps the broadcast alive until the lock state is
     * settled, but not past [BROADCAST_BUDGET_MS]. Android's DNS check has no
     * connect timeout and can outlast the 60 s a background broadcast gets;
     * by then the restrictions are in place and a retry alarm is armed, so
     * letting go of the broadcast early costs nothing.
     */
    fun reconcileAsync(receiver: BroadcastReceiver, context: Context) {
        val pending = receiver.goAsync()
        val app = context.applicationContext
        val finished = AtomicBoolean(false)
        val finish = Runnable { if (finished.compareAndSet(false, true)) pending.finish() }
        main.postDelayed(finish, BROADCAST_BUDGET_MS)
        worker.execute {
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
        val store = Store(context)
        if (!store.isConfigured) return
        val left = unlockedForMs(context, store)
        if (left > 0) scheduleRelock(context, left) else lock(context)
    }

    fun lock(context: Context) {
        val store = Store(context)
        val host = store.host ?: return
        store.unlockUntil = null
        cancel(context, ACTION_RELOCK)
        if (!isDeviceOwner(context)) {
            store.dnsOutcome = DnsOutcome.NOT_DEVICE_OWNER
            return
        }
        // Restrictions first: instant and offline, so the lock holds even if
        // the DNS step below is slow, fails, or the process dies during it.
        setRestrictions(context, locked = true, hardened = store.hardened)
        if (dnsIsSetTo(context, host)) {
            dnsSucceeded(context, store)
            return
        }
        // Changing the host needs the network and may block for a while. Arm
        // the retry first, so a process killed mid-way still gets another go.
        val attempt = store.dnsFailures + 1
        scheduleDnsRetry(context, Backoff.dnsRetryMs(attempt))
        val outcome = setDns(context, host)
        store.dnsOutcome = outcome
        when (outcome) {
            DnsOutcome.OK -> dnsSucceeded(context, store)
            DnsOutcome.INVALID_HOST, DnsOutcome.NOT_DEVICE_OWNER -> {
                // Retrying can't fix these; the screen says what's wrong.
                cancel(context, ACTION_RETRY_DNS)
                store.dnsFailures = 0
            }
            else -> {
                store.dnsFailures = attempt
                scheduleDnsRetry(context, Backoff.dnsRetryMs(attempt))
            }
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
     * Opens the window: relock alarm first, restrictions cleared last, so
     * there's never a moment without a way back to locked. The DNS setting
     * stays as it is; the relock puts it back if it was changed.
     */
    private fun unlock(context: Context) {
        val store = Store(context)
        store.unlockUntil = Deadline.after(Now.read(context), UNLOCK_MS)
        scheduleRelock(context, UNLOCK_MS)
        cancel(context, ACTION_RETRY_DNS)
        store.dnsFailures = 0
        if (isDeviceOwner(context)) setRestrictions(context, locked = false, hardened = false)
    }

    /** Remaining unlock time in ms; 0 means locked. */
    fun unlockedForMs(context: Context, store: Store = Store(context)): Long =
        store.unlockUntil?.remaining(Now.read(context), UNLOCK_MS) ?: 0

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
        val outcome = if (isDeviceOwner(context)) setDns(context, host) else DnsOutcome.OK
        if (outcome == DnsOutcome.OK) {
            store.host = host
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
            try {
                setRestrictions(context, locked = false, hardened = false)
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
            (BASE_RESTRICTIONS + HARDENED_RESTRICTION).filter { set.getBoolean(it, false) }
        } else {
            emptyList()
        }
        return Status(
            configured = store.isConfigured,
            deviceOwner = owner,
            host = store.host,
            unlockedForMs = unlockedForMs(context, store),
            waitMs = store.nextAttempt?.remaining(Now.read(context), Backoff.MAX_MS) ?: 0,
            hardened = store.hardened,
            dnsMode = if (owner) dpm.getGlobalPrivateDnsMode(admin) else DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN,
            dnsHost = if (owner) dpm.getGlobalPrivateDnsHost(admin) else null,
            restrictions = active,
            dnsOutcome = store.dnsOutcome,
            exactAlarms = context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
        )
    }

    private fun setRestrictions(context: Context, locked: Boolean, hardened: Boolean) {
        val dpm = dpm(context)
        val admin = admin(context)
        for (restriction in BASE_RESTRICTIONS) {
            if (locked) dpm.addUserRestriction(admin, restriction) else dpm.clearUserRestriction(admin, restriction)
        }
        if (locked && hardened) {
            dpm.addUserRestriction(admin, HARDENED_RESTRICTION)
        } else {
            dpm.clearUserRestriction(admin, HARDENED_RESTRICTION)
        }
    }

    private fun dnsIsSetTo(context: Context, host: String): Boolean {
        val dpm = dpm(context)
        val admin = admin(context)
        return dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
            host.equals(dpm.getGlobalPrivateDnsHost(admin), ignoreCase = true)
    }

    private fun dnsSucceeded(context: Context, store: Store) {
        cancel(context, ACTION_RETRY_DNS)
        store.dnsFailures = 0
        store.dnsOutcome = DnsOutcome.OK
    }

    /**
     * Blocking: Android first checks, from this process, that [host] answers
     * DNS over TLS on port 853. NO_ERROR isn't proof (the system ignores a
     * refused settings write), so the result is read back.
     */
    private fun setDns(context: Context, host: String): DnsOutcome = try {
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
