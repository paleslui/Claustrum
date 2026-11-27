package ch.novusopus.claustrum.block

import java.time.Instant
import java.time.ZonedDateTime

/**
 * Usage so far in the current hour and day, per app (package) and per
 * counted site ([Sites.key]), including what's in front right now.
 */
interface UsageView {
    fun usedMs(pkg: String, period: Period): Long
    fun launches(pkg: String, period: Period): Int

    /** Every app or site with any use or open today. */
    fun packages(): Set<String>
}

/** A fixed [UsageView], for tests and as the guard's in-memory snapshot. */
data class UsageSnapshot(
    val hourMs: Map<String, Long> = emptyMap(),
    val dayMs: Map<String, Long> = emptyMap(),
    val hourLaunches: Map<String, Int> = emptyMap(),
    val dayLaunches: Map<String, Int> = emptyMap(),
) : UsageView {
    override fun usedMs(pkg: String, period: Period) =
        (if (period == Period.HOUR) hourMs else dayMs)[pkg] ?: 0L

    override fun launches(pkg: String, period: Period) =
        (if (period == Period.HOUR) hourLaunches else dayLaunches)[pkg] ?: 0

    override fun packages() = dayMs.keys + dayLaunches.keys + hourMs.keys + hourLaunches.keys
}

/**
 * Where the phone is, for location and Wi-Fi conditions.
 * @property location a recent fix; null: unknown.
 * @property wifi the names of the Wi-Fi networks connected to (empty: none); null: unknown.
 */
data class Surroundings(val location: LatLon? = null, val wifi: Set<String>? = null)

/** What may be blocked: an app, or a page in a supported browser. */
sealed interface Subject {
    data class App(val pkg: String) : Subject

    /** A page: [host] from the address bar (null: none readable), [texts] the address bar's text and the title, for keywords. */
    data class Page(val host: String?, val texts: List<String>) : Subject
}

/**
 * Which apps a schedule applies to. [neverBlock] wins over every list
 * (Claustrum, phone, launcher, Proton VPN, …). An allowlist schedule applies
 * to every [launchable] app that isn't listed. [unsupportedBrowsers] are
 * the browsers whose address Claustrum can't read.
 */
class Targets(
    private val launchable: Set<String>,
    val neverBlock: Set<String>,
    private val unsupportedBrowsers: Set<String> = emptySet(),
) {
    /** [schedule] applies to [key]: an app's package, or a counted site ([Sites.key]). */
    fun includes(schedule: Schedule, key: String): Boolean = when {
        Sites.isKey(key) -> Sites.matchesAny(schedule.sites, Sites.siteOf(key))
        key in neverBlock -> false
        schedule.blockUnsupportedBrowsers && key in unsupportedBrowsers -> true
        schedule.mode == TargetMode.BLOCK_LISTED -> key in schedule.apps
        else -> key !in schedule.apps && key in launchable
    }

    /** The same, with [pkg] counted as an unsupported browser too (a supported one whose address can't be read right now). */
    fun withUnsupported(pkg: String) = Targets(launchable, neverBlock, unsupportedBrowsers + pkg)

    fun applies(schedule: Schedule, subject: Subject): Boolean = when (subject) {
        is Subject.App -> includes(schedule, subject.pkg)
        is Subject.Page -> Sites.pageMatches(schedule, subject.host, subject.texts)
    }
}

/** Why something is blocked, for the block screen. */
sealed interface Reason {
    data class Quick(val until: ZonedDateTime?) : Reason
    data object Always : Reason
    /** Inside a time window that ends at [until] (null: not within a week). */
    data class Window(val until: ZonedDateTime?) : Reason
    data class UsageUsedUp(val minutes: Int, val period: Period, val resetsAt: ZonedDateTime) : Reason
    data class LaunchesUsedUp(val used: Int, val limit: Int, val period: Period, val resetsAt: ZonedDateTime) : Reason
    /** At (or away from) the place; [known] false: no location, and the condition counts as met. */
    data class AtPlace(val inside: Boolean, val known: Boolean) : Reason
    /** On the Wi-Fi network [ssid]; null: unknown, and the condition counts as met. */
    data class OnWifi(val ssid: String?) : Reason
}

/** One schedule (or the Quick Block, [scheduleId] null) that blocks an app right now. */
data class Block(
    val scheduleId: String?,
    val name: String,
    val icon: String,
    val allowList: Boolean,
    val reasons: List<Reason>,
    /** When this block lets go: as soon as its first condition stops holding. Null: not foreseeable. */
    val until: ZonedDateTime?,
)

/** A usage limit (per [period]) about to run out while the app stays in front. */
data class Warning(val scheduleId: String, val name: String, val runsOutAt: ZonedDateTime, val period: Period)

