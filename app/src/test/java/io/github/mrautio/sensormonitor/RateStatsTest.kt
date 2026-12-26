package io.github.mrautio.sensormonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RateStatsTest {

    private val ms = 1_000_000L

    /** Records [count] events every [periodNanos], arriving when sampled, starting at [startNanos]. */
    private fun RateStats.events(count: Int, periodNanos: Long, startNanos: Long = 0): Long {
        var t = startNanos
        repeat(count) {
            record(t, t)
            t += periodNanos
        }
        return t - periodNanos
    }

    @Test
    fun `steady 50 Hz is measured as 50 Hz without jitter`() {
        val stats = RateStats()
        val last = stats.events(200, 20 * ms)
        val snapshot = stats.snapshot(last)

        assertEquals(50.0, snapshot.windowHz, 1e-9)
        assertEquals(50.0, snapshot.averageHz, 1e-9)
        assertEquals(20.0, snapshot.intervalMeanMs!!, 1e-9)
        assertEquals(0.0, snapshot.intervalStdDevMs!!, 1e-9)
        assertEquals(200L, snapshot.totalCount)
        // Events of the last second, inclusive of both ends
        assertEquals(51, snapshot.windowCount)
    }

    @Test
    fun `window follows a rate change while the average keeps the history`() {
        val stats = RateStats()
        val slow = stats.events(50, 20 * ms)
        val last = stats.events(300, 5 * ms, startNanos = slow + 5 * ms)
        val snapshot = stats.snapshot(last)

        assertEquals(200.0, snapshot.windowHz, 1e-9)
        assertEquals(349 * 1e9 / last, snapshot.averageHz, 1e-9)
    }

    @Test
    fun `window empties when events stop`() {
        val stats = RateStats()
        val last = stats.events(100, 10 * ms)

        assertEquals(100.0, stats.snapshot(last + 500 * ms).windowHz, 1e-9)
        val stopped = stats.snapshot(last + 1_001 * ms)
        assertEquals(0.0, stopped.windowHz, 0.0)
        assertEquals(0, stopped.windowCount)
        assertNull(stopped.intervalMeanMs)
        assertEquals(100.0, stopped.averageHz, 1e-9)
    }

    @Test
    fun `jitter is the standard deviation of the intervals`() {
        val stats = RateStats()
        // Intervals alternating 8 and 12 ms: mean 10, deviation 2
        var t = 0L
        repeat(51) { i ->
            stats.record(t, t)
            t += if (i % 2 == 0) 8 * ms else 12 * ms
        }
        val snapshot = stats.snapshot(t)

        assertEquals(10.0, snapshot.intervalMeanMs!!, 1e-6)
        assertEquals(2.0, snapshot.intervalStdDevMs!!, 1e-6)
        assertEquals(8.0, snapshot.intervalMinMs!!, 1e-9)
        assertEquals(12.0, snapshot.intervalMaxMs!!, 1e-9)
    }

    @Test
    fun `measures on sensor timestamps, not on arrival`() {
        val stats = RateStats()
        // Sampled at 100 Hz, delivered in bursts of 10 every 100 ms
        for (i in 0 until 100) {
            val sampled = i * 10 * ms
            stats.record(sampled, (i / 10 + 1) * 100 * ms)
        }
        assertEquals(100.0, stats.snapshot(1_000 * ms).windowHz, 1e-9)
    }

    @Test
    fun `full buffer keeps the newest events`() {
        val stats = RateStats(capacity = 16)
        val last = stats.events(100, 1 * ms)
        val snapshot = stats.snapshot(last)

        assertEquals(16, snapshot.windowCount)
        assertEquals(1000.0, snapshot.windowHz, 1e-9)
        assertEquals(100L, snapshot.totalCount)
    }

    @Test
    fun `1 Hz is measured over a window of three intervals`() {
        val window = RateStats.windowNanosFor(1_000_000)
        assertEquals(3_000_000_000L, window)
        // A 1 second window would hold one or two events of 1 Hz, so its rate would flicker between 0 and 1 Hz
        val stats = RateStats(window)
        val last = stats.events(10, 1_000 * ms)
        for (offset in listOf(0L, 400 * ms, 999 * ms)) {
            val snapshot = stats.snapshot(last + offset)
            assertEquals(1.0, snapshot.windowHz, 1e-9)
            assertEquals(1.0, snapshot.instantHz!!, 1e-9)
        }
        assertEquals(3.0, stats.snapshot(last).windowSeconds, 0.0)
    }

    @Test
    fun `fast rates keep the window of a second`() {
        assertEquals(1_000_000_000L, RateStats.windowNanosFor(20_000))
        assertEquals(1_000_000_000L, RateStats.windowNanosFor(null))
    }

    @Test
    fun `instant rate is of the last interval, seeing a speed-up before the window does`() {
        val stats = RateStats(RateStats.windowNanosFor(1_000_000))
        val slow = stats.events(5, 1_000 * ms)
        // Another app speeds the sensor up to 50 Hz
        val last = stats.events(10, 20 * ms, startNanos = slow + 20 * ms)
        val snapshot = stats.snapshot(last)
        assertEquals(50.0, snapshot.instantHz!!, 1e-9)
        assertTrue(snapshot.windowHz < 50.0)
    }

    @Test
    fun `no events or one event has no rate`() {
        val stats = RateStats()
        assertEquals(0.0, stats.snapshot(0).windowHz, 0.0)
        stats.record(0, 0)
        val one = stats.snapshot(0)
        assertEquals(0.0, one.windowHz, 0.0)
        assertEquals(0.0, one.averageHz, 0.0)
        assertEquals(1, one.windowCount)
    }
}
