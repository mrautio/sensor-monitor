package io.github.mrautio.sensormonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageDetectorTest {

    private val ms = 1_000_000L

    /** Feeds events to a detector, keeping the timestamp of the last. */
    private class Feed(val detector: UsageDetector) {
        var time = 0L

        fun events(count: Int, intervalNanos: Long) = repeat(count) {
            time += intervalNanos
            detector.record(intervalNanos, time)
        }
    }

    @Test
    fun `steady rate detects nothing`() {
        val feed = Feed(UsageDetector(1.0))
        feed.events(30, 1_000 * ms)

        assertFalse(feed.detector.detected)
        assertEquals(1.0, feed.detector.baselineHz!!, 1e-9)
        assertEquals(0, feed.detector.episodeCount)
        assertFalse(feed.detector.fasterThanExpected)
    }

    @Test
    fun `a burst of half a second is an episode of its exact bounds`() {
        val feed = Feed(UsageDetector(1.0))
        feed.events(10, 1_000 * ms)
        val burstStart = feed.time
        // Another app reads the sensor at 100 Hz for 500 ms, as an analytics SDK at its app's start
        feed.events(50, 10 * ms)
        assertTrue(feed.detector.detected)
        assertTrue(feed.detector.episodes.single().ongoing)
        val burstEnd = feed.time
        feed.events(10, 1_000 * ms)

        val detector = feed.detector
        assertFalse(detector.detected)
        assertEquals(1, detector.episodeCount)
        val episode = detector.episodes.single()
        assertEquals(burstStart, episode.startNanos)
        assertEquals(burstEnd, episode.endNanos)
        assertEquals(0.5, episode.seconds, 1e-9)
        assertEquals(100.0, episode.peakHz, 1e-9)
        assertFalse(episode.ongoing)
        assertEquals(0.5, detector.detectedSeconds, 1e-9)
        // The burst does not raise the baseline
        assertEquals(1.0, detector.baselineHz!!, 1e-9)
    }

    @Test
    fun `threshold is the paper's half a hertz at slow rates and 10 percent at fast ones`() {
        assertEquals(1.5, UsageDetector.threshold(1.0), 1e-9)
        assertEquals(5.5, UsageDetector.threshold(5.0), 1e-9)
        assertEquals(55.0, UsageDetector.threshold(50.0), 1e-9)
    }

    @Test
    fun `a sensor faster than requested when alone is its own baseline`() {
        // A sensor of discrete rates that delivers 25 Hz of a 15 Hz request
        val feed = Feed(UsageDetector(15.0))
        feed.events(50, 40 * ms)

        assertFalse(feed.detector.detected)
        assertEquals(25.0, feed.detector.baselineHz!!, 1e-9)
        assertTrue(feed.detector.fasterThanExpected)
    }

    @Test
    fun `a listener started after another one is detected of its learned rate alone`() {
        // Another listener at 50 Hz runs already when this one of 5 Hz starts
        val feed = Feed(UsageDetector(expectedHz = 5.0, learnedBaselineHz = 5.0))
        feed.events(20, 20 * ms)

        assertTrue(feed.detector.detected)
        val episode = feed.detector.episodes.single()
        // From the first event on
        assertEquals(0L, episode.startNanos)
        assertEquals(50.0, episode.peakHz, 1e-9)
        assertEquals(5.0, feed.detector.baselineHz!!, 1e-9)
    }

    @Test
    fun `without a learned rate such a listener is only faster than expected`() {
        val feed = Feed(UsageDetector(expectedHz = 5.0))
        feed.events(20, 20 * ms)

        assertFalse(feed.detector.detected)
        assertEquals(0, feed.detector.episodeCount)
        assertTrue(feed.detector.fasterThanExpected)
    }

    @Test
    fun `outliers of fewer than three intervals are not usage`() {
        val feed = Feed(UsageDetector(50.0))
        feed.events(20, 20 * ms)
        // Two short intervals of a transition
        feed.events(2, 2 * ms)
        feed.events(20, 20 * ms)

        assertEquals(0, feed.detector.episodeCount)
    }

    @Test
    fun `detection between two samples is kept for the next sample`() {
        val feed = Feed(UsageDetector(50.0))
        feed.events(20, 20 * ms)
        assertFalse(feed.detector.takeSample().first)

        // Starts and ends between the two samples
        feed.events(5, 2 * ms)
        feed.events(10, 20 * ms)
        assertFalse(feed.detector.detected)

        val (detected, peakHz) = feed.detector.takeSample()
        assertTrue(detected)
        assertEquals(500.0, peakHz!!, 1e-9)
        assertFalse(feed.detector.takeSample().first)
    }
}
