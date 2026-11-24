package ch.novusopus.claustrum.block

/** A change that would let something through that was blocked before. */
sealed interface Loosening {
    data class ScheduleRemoved(val name: String) : Loosening
    data class ScheduleDisabled(val name: String) : Loosening
    data class FewerApps(val name: String) : Loosening
    data class WeakerConditions(val name: String) : Loosening
    data object QuickBlockWeakened : Loosening
    data object StrictModeOff : Loosening
}

/**
 * Strict Mode's judge: is a new set of rules at least as strict as the old
 * one? While locked, only changes that pass are saved without the code.
 *
 * "At least as strict" means: whenever the old rules block an app, the new
 * ones do too. It is decided per schedule, conservatively (when unsure, it
 * counts as loosening):
 *
 *  - the schedule must still exist and, if it was enabled, still be enabled;
 *  - it must apply to at least the same apps;
 *  - every new condition must be implied by some old condition. Because a
 *    schedule blocks only while ALL its conditions hold, adding a condition
 *    makes it block less often: adding one is loosening, removing one is
 *    tightening. Within a condition: more time windows or weekdays, a lower
 *    limit, or "per day" instead of "per hour" tighten.
 *
 * New schedules are always fine, and so are names and icons.
 * Phase B: website/keyword lists and notification blocking get their own
 * "must contain the old" rule here, location/Wi-Fi conditions their own [implies] case.
 */
object Strictness {

    fun loosenings(old: Rules, new: Rules, nowMs: Long): List<Loosening> {
        val found = mutableListOf<Loosening>()
        for (before in old.schedules) {
            if (!before.enabled) continue
            val after = new.schedules.firstOrNull { it.id == before.id }
            when {
                after == null -> found += Loosening.ScheduleRemoved(before.name)
                !after.enabled -> found += Loosening.ScheduleDisabled(before.name)
                else -> {
                    if (!appliesToAtLeast(before, after)) found += Loosening.FewerApps(before.name)
                    if (!atLeastAsStrict(before.conditions, after.conditions)) found += Loosening.WeakerConditions(before.name)
                }
            }
        }
        if (quickBlockWeakened(old.quickBlock, new.quickBlock, nowMs)) found += Loosening.QuickBlockWeakened
        if (old.strict && !new.strict) found += Loosening.StrictModeOff
        return found
    }

    /** Every app [before] applies to, [after] applies to as well (whatever apps get installed later). */
    fun appliesToAtLeast(before: Schedule, after: Schedule): Boolean = when (before.mode) {
        TargetMode.BLOCK_LISTED -> when (after.mode) {
            TargetMode.BLOCK_LISTED -> after.apps.containsAll(before.apps)
            // "Everything but X" covers the old list as long as none of it is in X.
            TargetMode.ALLOW_LISTED -> before.apps.none { it in after.apps }
        }
        TargetMode.ALLOW_LISTED -> when (after.mode) {
            TargetMode.ALLOW_LISTED -> before.apps.containsAll(after.apps)
            // A fixed list never covers "everything else", which grows with each install.
            TargetMode.BLOCK_LISTED -> false
        }
    }

    /** Whenever all of [before] hold, all of [after] hold too. */
    fun atLeastAsStrict(before: List<Condition>, after: List<Condition>): Boolean {
        val old = before.ifEmpty { listOf(Condition.Always) }
        val new = after.ifEmpty { listOf(Condition.Always) }
        return new.all { n -> old.any { o -> implies(o, n) } }
    }

    /** Whenever [a] holds, [b] holds. */
    fun implies(a: Condition, b: Condition): Boolean = when {
        b == Condition.Always -> true
        a is Condition.Time && b is Condition.Time -> {
            val bigger = TimeRules.coverage(b)
            val smaller = TimeRules.coverage(a)
            smaller.andNot(bigger)
            smaller.isEmpty
        }
        // An hour's use (or opens) is part of the day's, so a limit reached per hour is reached per day too.
        a is Condition.UsageLimit && b is Condition.UsageLimit ->
            b.minutes <= a.minutes && periodImplies(a.period, b.period)
        a is Condition.LaunchLimit && b is Condition.LaunchLimit ->
            b.count <= a.count && periodImplies(a.period, b.period)
        else -> false
    }

    private fun periodImplies(a: Period, b: Period) = a == b || (a == Period.HOUR && b == Period.DAY)

    private fun quickBlockWeakened(before: QuickBlock?, after: QuickBlock?, nowMs: Long): Boolean {
        if (before == null || !before.isActive(nowMs)) return false
        if (after == null || !after.apps.containsAll(before.apps)) return true
        val oldUntil = before.untilMs ?: return after.untilMs != null
        val newUntil = after.untilMs ?: return false
        return newUntil < oldUntil
    }
}
