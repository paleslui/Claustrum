package ch.novusopus.claustrum.block

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.DayOfWeek

/**
 * Rules as JSON, for app-private storage. Missing fields read as their
 * defaults, so rules stored by an older version read as they were.
 * Conditions this version doesn't know (or can't make sense of) are
 * dropped: with AND, dropping one only makes a schedule stricter.
 */
object RulesJson {
    /** 1: Phase A. 2: websites, notifications, places, Wi-Fi, Strict Mode's extras. Both read the same way. */
    const val VERSION = 2

    fun write(rules: Rules): String = JSONObject()
        .put("version", VERSION)
        .put("strict", rules.strict)
        .put("schedules", JSONArray().apply { rules.schedules.forEach { put(schedule(it)) } })
        .put("extras", extras(rules.extras))
        .apply {
            rules.quickBlock?.let { q ->
                put("quickBlock", JSONObject().put("apps", strings(q.apps.sorted())).put("until", q.untilMs ?: JSONObject.NULL))
            }
        }
        .toString()

    fun read(text: String): Rules {
        val root = JSONObject(text)
        val schedules = root.optJSONArray("schedules")?.let { array -> List(array.length()) { schedule(array.getJSONObject(it)) } }
        val quick = root.optJSONObject("quickBlock")?.let { q ->
            QuickBlock(apps = stringSet(q.optJSONArray("apps")), untilMs = if (q.isNull("until")) null else q.getLong("until"))
        }
        return Rules(
            schedules = schedules.orEmpty(),
            quickBlock = quick,
            strict = root.optBoolean("strict", true),
            extras = root.optJSONObject("extras")?.let(::extras) ?: StrictExtras(),
        )
    }

    private fun schedule(s: Schedule) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("icon", s.icon)
        .put("enabled", s.enabled)
        .put("mode", if (s.mode == TargetMode.ALLOW_LISTED) "allow" else "block")
        .put("apps", strings(s.apps.sorted()))
        .put("conditions", JSONArray().apply { s.conditions.forEach { put(condition(it)) } })
        .put("sites", strings(s.sites.sorted()))
        .put("keywords", strings(s.keywords.sorted()))
        .put("unsupportedBrowsers", s.blockUnsupportedBrowsers)
        .put("blockLaunch", s.blockLaunch)
        .put("blockNotifications", s.blockNotifications)

