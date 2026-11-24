package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek

class RulesJsonTest {

    @Test
    fun roundTripKeepsEverything() {
        val rules = Rules(
            schedules = listOf(
                Schedule(
                    id = "a", name = "Arbeit", icon = "💼", enabled = true, mode = TargetMode.BLOCK_LISTED,
                    apps = setOf("insta", "tiktok"),
                    conditions = listOf(
                        Condition.Time(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), listOf(TimeWindow(540, 720), TimeWindow(1320, 360))),
                        Condition.UsageLimit(10, Period.HOUR),
                        Condition.LaunchLimit(3, Period.DAY),
                    ),
                ),
                Schedule(id = "b", name = "Nacht", icon = "🌙", enabled = false, mode = TargetMode.ALLOW_LISTED,
                    apps = setOf("maps"), conditions = listOf(Condition.Always)),
            ),
            quickBlock = QuickBlock(setOf("news"), 1_800_000_000_000),
            strict = false,
        )
        assertEquals(rules, RulesJson.read(RulesJson.write(rules)))
        val indefinite = Rules(quickBlock = QuickBlock(setOf("news"), null))
        assertEquals(indefinite, RulesJson.read(RulesJson.write(indefinite)))
    }

    @Test
    fun missingFieldsReadAsDefaults() {
        assertEquals(Rules(), RulesJson.read("{}"))
        val minimal = RulesJson.read("""{"schedules":[{"id":"x"}]}""")
        assertEquals(Schedule(id = "x", name = "", icon = ""), minimal.schedules.single())
    }

    @Test
    fun unknownConditionsAreDroppedWhichOnlyTightens() {
        val read = RulesJson.read(
            """{"schedules":[{"id":"x","conditions":[{"type":"location","lat":1},{"type":"usage","minutes":5,"period":"hour"}]}]}"""
        )
        assertEquals(listOf(Condition.UsageLimit(5, Period.HOUR)), read.schedules.single().conditions)
        val onlyUnknown = RulesJson.read("""{"schedules":[{"id":"x","conditions":[{"type":"wifi"}]}]}""")
        assertEquals(listOf(Condition.Always), onlyUnknown.schedules.single().conditions)
    }
}
