package io.github.mrautio.sensormonitor

/** A time another listener used the sensor, in sensor timestamps, of the highest cleaned rate it caused. */
data class UsageEpisode(val startNanos: Long, val endNanos: Long, val peakHz: Double, val ongoing: Boolean) {
    val seconds: Double get() = (endNanos - startNanos) / 1e9
}

/**
 * Detects that another listener, of this or another app, uses the same sensor at a higher rate, by the rate this
 * listener receives: a sensor runs at the highest rate any listener requests, and every listener receives that rate
 * (ARMOUR US, Long et al., WiSec 2025, section 3.2).
 *
 * The rate is cleaned of transitions as in the paper, where runs of fewer than three equal rates are outliers, by
 * taking the median of the last five intervals. It is compared with a baseline, the lowest cleaned rate since the
 * start, instead of the requested rate, as a sensor of discrete rates may deliver faster than requested when alone;
 * the paper profiles that rate of each device ahead. Usage is detected above the baseline by 0.5 Hz, the paper's
 * threshold over the minimum rate, or by 10 % of a faster baseline, whose jitter is larger.
 *
 * A listener that starts while another one already runs never receives its own rate, so its baseline would be the
 * other's; [learnedBaselineHz], the rate of the same request learned of earlier sessions, is the baseline from the
 * start instead, so that such a listener is detected at once.
 *
 * Detection is per event, so that a short burst, such as the 500 ms of three sensors of an analytics SDK at an app's
 * start, is told as an episode of its own exact length instead of being averaged away.
 *
 * Not thread safe: called on the sensor's handler thread.
 */
class UsageDetector(
    private val expectedHz: Double?,
    learnedBaselineHz: Double? = null,
    private val keepEpisodes: Int = 20,
) {
    private val intervals = LongArray(MEDIAN_OF)
    private var count = 0

    /** Median rate of the last intervals, null before there are enough of them. */
    var cleanedHz: Double? = null
        private set

    /** Lowest cleaned rate since the start: the rate this listener receives alone, unless it never was. */
    var baselineHz: Double? = learnedBaselineHz
        private set

    var detected = false
        private set

    /** Start of the run of intervals faster than the threshold that the current one ends, null after a slow one. */
    private var fastRunStart: Long? = null
    private var lastFastEnd = 0L
    private var episodeStart = 0L
    private var episodePeak = 0.0
    private val finished = ArrayDeque<UsageEpisode>()

    /** Episodes since the start, and their time in all, of those no longer kept too. */
    var episodeCount = 0
        private set
    private var finishedNanos = 0L

    // Latched between two takeSample calls, so that what happened between two samples is not missed
    private var sampleDetected = false
    private var samplePeakHz: Double? = null

    /** Records the interval between two events, of which the later is of the sensor timestamp [timestampNanos]. */
    fun record(intervalNanos: Long, timestampNanos: Long) {
        if (intervalNanos <= 0) return
        intervals[count % MEDIAN_OF] = intervalNanos
        count++

        // Exact bounds of the burst, of raw intervals, which the cleaned rate tells only events later
        val reference = baselineHz
        if (reference != null && 1e9 / intervalNanos > threshold(reference)) {
            if (fastRunStart == null) fastRunStart = timestampNanos - intervalNanos
            lastFastEnd = timestampNanos
        } else {
            fastRunStart = null
        }
        if (count < MEDIAN_OF) return

        val cleaned = 1e9 / intervals.sorted()[MEDIAN_OF / 2]
        cleanedHz = cleaned
        samplePeakHz = maxOf(samplePeakHz ?: cleaned, cleaned)
        // A stall, as of the sensor being reconfigured, does not lower the baseline below the expected rate
        val floor = expectedHz?.let { it * 0.9 } ?: 0.0
        val baseline = maxOf(floor, minOf(baselineHz ?: cleaned, cleaned))
        baselineHz = baseline

        val now = cleaned > threshold(baseline)
        if (now && !detected) {
            episodeCount++
            episodeStart = fastRunStart ?: (timestampNanos - intervalNanos)
            episodePeak = cleaned
        }
        if (now) {
            episodePeak = maxOf(episodePeak, cleaned)
            sampleDetected = true
        }
        if (!now && detected) {
            val episode = UsageEpisode(episodeStart, maxOf(lastFastEnd, episodeStart), episodePeak, ongoing = false)
            finishedNanos += episode.endNanos - episode.startNanos
            finished.addLast(episode)
            if (finished.size > keepEpisodes) finished.removeFirst()
        }
        detected = now
    }

    /**
     * True when even the baseline is faster than the request: another listener has used the sensor since the start,
     * or the sensor's slowest rate of this request is faster than requested, which only running alone tells apart.
     */
    val fasterThanExpected: Boolean
        get() {
            val expected = expectedHz ?: return false
            val baseline = baselineHz ?: return false
            return baseline > threshold(expected)
        }

    /** The kept episodes, oldest first, and the current one when ongoing, ending at its last fast event. */
    val episodes: List<UsageEpisode>
        get() = if (detected) finished + UsageEpisode(episodeStart, maxOf(lastFastEnd, episodeStart), episodePeak, ongoing = true) else finished.toList()

    /** Time of all episodes since the start, of the ongoing one so far. */
    val detectedSeconds: Double
        get() = (finishedNanos + if (detected) maxOf(lastFastEnd, episodeStart) - episodeStart else 0L) / 1e9

    /**
     * Whether another listener was detected since the last sample, also when only between the two, and the highest
     * cleaned rate since, null without one, starting a new sample.
     */
    fun takeSample(): Pair<Boolean, Double?> {
        val sample = (sampleDetected || detected) to samplePeakHz
        sampleDetected = false
        samplePeakHz = null
        return sample
    }

    companion object {
        private const val MEDIAN_OF = 5

        /** Rate above which a listener of [referenceHz] receives events of another listener's rate. */
        fun threshold(referenceHz: Double) = referenceHz + maxOf(0.5, referenceHz * 0.1)
    }
}