    private fun schedule(o: JSONObject): Schedule {
        val conditions = o.optJSONArray("conditions")?.let { array ->
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::condition) }
        }.orEmpty()
        return Schedule(
            id = o.getString("id"),
            name = o.optString("name"),
            icon = o.optString("icon"),
            enabled = o.optBoolean("enabled", true),
            mode = if (o.optString("mode") == "allow") TargetMode.ALLOW_LISTED else TargetMode.BLOCK_LISTED,
            apps = stringSet(o.optJSONArray("apps")),
            conditions = conditions.ifEmpty { listOf(Condition.Always) },
            sites = stringSet(o.optJSONArray("sites")).mapNotNullTo(mutableSetOf(), Sites::normalize),
            keywords = stringSet(o.optJSONArray("keywords")).mapNotNullTo(mutableSetOf(), Sites::normalizeKeyword),
            blockUnsupportedBrowsers = o.optBoolean("unsupportedBrowsers", false),
            blockLaunch = o.optBoolean("blockLaunch", true),
            blockNotifications = o.optBoolean("blockNotifications", false),
        )
    }

    private fun condition(c: Condition): JSONObject = when (c) {
        Condition.Always -> JSONObject().put("type", "always")
        is Condition.Time -> JSONObject()
            .put("type", "time")
            .put("days", JSONArray().apply { c.days.sorted().forEach { put(it.value) } })
            .put("windows", JSONArray().apply {
                c.windows.forEach { put(JSONArray().put(it.startMinute).put(it.endMinute)) }
            })
        is Condition.UsageLimit -> JSONObject().put("type", "usage").put("minutes", c.minutes).put("period", period(c.period))
        is Condition.LaunchLimit -> JSONObject().put("type", "launches").put("count", c.count).put("period", period(c.period))
        is Condition.Place -> JSONObject()
            .put("type", "place")
            .put("lat", c.center.lat)
            .put("lon", c.center.lon)
            .put("radius", c.radiusM)
            .put("inside", c.inside)
            .put("unknown", c.unknownHolds)
        is Condition.Wifi -> JSONObject()
            .put("type", "wifi")
            .put("ssids", strings(c.ssids.sorted()))
            .put("unknown", c.unknownHolds)
    }

    private fun condition(o: JSONObject): Condition? = try {
        when (o.optString("type")) {
            "always" -> Condition.Always
            "time" -> {
                val days = o.optJSONArray("days")
                val windows = o.optJSONArray("windows")
                Condition.Time(
                    days = (0 until (days?.length() ?: 0)).map { days!!.getInt(it) }.filter { it in 1..7 }.map(DayOfWeek::of).toSet(),
                    windows = (0 until (windows?.length() ?: 0)).map {
                        val w = windows!!.getJSONArray(it)
                        TimeWindow(w.getInt(0).coerceIn(0, TimeWindow.MINUTES_PER_DAY - 1), w.getInt(1).coerceIn(0, TimeWindow.MINUTES_PER_DAY))
                    },
                )
            }
            "usage" -> Condition.UsageLimit(o.getInt("minutes").coerceAtLeast(1), period(o.optString("period")))
            "launches" -> Condition.LaunchLimit(o.getInt("count").coerceAtLeast(1), period(o.optString("period")))
            "place" -> {
                val lat = o.getDouble("lat")
                val lon = o.getDouble("lon")
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    null
                } else {
                    Condition.Place(
                        LatLon(lat, lon),
                        o.getInt("radius").coerceIn(PLACE_RADIUS_MIN, PLACE_RADIUS_MAX),
                        inside = o.optBoolean("inside", true),
                        unknownHolds = o.optBoolean("unknown", false),
                    )
                }
            }
            "wifi" -> stringSet(o.optJSONArray("ssids")).filter { it.isNotEmpty() }.toSet()
                .takeIf { it.isNotEmpty() }
                ?.let { Condition.Wifi(it, unknownHolds = o.optBoolean("unknown", false)) }
            else -> null
        }
    } catch (e: JSONException) {
        null
    }

    const val PLACE_RADIUS_MIN = 50
    const val PLACE_RADIUS_MAX = 50_000

    private fun extras(e: StrictExtras) = JSONObject()
        .put("noInstall", e.noInstall)
        .put("noUninstall", e.noUninstall)
        .put("noRecents", e.noRecents)
        .put("noSettings", e.noSettings)
        .put("cooldownMinutes", e.cooldownMinutes)
        .put("needsCharger", e.needsCharger)
        .put("outsideSchedulesOnly", e.outsideSchedulesOnly)

    private fun extras(o: JSONObject): StrictExtras {
        val cooldown = o.optInt("cooldownMinutes", 0)
        return StrictExtras(
            noInstall = o.optBoolean("noInstall", false),
            noUninstall = o.optBoolean("noUninstall", false),
            noRecents = o.optBoolean("noRecents", false),
            noSettings = o.optBoolean("noSettings", false),
            // The nearest allowed value at or above what's stored: never less strict than written.
            cooldownMinutes = StrictExtras.COOLDOWNS.firstOrNull { it >= cooldown } ?: StrictExtras.COOLDOWNS.last(),
            needsCharger = o.optBoolean("needsCharger", false),
            outsideSchedulesOnly = o.optBoolean("outsideSchedulesOnly", false),
        )
    }

    private fun period(p: Period) = if (p == Period.HOUR) "hour" else "day"
    private fun period(s: String) = if (s == "hour") Period.HOUR else Period.DAY

    private fun strings(values: Collection<String>) = JSONArray().apply { values.forEach { put(it) } }

    private fun stringSet(array: JSONArray?): Set<String> =
        if (array == null) emptySet() else (0 until array.length()).mapNotNull { array.optString(it, null) }.toSet()
}
