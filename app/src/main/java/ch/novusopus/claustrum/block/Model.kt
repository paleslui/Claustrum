package ch.novusopus.claustrum.block

import java.time.DayOfWeek

/*
 * What Claustrum blocks. Plain data with no Android types, so everything
 * built on it (Engine, Strictness, RulesJson) runs in ordinary unit tests.
 *
 * Phase B slots in without changing what's here:
 *  - website/keyword lists, "block unsupported browsers" and "block
 *    notifications" become further fields of [Schedule] (with defaults, so
 *    stored rules stay readable);
 *  - location and Wi-Fi become further [Condition]s, evaluated by Engine
 *    from extra signals passed alongside the usage;
 *  - Strictness gets one rule per new field or condition.
 */

enum class Period { HOUR, DAY }

/**
 * A stretch of the day in minutes after midnight: [startMinute] 0..1439,
 * [endMinute] 0..1440 (1440 is the midnight at the end of the day). An end
 * at or before the start runs past midnight into the next day, and
 * start == end is a full 24 hours. A window belongs to the day it starts on.
 */
data class TimeWindow(val startMinute: Int, val endMinute: Int) {
    init {
        require(startMinute in 0 until MINUTES_PER_DAY) { "start $startMinute" }
        require(endMinute in 0..MINUTES_PER_DAY) { "end $endMinute" }
    }

    val crossesMidnight: Boolean get() = endMinute <= startMinute

    val minutes: Int get() =
        if (crossesMidnight) MINUTES_PER_DAY - startMinute + endMinute else endMinute - startMinute

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
    }
}

/** One requirement for a schedule to block. A schedule blocks while all of its conditions hold (AND). */
sealed interface Condition {
    /** Holds all the time. */
    data object Always : Condition

    /** Holds inside any of [windows] on [days] (the day a window starts). */
    data class Time(val days: Set<DayOfWeek>, val windows: List<TimeWindow>) : Condition

    /**
     * Holds once the schedule's apps, added together, have been in front for
     * [minutes] in the current clock hour (resets at :00) or day (resets at 00:00).
     */
    data class UsageLimit(val minutes: Int, val period: Period) : Condition

    /**
     * Holds for new opens once the schedule's apps, added together, have
     * been opened [count] times in the current hour or day. An app already
     * open stays open; only the next open is refused.
     */
    data class LaunchLimit(val count: Int, val period: Period) : Condition
}

enum class TargetMode {
    /** The listed apps are blocked. */
    BLOCK_LISTED,

    /** Only the listed apps are allowed; every other launchable app is blocked. */
    ALLOW_LISTED,
}

data class Schedule(
    val id: String,
    val name: String,
    val icon: String,
    val enabled: Boolean = true,
    val mode: TargetMode = TargetMode.BLOCK_LISTED,
    val apps: Set<String> = emptySet(),
    /** All must hold. Never empty: [Condition.Always] if nothing else. */
    val conditions: List<Condition> = listOf(Condition.Always),
)

/** "Block these apps now": until [untilMs] (wall clock), or indefinitely if null. */
data class QuickBlock(val apps: Set<String>, val untilMs: Long?) {
    fun isActive(nowMs: Long) = apps.isNotEmpty() && (untilMs == null || untilMs > nowMs)
}

data class Rules(
    val schedules: List<Schedule> = emptyList(),
    val quickBlock: QuickBlock? = null,
    /** While locked, only tightening is allowed; loosening needs the code. */
    val strict: Boolean = true,
)