data class Verdict(
    val blocks: List<Block>,
    /** The next moment the verdict may change on its own (a window starts, a quota runs out, an hour turns). */
    val recheckAt: ZonedDateTime?,
    val warnings: List<Warning>,
) {
    val blocked: Boolean get() = blocks.isNotEmpty()

    /**
     * When every block that holds now has let go. Another may take over
     * then; [Engine.freeAt] follows that through. Null: not foreseeable.
     */
    val until: ZonedDateTime?
        get() = if (blocks.isEmpty() || blocks.any { it.until == null }) null else blocks.maxOf { it.until!! }
}

/**
 * Decides whether an app or a page is blocked, and whether an app's
 * notifications are. Pure: everything it needs is passed in. Schedules may
 * overlap; something is blocked if any of them blocks it.
 */
object Engine {

    /**
     * @param ongoing the app (or site) is already in front and its open was
     *   counted (it was allowed when it opened). Launch limits refuse only new opens.
     */
    fun evaluate(
        rules: Rules,
        subject: Subject,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        ongoing: Boolean,
        env: Surroundings = Surroundings(),
    ): Verdict {
        val blocks = mutableListOf<Block>()
        val changes = mutableListOf<ZonedDateTime>()
        val warnings = mutableListOf<Warning>()
        val nowMs = now.toInstant().toEpochMilli()

        val quick = rules.quickBlock
        if (subject is Subject.App && quick != null && quick.isActive(nowMs) &&
            subject.pkg in quick.apps && subject.pkg !in targets.neverBlock
        ) {
            val until = quick.untilMs?.let { Instant.ofEpochMilli(it).atZone(now.zone) }
            blocks += Block(null, "", "", false, listOf(Reason.Quick(until)), until)
            until?.let(changes::add)
        }

        for (schedule in rules.schedules) {
            if (!schedule.enabled || !schedule.blockLaunch || !targets.applies(schedule, subject)) continue
            val states = conditionsOf(schedule).map { state(it, schedule, now, usage, targets, ongoing, env) }
            states.mapNotNullTo(changes) { it.changeAt }
            if (states.all { it.holds }) {
                blocks += blockOf(schedule, states)
            } else {
                warningFor(schedule, states)?.let(warnings::add)
            }
        }

        val recheck = changes.filter { it.isAfter(now) }.minByOrNull { it.toInstant() }
        return Verdict(blocks, recheck, warnings)
    }

    /** [evaluate] for an app. */
    fun evaluate(
        rules: Rules,
        pkg: String,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        ongoing: Boolean,
        env: Surroundings = Surroundings(),
    ): Verdict = evaluate(rules, Subject.App(pkg), now, usage, targets, ongoing, env)

    /**
     * The schedule that silences [pkg]'s notifications right now, if any:
     * one with "block notifications" that applies to the app and whose
     * conditions all hold. A used-up launch limit counts as holding.
     */
    fun silencing(
        rules: Rules,
        pkg: String,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        env: Surroundings = Surroundings(),
    ): Block? {
        for (schedule in rules.schedules) {
            if (!schedule.enabled || !schedule.blockNotifications || !targets.includes(schedule, pkg)) continue
            val states = conditionsOf(schedule).map { state(it, schedule, now, usage, targets, ongoing = false, env) }
            if (states.all { it.holds }) return blockOf(schedule, states)
        }
        return null
    }

    private const val MAX_STEPS = 20

    /**
     * When [subject] can next be opened, if nothing is used meanwhile and
     * the surroundings stay as they are: each block's end is checked in
     * turn, so a block that hands over to another (9–12, then 12–14; a
     * Quick Block, then a schedule) gives the later time. Null: not
     * foreseeable (Always, a place, or no end within a week).
     */
    fun freeAt(
        rules: Rules,
        subject: Subject,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        env: Surroundings = Surroundings(),
    ): ZonedDateTime? {
        var at = now
        repeat(MAX_STEPS) {
            val verdict = evaluate(rules, subject, at, projected(usage, now, at), targets, ongoing = false, env)
            if (!verdict.blocked) return at
            val next = verdict.until ?: return null
            if (!next.isAfter(at)) return null
            at = next
        }
        return null
    }

    fun freeAt(
        rules: Rules,
        pkg: String,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        env: Surroundings = Surroundings(),
    ): ZonedDateTime? = freeAt(rules, Subject.App(pkg), now, usage, targets, env)

    /** [usage] as it will be at [at], with nothing used in between: hours and days that ended start from zero. */
    private fun projected(usage: UsageView, now: ZonedDateTime, at: ZonedDateTime): UsageView {
        if (at == now) return usage
        val dayOver = !at.isBefore(Periods.nextDay(now))
        val hourOver = dayOver || !at.isBefore(Periods.nextHour(now))
        return object : UsageView {
            private fun over(period: Period) = if (period == Period.HOUR) hourOver else dayOver
            override fun usedMs(pkg: String, period: Period) = if (over(period)) 0 else usage.usedMs(pkg, period)
            override fun launches(pkg: String, period: Period) = if (over(period)) 0 else usage.launches(pkg, period)
            override fun packages() = if (dayOver) emptySet() else usage.packages()
        }
    }

