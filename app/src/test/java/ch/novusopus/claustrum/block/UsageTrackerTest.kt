package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageTrackerTest {
    private val s = 1000L

    @Test
    fun opensAreAppsComingToTheFront() {
        val t = UsageTracker()
        assertTrue(t.isNewOpen("a", 0))
        t.moveTo("a", 0)
        assertFalse("already in front", t.isNewOpen("a", 1 * s))
        assertTrue(t.isNewOpen("b", 10 * s))
        t.moveTo("b", 10 * s)
        assertFalse("back within the grace period", t.isNewOpen("a", 14 * s))
        assertTrue("back later", t.isNewOpen("a", 16 * s))
    }

    @Test
    fun screenOffAndOnIsNoNewOpen() {
        val t = UsageTracker()
        t.moveTo("a", 0)
        t.setAccruing(false, 10 * s)
        t.setAccruing(true, 3_600 * s)
        assertFalse(t.isNewOpen("a", 3_600 * s))
    }

    @Test
    fun timeAccruesForTheAppInFrontWhileTheScreenIsOn() {
        val t = UsageTracker()
        assertNull(t.moveTo("a", 0))
        assertEquals(UsageTracker.Accrued("a", 10 * s), t.moveTo("b", 10 * s))
        assertEquals(UsageTracker.Accrued("b", 5 * s), t.setAccruing(false, 15 * s))
        assertEquals(0, t.pending(50 * s))
        assertNull("nothing accrues with the screen off", t.take(50 * s))
        assertNull(t.setAccruing(true, 60 * s))
        assertEquals(4 * s, t.pending(64 * s))
        assertEquals(UsageTracker.Accrued("b", 4 * s), t.take(64 * s))
        assertEquals(UsageTracker.Accrued("b", 6 * s), t.take(70 * s))
    }

    @Test
    fun movingToTheSameAppChangesNothing() {
        val t = UsageTracker()
        t.moveTo("a", 0)
        assertNull(t.moveTo("a", 5 * s))
        assertEquals(UsageTracker.Accrued("a", 7 * s), t.take(7 * s))
    }

    @Test
    fun anAppThatComesToTheFrontWhileTheScreenIsOffStartsAccruingWhenItTurnsOn() {
        val t = UsageTracker()
        t.setAccruing(false, 0)
        t.moveTo("a", 1 * s)
        assertNull(t.take(5 * s))
        t.setAccruing(true, 10 * s)
        assertEquals(UsageTracker.Accrued("a", 2 * s), t.take(12 * s))
    }
}
