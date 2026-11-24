package ch.novusopus.claustrum.block

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek

/**
 * Rules as JSON, for app-private storage. Missing fields read as their
 * defaults, so fields added later (Phase B) don't break stored rules.
 * Conditions of a type this version doesn't know are dropped: with AND,
 * dropping one only makes a schedule stricter.
 */
object RulesJson {
    const val VERSION = 1

    fun write(rules: Rules): String = JSONObject()
        .put("version", VERSION)
        .put("strict", rules.strict)
        .put("schedules", JSONArray().apply { rules.schedules.forEach { put(schedule(it)) } })
        .apply {
            rules.quickBlock?.let { q ->
                put("quickBlock", JSONObject().put("apps", strings(q.apps)).put("until", q.untilMs ?: JSONObject.NULL))
            }
        }
        .toString()

    fun read(text: String): Rules {
        val root = JSONObject(text)
        val schedules = root.optJSONArray("schedules")?.let { array -> List(array.length()) { schedule(array.getJSONObject(it)) } }
        val quick = root.optJSONObject("quickBlock")?.let { q ->
            QuickBlock(apps = stringSet(q.optJSONArray("apps")), untilMs = if (q.isNull("until")) null else q.getLong("until"))
        }
        return Rules(schedules = schedules.orEmpty(), quickBlock = quick, strict = root.optBoolean("strict", true))
    }

    private fun schedule(s: Schedule) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("icon", s.icon)
        .put("enabled", s.enabled)
        .put("mode", if (s.mode == TargetMode.ALLOW_LISTED) "allow" else "block")
        .put("apps", strings(s.apps.sorted()))
        .put("conditions", JSONArray().apply { s.conditions.forEach { put(condition(it)) } })

    private fun schedule(o: JSONObject): Schedule {
        val conditions = o.optJSONArray("conditions")?.let { array ->
            (0 until array.length()).mapNotNull { condition(array.getJSONObject(it)) }
        }.orEmpty()
        return Schedule(
            id = o.getString("id"),
            name = o.optString("name"),
            icon = o.optString("icon"),
            enabled = o.optBoolean("enabled", true),
            mode = if (o.optString("mode") == "allow") TargetMode.ALLOW_LISTED else TargetMode.BLOCK_LISTED,
            apps = stringSet(o.optJSONArray("apps")),
            conditions = conditions.ifEmpty { listOf(Condition.Always) },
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
    }

    private fun condition(o: JSONObject): Condition? = when (o.optString("type")) {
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
        else -> null
    }

    private fun period(p: Period) = if (p == Period.HOUR) "hour" else "day"
    private fun period(s: String) = if (s == "hour") Period.HOUR else Period.DAY

    private fun strings(values: Collection<String>) = JSONArray().apply { values.forEach { put(it) } }

    private fun stringSet(array: JSONArray?): Set<String> =
        if (array == null) emptySet() else (0 until array.length()).map { array.getString(it) }.toSet()
}
