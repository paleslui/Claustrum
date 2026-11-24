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

    @Test
    fun phaseBFieldsRoundTrip() {
        val rules = Rules(
            schedules = listOf(
                Schedule(
                    id = "w", name = "Web", icon = "🔒",
                    apps = setOf("insta"),
                    conditions = listOf(
                        Condition.Place(LatLon(47.3779, 8.5403), 250, inside = false, unknownHolds = true),
                        Condition.Wifi(setOf("Home", "Büro 5G"), unknownHolds = false),
                    ),
                    sites = setOf("instagram.com", "x.com"),
                    keywords = setOf("casino"),
                    blockUnsupportedBrowsers = true,
                    blockLaunch = false,
                    blockNotifications = true,
                ),
            ),
            quickBlock = QuickBlock(setOf("news"), 5L),
            extras = StrictExtras(noInstall = true, noRecents = true, cooldownMinutes = 5, outsideSchedulesOnly = true),
        )
        assertEquals(rules, RulesJson.read(RulesJson.write(rules)))
    }

    @Test
    fun phaseAFilesReadWithPhaseBDefaults() {
        val old = RulesJson.read("""{"version":1,"strict":true,"schedules":[{"id":"x","apps":["a"],"conditions":[{"type":"always"}]}]}""")
        val s = old.schedules.single()
        assertEquals(emptySet<String>(), s.sites)
        assertEquals(true, s.blockLaunch)
        assertEquals(false, s.blockNotifications)
        assertEquals(StrictExtras(), old.extras)
    }

    @Test
    fun badPhaseBValuesAreDroppedOrClamped() {
        val read = RulesJson.read(
            """{"extras":{"cooldownMinutes":4},"schedules":[{"id":"x",
               "sites":["https://www.Example.com/a","not a site"],"keywords":["ab","Poker"],
               "conditions":[{"type":"place","lat":"north","lon":8},{"type":"place","lat":91,"lon":8,"radius":100},
                             {"type":"place","lat":47,"lon":8,"radius":5},{"type":"wifi","ssids":[""]}]}]}"""
        )
        val s = read.schedules.single()
        assertEquals(setOf("example.com"), s.sites)
        assertEquals(setOf("poker"), s.keywords)
        assertEquals(listOf<Condition>(Condition.Place(LatLon(47.0, 8.0), RulesJson.PLACE_RADIUS_MIN)), s.conditions)
        assertEquals("rounded up to the next allowed cooldown, never down", 5, read.extras.cooldownMinutes)
    }
}
