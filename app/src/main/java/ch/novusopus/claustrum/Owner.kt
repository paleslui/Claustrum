package ch.novusopus.claustrum

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.UserManager
import android.util.Log
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Device-owner mode: only used when Claustrum is device owner
 * ([Locker.isDeviceOwner]), which takes a phone without accounts (see
 * README). Android itself then enforces the user restrictions below, and
 * Private DNS is set through device policy. Everything else (the code, the
 * unlock window, the guard and the blocking) is shared with Guard mode.
 */
object Owner {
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
    private const val DNS_CHECK_BUDGET_MS = 20_000L

    // Android's DNS check has no connect timeout; it runs here, and is waited for only so long.
    private val prober = Executors.newCachedThreadPool()

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    /**
     * Android's own check of a Private DNS host (a TLS handshake to port 853
     * from this process) needs the INTERNET permission. Claustrum no longer
     * declares it: without it, the host is written directly (allowed for a
     * device owner). Every host passed here has passed [Hostname], and all
     * of NextDNS's hostnames serve DNS over TLS. Adding INTERNET back to the
     * manifest brings the check back.
     */
    private fun canCheckHost(context: Context) =
        context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

    fun lock(context: Context, store: Store, host: String) {
        // Restrictions first: instant and offline, so the lock holds even if
        // the DNS step below is slow, fails, or the process dies during it.
        // Only once they are back is the unlock window closed.
        val restricted = setRestrictions(context, lockedSet(store.hardened))
        store.unlockUntil = null
        Locker.cancel(context, Locker.ACTION_RELOCK)
        Locker.watch(context)

        val outcome = if (dnsIsSetTo(context, host)) {
            // In effect already (e.g. set by hand before setup): as good as accepted.
            if (store.verifiedHost != host) store.verifiedHost = host
            DnsOutcome.OK
        } else {
            // Arm the retry first, so a process killed mid-way still gets another go.
            Locker.scheduleDnsRetry(context, Backoff.dnsRetryMs(store.dnsFailures + 1))
            putDns(context, store, host)
        }
        store.dnsOutcome = outcome
        val dnsDone = outcome == DnsOutcome.OK || outcome == DnsOutcome.SET_UNCHECKED
        // Retrying can't fix an invalid host; the screen says what's wrong.
        if ((dnsDone || outcome == DnsOutcome.INVALID_HOST) && restricted) {
            Locker.cancel(context, Locker.ACTION_RETRY_DNS)
            store.dnsFailures = 0
        } else {
            val attempt = store.dnsFailures + 1
            store.dnsFailures = attempt
            Locker.scheduleDnsRetry(context, Backoff.dnsRetryMs(attempt))
        }
    }

    /** Lifts only the Private DNS lock (and ADB's, in hardened mode); safe mode and new users stay blocked. */
    fun unlock(context: Context) {
        setRestrictions(context, ALWAYS_RESTRICTIONS)
    }

    /** Sets [host] right away (that also proves it works) and reports how it went. */
    fun applyHost(context: Context, store: Store, host: String): DnsOutcome {
        val outcome = if (canCheckHost(context)) setDns(context, host) else directly(context, host)
        // Only a host that passed Android's check (or was set directly) may later be put back without it.
        if (outcome == DnsOutcome.OK) store.verifiedHost = host
        return outcome
    }

    /** Remove: clear the restrictions and give up device ownership. Null on success, else what went wrong. */
    fun remove(context: Context): String? {
        val dpm = dpm(context)
        val admin = Locker.admin(context)
        setRestrictions(context, emptyList())
        try {
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(context.packageName)
        } catch (e: RuntimeException) {
            return e.message ?: e.javaClass.simpleName
        }
        // The admin itself goes away a moment later, after our onDisabled
        // has run; an uninstall before that is refused. Wait for it here,
        // off the main thread where onDisabled runs.
        var waitedMs = 0
        while (dpm.isAdminActive(admin) && waitedMs < 5_000) {
            Thread.sleep(100)
            waitedMs += 100
        }
        return null
    }

