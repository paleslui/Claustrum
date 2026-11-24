package ch.novusopus.claustrum.block

import java.time.DayOfWeek

/*
 * What Claustrum blocks. Plain data with no Android types, so everything
 * built on it (Engine, Strictness, RulesJson, Friction) runs in ordinary
 * unit tests. Every field has a default, so rules stored by an older
 * version read as they were.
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

/** A point on Earth in degrees (WGS 84), as Android's location reports it. */
data class LatLon(val lat: Double, val lon: Double)

/** One requirement for a schedule to block. A schedule blocks while all of its conditions hold (AND). */
sealed interface Condition {
    /** Holds all the time. */
    data object Always : Condition

    /** Holds inside any of [windows] on [days] (the day a window starts). */
    data class Time(val days: Set<DayOfWeek>, val windows: List<TimeWindow>) : Condition

    /**
     * Holds once the schedule's apps and websites, added together, have been
     * in front for [minutes] in the current clock hour (resets at :00) or day
     * (resets at 00:00).
     */
    data class UsageLimit(val minutes: Int, val period: Period) : Condition

    /**
     * Holds for new opens once the schedule's apps and websites, added
     * together, have been opened [count] times in the current hour or day.
     * An app already open stays open; only the next open is refused.
     */
    data class LaunchLimit(val count: Int, val period: Period) : Condition

    /**
     * Holds while the phone is within [radiusM] metres of [center]
     * ([inside]), or outside that circle. Without a recent location it
     * holds if [unknownHolds] ("if location unavailable, treat as active").
     */
    data class Place(
        val center: LatLon,
        val radiusM: Int,
        val inside: Boolean = true,
        val unknownHolds: Boolean = false,
    ) : Condition

    /**
     * Holds while connected to one of [ssids] (exact names). If Android
     * won't say which network it is (location off), it holds if [unknownHolds].
     */
    data class Wifi(val ssids: Set<String>, val unknownHolds: Boolean = false) : Condition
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
    /**
     * Websites as domains ([Sites.normalize]); each includes its subdomains.
     * Blocked in the supported browsers, whatever [mode] says about apps.
     */
    val sites: Set<String> = emptySet(),
    /** A page whose address or title contains one of these (any case) is blocked. Lower case. */
    val keywords: Set<String> = emptySet(),
    /** Browsers Claustrum can't read the address of are blocked as apps while this schedule blocks. */
    val blockUnsupportedBrowsers: Boolean = false,
    /** Opening the apps and websites is refused (the block screen). */
    val blockLaunch: Boolean = true,
    /** The apps' notifications are dismissed as they arrive. */
    val blockNotifications: Boolean = false,
) {
    /** Applies to anything at all (an allowlist always does: to everything not listed). */
    val targetsSomething: Boolean
        get() = mode == TargetMode.ALLOW_LISTED || apps.isNotEmpty() || sites.isNotEmpty() ||
            keywords.isNotEmpty() || blockUnsupportedBrowsers
}

/**
 * "Block these apps now": until [untilMs] (wall clock), or indefinitely if
 * null. An ended one stays stored, so its apps are there for the next start
 * (the widget starts it again with them).
 */
data class QuickBlock(val apps: Set<String>, val untilMs: Long?) {
    fun isActive(nowMs: Long) = apps.isNotEmpty() && (untilMs == null || untilMs > nowMs)
}

/**
 * Strict Mode's optional extras, each on top of the code, never instead of
 * it. They apply while locked with Strict Mode on; switching one on is
 * tightening, off (or a shorter cooldown) is loosening.
 */
data class StrictExtras(
    /** Installing new apps: the system installer's prompt and the app stores' install buttons. */
    val noInstall: Boolean = false,
    /** Uninstalling any app. */
    val noUninstall: Boolean = false,
    /** The Recents screen (overview). */
    val noRecents: Boolean = false,
    /** All of Settings, except the pages that always stay open (Wi-Fi, Bluetooth, VPN, network). */
    val noSettings: Boolean = false,
    /** Minutes between a correct code and the unlock; 0: unlock at once. One of [COOLDOWNS]. */
    val cooldownMinutes: Int = 0,
    /** The code unlocks only while the phone is on a charger. */
    val needsCharger: Boolean = false,
    /** The code unlocks only outside the schedules' time windows and a timed Quick Block ([Friction]). */
    val outsideSchedulesOnly: Boolean = false,
) {
    val guardsScreens: Boolean get() = noInstall || noUninstall || noRecents || noSettings

    companion object {
        val COOLDOWNS = listOf(0, 2, 5, 10)
    }
}

data class Rules(
    val schedules: List<Schedule> = emptyList(),
    val quickBlock: QuickBlock? = null,
    /** While locked, only tightening is allowed; loosening needs the code. */
    val strict: Boolean = true,
    val extras: StrictExtras = StrictExtras(),
) {
    /** The extras in force: only with Strict Mode on. */
    val activeExtras: StrictExtras get() = if (strict) extras else StrictExtras()

    /** Every site of an enabled schedule: the only ones whose time is counted (no browsing history beyond them). */
    val countedSites: Set<String> get() = schedules.filter { it.enabled }.flatMapTo(mutableSetOf()) { it.sites }

    /** Some enabled schedule looks at web pages: the guard reads the browsers' address bars. */
    val watchesPages: Boolean get() = schedules.any { it.enabled && (it.sites.isNotEmpty() || it.keywords.isNotEmpty()) }

    val needsLocation: Boolean get() = schedules.any { s -> s.enabled && s.conditions.any { it is Condition.Place } }

    val needsWifi: Boolean get() = schedules.any { s -> s.enabled && s.conditions.any { it is Condition.Wifi } }

    val blocksNotifications: Boolean get() = schedules.any { it.enabled && it.blockNotifications }
}
