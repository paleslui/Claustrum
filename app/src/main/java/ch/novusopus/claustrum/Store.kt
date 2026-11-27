package ch.novusopus.claustrum

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64

/**
 * Everything Claustrum remembers, in app-private storage. Never the plaintext
 * code — only its salt and hash. Writes use commit(), so state is on disk
 * before a lock or unlock goes on to touch the device; call it off the main thread.
 */
@SuppressLint("ApplySharedPref")
class Store(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("claustrum", Context.MODE_PRIVATE)

    val isConfigured get() = host != null && codeHash != null

    var host: String?
        get() = prefs.getString(HOST, null)
        set(value) = edit { putString(HOST, value) }

    /**
     * The last host Android itself accepted (its DNS-over-TLS check passed).
     * Only that host may be put back without the check, see Locker.putDns.
     */
    var verifiedHost: String?
        get() = prefs.getString(VERIFIED_HOST, null)
        set(value) = edit { putString(VERIFIED_HOST, value) }

    var codeHash: CodeHash?
        get() {
            val salt = prefs.getString(SALT, null) ?: return null
            val hash = prefs.getString(HASH, null) ?: return null
            return CodeHash(decode(salt), prefs.getInt(ITERATIONS, 0), decode(hash))
        }
        set(value) = edit {
            if (value == null) {
                remove(SALT); remove(HASH); remove(ITERATIONS)
            } else {
                putString(SALT, encode(value.salt))
                putString(HASH, encode(value.hash))
                putInt(ITERATIONS, value.iterations)
            }
        }

    /** Device-owner mode only: also block debugging features (ADB) while locked. */
    var hardened: Boolean
        get() = prefs.getBoolean(HARDENED, false)
        set(value) = edit { putBoolean(HARDENED, value) }

    /** Set while unlocked; null means locked. */
    var unlockUntil: Deadline?
        get() = getDeadline(UNLOCK)
        set(value) = edit { putDeadline(UNLOCK, value) }

    /** A correct code waiting out Strict Mode's cooldown: when it unlocks. Null: none. */
    var pendingUnlock: Deadline?
        get() = getDeadline(PENDING_UNLOCK)
        set(value) = edit { putDeadline(PENDING_UNLOCK, value) }

    /** Wrong codes in a row; the next try waits [Backoff.waitMs] of this. */
    var failures: Int
        get() = prefs.getInt(FAILURES, 0)
        set(value) = edit { putInt(FAILURES, value) }

    var nextAttempt: Deadline?
        get() = getDeadline(NEXT_ATTEMPT)
        set(value) = edit { putDeadline(NEXT_ATTEMPT, value) }

    /** Outcome of the last attempt to put the Private DNS host in place. */
    var dnsOutcome: DnsOutcome?
        get() = prefs.getString(DNS_OUTCOME, null)?.let { name -> DnsOutcome.entries.firstOrNull { it.name == name } }
        set(value) = edit { putString(DNS_OUTCOME, value?.name) }

    /** Failed DNS attempts in a row while locked; spaces out the retries. */
    var dnsFailures: Int
        get() = prefs.getInt(DNS_FAILURES, 0)
        set(value) = edit { putInt(DNS_FAILURES, value) }

    /** Boot count when the guard (accessibility service) last connected; -1: never. */
    var guardBoot: Int
        get() = prefs.getInt(GUARD_BOOT, -1)
        set(value) = edit { putInt(GUARD_BOOT, value) }

    /** Wall time the guard was last known to run. */
    var guardSeenAt: Long?
        get() = prefs.getLong(GUARD_SEEN, 0).takeIf { it > 0 }
        set(value) = edit { if (value == null) remove(GUARD_SEEN) else putLong(GUARD_SEEN, value) }

    /** Wall time the guard was first found switched off while set up; null while it runs. */
    var guardOffSince: Long?
        get() = prefs.getLong(GUARD_OFF, 0).takeIf { it > 0 }
        set(value) = edit { if (value == null) remove(GUARD_OFF) else putLong(GUARD_OFF, value) }

    /** Wall time the guard was first seen switched on but not running; cleared when it connects. */
    var guardMissingAt: Long?
        get() = prefs.getLong(GUARD_MISSING, 0).takeIf { it > 0 }
        set(value) = edit { if (value == null) remove(GUARD_MISSING) else putLong(GUARD_MISSING, value) }

    /** The last stretch without the guard (wall times), until acknowledged on the health screen. */
    var guardGap: LongRange?
        get() = if (prefs.contains(GAP_FROM)) prefs.getLong(GAP_FROM, 0)..prefs.getLong(GAP_TO, 0) else null
        set(value) = edit {
            if (value == null) {
                remove(GAP_FROM); remove(GAP_TO)
            } else {
                putLong(GAP_FROM, value.first); putLong(GAP_TO, value.last)
            }
        }

    /** Debug builds only: log every window for calibrating the detection rules. */
    var inspector: Boolean
        get() = prefs.getBoolean(INSPECTOR, false)
        set(value) = edit { putBoolean(INSPECTOR, value) }

    fun register(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun unregister(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    fun clear() {
        prefs.edit().clear().commit()
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).commit()
    }

    private fun getDeadline(key: String): Deadline? {
        if (!prefs.contains("$key.wall")) return null
        return Deadline(
            wallMs = prefs.getLong("$key.wall", 0),
            elapsedMs = prefs.getLong("$key.elapsed", 0),
            bootCount = prefs.getInt("$key.boot", -1),
        )
    }

    private fun SharedPreferences.Editor.putDeadline(key: String, value: Deadline?) {
        if (value == null) {
            remove("$key.wall"); remove("$key.elapsed"); remove("$key.boot")
        } else {
            putLong("$key.wall", value.wallMs)
            putLong("$key.elapsed", value.elapsedMs)
            putInt("$key.boot", value.bootCount)
        }
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val HOST = "host"
        const val VERIFIED_HOST = "host.verified"
        const val SALT = "code.salt"
        const val HASH = "code.hash"
        const val ITERATIONS = "code.iterations"
        const val HARDENED = "hardened"
        const val UNLOCK = "unlock"
        const val PENDING_UNLOCK = "pendingUnlock"
        const val FAILURES = "failures"
        const val NEXT_ATTEMPT = "nextAttempt"
        const val DNS_OUTCOME = "dns.outcome"
        const val DNS_FAILURES = "dns.failures"
        const val GUARD_BOOT = "guard.boot"
        const val GUARD_SEEN = "guard.seen"
        const val GUARD_OFF = "guard.off"
        const val GUARD_MISSING = "guard.missing"
        const val GAP_FROM = "guard.gap.from"
        const val GAP_TO = "guard.gap.to"
        const val INSPECTOR = "inspector"
    }

    /** Keys the guard reacts to: set up or removed, the unlock window opened or closed, the Inspector switched. */
    fun isGuardKey(key: String?) =
        key == null || key.startsWith(UNLOCK) || key == HASH || key == HOST || key == INSPECTOR
}
