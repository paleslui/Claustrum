package ch.novusopus.claustrum

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * A reading of both clocks. Within one boot the monotonic clock is the truth,
 * so moving the wall clock can't stretch the unlock window. Across a reboot
 * only the wall clock is left, which [Deadline.remaining] treats with suspicion.
 */
data class Now(val wallMs: Long, val elapsedMs: Long, val bootCount: Int) {
    companion object {
        fun read(context: Context) = Now(
            wallMs = System.currentTimeMillis(),
            elapsedMs = SystemClock.elapsedRealtime(),
            bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
        )
    }
}

data class Deadline(val wallMs: Long, val elapsedMs: Long, val bootCount: Int) {

    /**
     * Milliseconds left, never more than [maxMs]. After a reboot a wall-clock
     * answer outside 0..[maxMs] means the clock was moved, and counts as expired.
     */
    fun remaining(now: Now, maxMs: Long): Long {
        val sameBoot = bootCount != -1 && now.bootCount == bootCount && now.elapsedMs >= elapsedMs - maxMs
        if (sameBoot) return (elapsedMs - now.elapsedMs).coerceIn(0, maxMs)
        val left = wallMs - now.wallMs
        return if (left in 1..maxMs) left else 0
    }

    companion object {
        fun after(now: Now, durationMs: Long) =
            Deadline(now.wallMs + durationMs, now.elapsedMs + durationMs, now.bootCount)
    }
}

object Backoff {
    private val WAIT_SECONDS = longArrayOf(5, 10, 30, 60, 120, 300)

    /** Wait after the [failures]-th wrong code in a row (1-based): 5 s, 10 s, 30 s, … 5 min. */
    fun waitMs(failures: Int): Long =
        if (failures <= 0) 0 else WAIT_SECONDS[minOf(failures, WAIT_SECONDS.size) - 1] * 1000

    /** Max wait anywhere in the schedule; bounds a [Deadline] read after a reboot. */
    val MAX_MS = WAIT_SECONDS.last() * 1000

    private val DNS_RETRY_MINUTES = longArrayOf(1, 2, 5, 10, 15)

    /** Pause before retry number [attempt] (1-based) of a Private DNS change that failed. */
    fun dnsRetryMs(attempt: Int): Long =
        DNS_RETRY_MINUTES[(attempt.coerceAtLeast(1) - 1).coerceAtMost(DNS_RETRY_MINUTES.size - 1)] * 60_000
}
