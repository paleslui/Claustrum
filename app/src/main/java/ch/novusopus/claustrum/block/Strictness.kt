package ch.novusopus.claustrum.block

/** A change that would let something through that was blocked before. */
sealed interface Loosening {
    data class ScheduleRemoved(val name: String) : Loosening
    data class ScheduleDisabled(val name: String) : Loosening
    data class FewerApps(val name: String) : Loosening
    data class FewerSites(val name: String) : Loosening
    data class WeakerConditions(val name: String) : Loosening
    data class LaunchUnblocked(val name: String) : Loosening
    data class NotificationsUnblocked(val name: String) : Loosening
    data object QuickBlockWeakened : Loosening
    data object StrictModeOff : Loosening
    data class ExtraOff(val extra: Extra) : Loosening
}

/** Strict Mode's extras, for naming the one switched off. */
enum class Extra { INSTALL, UNINSTALL, RECENTS, SETTINGS, COOLDOWN, CHARGER, OUTSIDE_SCHEDULES }

/**
 * Strict Mode's judge: is a new set of rules at least as strict as the old
 * one? While locked, only changes that pass are saved without the code.
 *
 * "At least as strict" means: whenever the old rules block something, the
 * new ones do too. It is decided per schedule, conservatively (when unsure,
 * it counts as loosening):
 *
 *  - the schedule must still exist and, if it was enabled, still be enabled;
 *  - it must apply to at least the same apps, websites and keywords, and
 *    keep blocking opening and notifications if it did;
 *  - every new condition must be implied by some old condition. Because a
 *    schedule blocks only while ALL its conditions hold, adding a condition
 *    makes it block less often: adding one is loosening, removing one is
 *    tightening. Within a condition: more time windows or weekdays, a lower
 *    limit, "per day" instead of "per hour", a bigger circle (or a smaller
 *    one for "outside"), more Wi-Fi networks tighten.
 *
 * New schedules are always fine, and so are names and icons. Each of
 * Strict Mode's extras may be switched on, never off.
 */
object Strictness {

    /**
     * @param launchable the apps with a launcher icon right now, which an
     *   allowlist covers; null (unknown): switching a blocklist to an
     *   allowlist counts as loosening.
     */
    fun loosenings(old: Rules, new: Rules, nowMs: Long, launchable: Set<String>? = null): List<Loosening> {
        val found = mutableListOf<Loosening>()
        for (before in old.schedules) {
            if (!before.enabled) continue
            val after = new.schedules.firstOrNull { it.id == before.id }
            when {
                after == null -> found += Loosening.ScheduleRemoved(before.name)
                !after.enabled -> found += Loosening.ScheduleDisabled(before.name)
                else -> {
                    if (!appliesToAtLeast(before, after, launchable)) found += Loosening.FewerApps(before.name)
                    if (!coversSites(before, after)) found += Loosening.FewerSites(before.name)
                    if (!atLeastAsStrict(before.conditions, after.conditions)) found += Loosening.WeakerConditions(before.name)
                    if (before.blockLaunch && !after.blockLaunch) found += Loosening.LaunchUnblocked(before.name)
                    if (before.blockNotifications && !after.blockNotifications) found += Loosening.NotificationsUnblocked(before.name)
                }
            }
        }
        if (quickBlockWeakened(old.quickBlock, new.quickBlock, nowMs)) found += Loosening.QuickBlockWeakened
        if (old.strict && !new.strict) found += Loosening.StrictModeOff
        extrasOff(old.extras, new.extras).mapTo(found) { Loosening.ExtraOff(it) }
        return found
    }

    /** Every app [before] applies to, [after] applies to as well (whatever apps get installed later). */
    fun appliesToAtLeast(before: Schedule, after: Schedule, launchable: Set<String>? = null): Boolean {
        // Which apps are unsupported browsers changes with each install: only the flag itself can keep them covered.
        if (before.blockUnsupportedBrowsers && !after.blockUnsupportedBrowsers) return false
        return when (before.mode) {
            TargetMode.BLOCK_LISTED -> when (after.mode) {
                TargetMode.BLOCK_LISTED -> after.apps.containsAll(before.apps)
                // "Everything but X" covers the old list as long as none of it is in X, and all of it
                // has a launcher icon: an allowlist only covers those.
                TargetMode.ALLOW_LISTED ->
                    before.apps.none { it in after.apps } && launchable != null && launchable.containsAll(before.apps)
            }
            TargetMode.ALLOW_LISTED -> when (after.mode) {
                TargetMode.ALLOW_LISTED -> before.apps.containsAll(after.apps)
                // A fixed list never covers "everything else", which grows with each install.
                TargetMode.BLOCK_LISTED -> false
            }
        }
    }

    /**
     * Every page [before] blocks, [after] blocks too: each old site is
     * covered by a new one (the same, or a parent domain), and each old
     * keyword contains a new one (a page containing "pornhub" contains "porn").
     */
    fun coversSites(before: Schedule, after: Schedule): Boolean =
        before.sites.all { old -> after.sites.any { Sites.matches(it, old) } } &&
            before.keywords.all { old -> after.keywords.any { old.contains(it, ignoreCase = true) } }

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
        a is Condition.Place && b is Condition.Place -> placeImplies(a, b)
        a is Condition.Wifi && b is Condition.Wifi ->
            b.ssids.containsAll(a.ssids) && (!a.unknownHolds || b.unknownHolds)
        else -> false
    }

    private fun periodImplies(a: Period, b: Period) = a == b || (a == Period.HOUR && b == Period.DAY)

    /** Inside: [a]'s circle lies within [b]'s. Outside: [b]'s lies within [a]'s. Unknown must count at least as much. */
    private fun placeImplies(a: Condition.Place, b: Condition.Place): Boolean {
        if (a.inside != b.inside) return false
        if (a.unknownHolds && !b.unknownHolds) return false
        // No tolerance: any slack would let a circle shrink (or move) a little with every save.
        // The editor keeps the stored point as it is unless it's typed anew.
        if (a.center == b.center) return if (a.inside) a.radiusM <= b.radiusM else b.radiusM <= a.radiusM
        val d = Geo.distanceM(a.center, b.center)
        return if (a.inside) d + a.radiusM <= b.radiusM else d + b.radiusM <= a.radiusM
    }

    private fun quickBlockWeakened(before: QuickBlock?, after: QuickBlock?, nowMs: Long): Boolean {
        if (before == null || !before.isActive(nowMs)) return false
        if (after == null || !after.isActive(nowMs) || !after.apps.containsAll(before.apps)) return true
        val oldUntil = before.untilMs ?: return after.untilMs != null
        val newUntil = after.untilMs ?: return false
        return newUntil < oldUntil
    }

    private fun extrasOff(old: StrictExtras, new: StrictExtras): List<Extra> = buildList {
        if (old.noInstall && !new.noInstall) add(Extra.INSTALL)
        if (old.noUninstall && !new.noUninstall) add(Extra.UNINSTALL)
        if (old.noRecents && !new.noRecents) add(Extra.RECENTS)
        if (old.noSettings && !new.noSettings) add(Extra.SETTINGS)
        if (new.cooldownMinutes < old.cooldownMinutes) add(Extra.COOLDOWN)
        if (old.needsCharger && !new.needsCharger) add(Extra.CHARGER)
        if (old.outsideSchedulesOnly && !new.outsideSchedulesOnly) add(Extra.OUTSIDE_SCHEDULES)
    }
}