    /** Whether [schedule]'s conditions all hold right now (for new opens). For lists, widgets and the main screen. */
    fun isBlocking(
        schedule: Schedule,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        env: Surroundings = Surroundings(),
    ): Boolean = schedule.enabled &&
        conditionsOf(schedule).all { state(it, schedule, now, usage, targets, ongoing = false, env).holds }

    /** Milliseconds used (usage limit) or opens (launch limit) so far, for lists and the widget. */
    fun used(schedule: Schedule, condition: Condition, usage: UsageView, targets: Targets): Long = when (condition) {
        is Condition.UsageLimit -> usedMs(schedule, condition.period, usage, targets)
        is Condition.LaunchLimit -> launches(schedule, condition.period, usage, targets).toLong()
        else -> 0
    }

    private fun conditionsOf(schedule: Schedule) = schedule.conditions.ifEmpty { listOf(Condition.Always) }

    private fun blockOf(schedule: Schedule, states: List<State>) = Block(
        scheduleId = schedule.id,
        name = schedule.name,
        icon = schedule.icon,
        allowList = schedule.mode == TargetMode.ALLOW_LISTED,
        reasons = states.mapNotNull { it.reason },
        until = states.mapNotNull { it.releaseAt }.minByOrNull { it.toInstant() },
    )

    /**
     * @property releaseAt while it holds: when it stops (null: not foreseeable).
     * @property changeAt when it may next switch on its own, for the recheck timer.
     * @property runsOutAt a usage limit not yet reached: when it will be, if the app stays in front.
     */
    private class State(
        val holds: Boolean,
        val reason: Reason?,
        val releaseAt: ZonedDateTime?,
        val changeAt: ZonedDateTime?,
        val runsOutAt: ZonedDateTime? = null,
        val period: Period? = null,
    )

    private fun state(
        condition: Condition,
        schedule: Schedule,
        now: ZonedDateTime,
        usage: UsageView,
        targets: Targets,
        ongoing: Boolean,
        env: Surroundings,
    ): State = when (condition) {
        Condition.Always -> State(true, Reason.Always, null, null)

        is Condition.Time -> {
            val holds = TimeRules.holds(condition, now)
            val until = if (holds) TimeRules.until(condition, now) else null
            State(holds, Reason.Window(until), until, TimeRules.nextChange(condition, now))
        }

        is Condition.UsageLimit -> {
            val used = usedMs(schedule, condition.period, usage, targets)
            val limit = condition.minutes * 60_000L
            val reset = Periods.next(condition.period, now)
            if (used >= limit) {
                State(true, Reason.UsageUsedUp(condition.minutes, condition.period, reset), reset, reset)
            } else {
                val runsOut = now.plusNanos((limit - used) * 1_000_000)
                val beforeReset = runsOut.isBefore(reset)
                State(false, null, null, if (beforeReset) runsOut else reset, if (beforeReset) runsOut else null, condition.period)
            }
        }

        is Condition.LaunchLimit -> {
            val count = launches(schedule, condition.period, usage, targets)
            val reset = Periods.next(condition.period, now)
            val reached = count >= condition.count
            State(
                holds = reached && !ongoing,
                reason = Reason.LaunchesUsedUp(count, condition.count, condition.period, reset),
                releaseAt = reset,
                changeAt = if (reached) reset else null,
            )
        }

        // Places and networks change when the phone moves, not at a time: the guard re-looks when they do.
        is Condition.Place -> {
            val here = env.location
            val holds = if (here == null) condition.unknownHolds else Geo.inside(here, condition.center, condition.radiusM) == condition.inside
            State(holds, Reason.AtPlace(condition.inside, known = here != null), null, null)
        }

        is Condition.Wifi -> {
            val connected = env.wifi
            val holds = if (connected == null) condition.unknownHolds else connected.any { it in condition.ssids }
            State(holds, Reason.OnWifi(connected?.firstOrNull { it in condition.ssids }), null, null)
        }
    }

    /** Warn when the only thing still missing for a block is a usage limit that will run out soon. */
    private fun warningFor(schedule: Schedule, states: List<State>): Warning? {
        val missing = states.filter { !it.holds }.singleOrNull() ?: return null
        val runsOut = missing.runsOutAt ?: return null
        val period = missing.period ?: return null
        val othersStillHold = states.all { it.holds.not() || it.releaseAt == null || it.releaseAt.isAfter(runsOut) }
        return if (othersStillHold) Warning(schedule.id, schedule.name, runsOut, period) else null
    }

    private fun usedMs(schedule: Schedule, period: Period, usage: UsageView, targets: Targets): Long =
        usage.packages().filter { targets.includes(schedule, it) }.sumOf { usage.usedMs(it, period) }

    private fun launches(schedule: Schedule, period: Period, usage: UsageView, targets: Targets): Int =
        usage.packages().filter { targets.includes(schedule, it) }.sumOf { usage.launches(it, period) }
}
