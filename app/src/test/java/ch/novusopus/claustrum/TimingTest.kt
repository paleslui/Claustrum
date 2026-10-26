package ch.novusopus.claustrum

import org.junit.Assert.assertEquals
import org.junit.Test

class TimingTest {
    private val minute = 60_000L
    private val window = 20 * minute
    private val start = Now(wallMs = 1_700_000_000_000, elapsedMs = 5 * minute, bootCount = 7)

    @Test
    fun sameBootCountsMonotonicTime() {
        val deadline = Deadline.after(start, window)
        assertEquals(window, deadline.remaining(start, window))
        assertEquals(5 * minute, deadline.remaining(start.later(15 * minute), window))
        assertEquals(0, deadline.remaining(start.later(20 * minute), window))
        assertEquals(0, deadline.remaining(start.later(60 * minute), window))
    }

    @Test
    fun movingTheWallClockDoesNotStretchTheWindowWithinABoot() {
        val deadline = Deadline.after(start, window)
        val clockSetBack = start.copy(wallMs = start.wallMs - 24 * 60 * minute, elapsedMs = start.elapsedMs + 21 * minute)
        assertEquals(0, deadline.remaining(clockSetBack, window))
    }

    @Test
    fun afterRebootTheWallClockDecidesButIsCapped() {
        val deadline = Deadline.after(start, window)
        val rebooted = Now(wallMs = start.wallMs + 5 * minute, elapsedMs = 30_000, bootCount = 8)
        assertEquals(15 * minute, deadline.remaining(rebooted, window))
        val rebootedLater = rebooted.copy(wallMs = start.wallMs + 25 * minute)
        assertEquals(0, deadline.remaining(rebootedLater, window))
        // Clock set back before the reboot: more than a full window left is impossible.
        val clockSetBack = rebooted.copy(wallMs = start.wallMs - 10 * minute)
        assertEquals(0, deadline.remaining(clockSetBack, window))
    }

    @Test
    fun reanchoringAfterRebootStopsLaterClockChanges() {
        val deadline = Deadline.after(start, window)
        val rebooted = Now(wallMs = start.wallMs + 5 * minute, elapsedMs = 30_000, bootCount = 8)
        val left = deadline.remaining(rebooted, window)
        // What Locker.reconcile does on the first look after a reboot:
        val anchored = Deadline.after(rebooted, left)
        // Three minutes later the clock is set back by five.
        val clockSetBack = rebooted.copy(wallMs = rebooted.wallMs - 2 * minute, elapsedMs = rebooted.elapsedMs + 3 * minute)
        assertEquals(12 * minute, anchored.remaining(clockSetBack, window))
        assertEquals(17 * minute, deadline.remaining(clockSetBack, window)) // what it was without anchoring
    }

    @Test
    fun unknownBootCountFallsBackToWallClock() {
        val deadline = Deadline.after(start.copy(bootCount = -1), window)
        val now = start.copy(bootCount = -1).later(5 * minute)
        assertEquals(15 * minute, deadline.remaining(now, window))
    }

    @Test
    fun backoffGrowsAndCaps() {
        assertEquals(0, Backoff.waitMs(0))
        assertEquals(listOf(5L, 10, 30, 60, 120, 300, 300, 300), (1..8).map { Backoff.waitMs(it) / 1000 })
        assertEquals(300_000, Backoff.MAX_MS)
    }

    @Test
    fun dnsRetriesSpreadOutAndCap() {
        assertEquals(listOf(1L, 2, 5, 10, 15, 15), (1..6).map { Backoff.dnsRetryMs(it) / minute })
        assertEquals(minute, Backoff.dnsRetryMs(0))
    }

    private fun Now.later(ms: Long) = copy(wallMs = wallMs + ms, elapsedMs = elapsedMs + ms)
}
