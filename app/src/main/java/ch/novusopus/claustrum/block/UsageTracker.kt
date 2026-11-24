package ch.novusopus.claustrum.block

/**
 * Which app is in front, since when, and whether coming to the front counts
 * as opening it. Pure bookkeeping on monotonic timestamps: the guard feeds it
 * window changes and screen state and persists the time it hands back.
 *
 * - Time accrues only while [accruing]: screen on and the keyguard gone.
 * - An open is an app coming to the front in place of another. Screen off
 *   and on again doesn't change which app is in front, so it isn't one.
 * - Coming back within [graceMs] (via Recents, a share sheet, a permission
 *   dialog) is the same session, not a new open.
 */
class UsageTracker(private val graceMs: Long = GRACE_MS) {

    data class Accrued(val pkg: String, val ms: Long)

    var current: String? = null
        private set

    private var accruing = true
    private var accruingSince: Long? = null
    private var left: String? = null
    private var leftAt = 0L

    /** [pkg] coming to the front at [now] would be a new open (and launch limits apply to it). */
    fun isNewOpen(pkg: String, now: Long): Boolean =
        pkg != current && !(pkg == left && now - leftAt <= graceMs)

    /** [pkg] is in front now. Returns what the app before it accrued since the last hand-over. */
    fun moveTo(pkg: String, now: Long): Accrued? {
        if (pkg == current) return null
        val accrued = take(now)
        current?.let { left = it; leftAt = now }
        current = pkg
        accruingSince = if (accruing) now else null
        return accrued
    }

    /** Screen on and unlocked (true) or not. Returns what accrued until now. */
    fun setAccruing(on: Boolean, now: Long): Accrued? {
        if (on == accruing) return null
        val accrued = take(now)
        accruing = on
        accruingSince = if (on && current != null) now else null
        return accrued
    }

    /** Hands over what the app in front accrued since the last hand-over, and counts on from [now]. */
    fun take(now: Long): Accrued? {
        val pkg = current ?: return null
        val since = accruingSince ?: return null
        accruingSince = now
        val ms = now - since
        return if (ms > 0) Accrued(pkg, ms) else null
    }

    /** Accrued by the app in front and not handed over yet. */
    fun pending(now: Long): Long = accruingSince?.let { (now - it).coerceAtLeast(0) } ?: 0

    companion object {
        const val GRACE_MS = 5_000L
    }
}