    fun activeRestrictions(context: Context): List<String> {
        val set = dpm(context).getUserRestrictions(Locker.admin(context))
        return ALL_RESTRICTIONS.filter { set.getBoolean(it, false) }
    }

    fun dnsMode(context: Context) = dpm(context).getGlobalPrivateDnsMode(Locker.admin(context))

    fun dnsHost(context: Context): String? = dpm(context).getGlobalPrivateDnsHost(Locker.admin(context))

    fun dnsIsSetTo(context: Context, host: String): Boolean =
        dnsMode(context) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME && host.equals(dnsHost(context), ignoreCase = true)

    /**
     * Becoming device owner makes Android switch the phone's backup service
     * (Seedvault) off. Claustrum restricts nothing beyond its list, so it
     * turns it back on; its own data stays out of backups regardless.
     */
    fun keepBackupServiceOn(context: Context) {
        if (!Locker.isDeviceOwner(context)) return
        try {
            val dpm = dpm(context)
            val admin = Locker.admin(context)
            if (!dpm.isBackupServiceEnabled(admin)) dpm.setBackupServiceEnabled(admin, true)
        } catch (e: RuntimeException) {
            Log.e(TAG, "re-enabling the backup service failed", e)
        }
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
        val admin = Locker.admin(context)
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

    /**
     * The relock's DNS step. Without INTERNET, straight to the direct write.
     * With it, the documented way first; if that fails and [host] is one
     * Android accepted before, write the two settings directly: a device
     * owner may (they are on setGlobalSetting's allowlist), and that path
     * has neither the in-process reachability check nor the "all users
     * affiliated" check. So the host comes back even if Claustrum is offline
     * or the Private DNS server chosen while unlocked can't resolve NextDNS.
     */
    private fun putDns(context: Context, store: Store, host: String): DnsOutcome {
        if (!canCheckHost(context)) return directly(context, host).also { if (it == DnsOutcome.OK) store.verifiedHost = host }
        val outcome = setDns(context, host)
        if (outcome == DnsOutcome.OK) {
            store.verifiedHost = host
            return outcome
        }
        val retryable = outcome != DnsOutcome.INVALID_HOST && outcome != DnsOutcome.NOT_DEVICE_OWNER
        if (retryable && host == store.verifiedHost && writeDnsDirectly(context, host)) return DnsOutcome.SET_UNCHECKED
        return outcome
    }

    private fun directly(context: Context, host: String) =
        if (writeDnsDirectly(context, host)) DnsOutcome.OK else DnsOutcome.FAILURE_SETTING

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
        val settleLateResult = { Locker.worker.execute { runCatching { Locker.reconcile(context) } } }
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
        when (dpm(context).setGlobalPrivateDnsModeSpecifiedHost(Locker.admin(context), host)) {
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR ->
                if (dnsIsSetTo(context, host)) DnsOutcome.OK else DnsOutcome.FAILURE_SETTING
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> DnsOutcome.HOST_NOT_SERVING
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING -> DnsOutcome.FAILURE_SETTING
            else -> DnsOutcome.ERROR
        }
    } catch (e: IllegalArgumentException) {
        DnsOutcome.INVALID_HOST
    } catch (e: SecurityException) {
        if (Locker.isDeviceOwner(context)) DnsOutcome.REFUSED else DnsOutcome.NOT_DEVICE_OWNER
    } catch (e: RuntimeException) {
        Log.e(TAG, "setGlobalPrivateDnsModeSpecifiedHost failed", e)
        DnsOutcome.ERROR
    }

    // Settings.Global.PRIVATE_DNS_SPECIFIER / PRIVATE_DNS_MODE are @hide; these are their values.
    private fun writeDnsDirectly(context: Context, host: String): Boolean = try {
        val dpm = dpm(context)
        val admin = Locker.admin(context)
        dpm.setGlobalSetting(admin, "private_dns_specifier", host)
        dpm.setGlobalSetting(admin, "private_dns_mode", "hostname")
        dnsIsSetTo(context, host)
    } catch (e: RuntimeException) {
        Log.e(TAG, "direct Private DNS write failed", e)
        false
    }
}
