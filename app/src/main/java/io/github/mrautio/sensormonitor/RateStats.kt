package io.github.mrautio.sensormonitor

import kotlin.math.sqrt

/** Received frequency and event intervals, of the events of the sliding window and of all since the start. */
data class RateSnapshot(
    /** Frequency of the events of the window, 0 when it has fewer than two. */
    val windowHz: Double,
    /** Frequency of all events since the start, 0 before the second. */
    val averageHz: Double,
    /** Frequency of the last interval, 1 / (Ta - Tb) of the last two events of the window, null without two. */
    val instantHz: Double?,
    /** Events in the window, and its length. */
    val windowCount: Int,
    val windowSeconds: Double,
    /** Events since the start. */
    val totalCount: Long,
    /** Intervals between the events of the window, in milliseconds, null when it has fewer than two. */
    val intervalMinMs: Double?,
    val intervalMaxMs: Double?,
    val intervalMeanMs: Double?,
    /** Standard deviation of the intervals, the jitter. */
    val intervalStdDevMs: Double?,
)

/**
 * Frequency statistics of received sensor events. Frequencies are measured on the sensor's own event timestamps,
 * which are when the sample was taken, so that delivery delays and batching do not distort them; the window is
 * selected by arrival time, so that it empties, and the frequency drops to 0, when events stop arriving.
 *
 * Not thread safe: record and snapshot are called on the sensor's handler thread.
 */
class RateStats(
    private val windowNanos: Long = DEFAULT_WINDOW_NANOS,
    private val capacity: Int = 1 shl 15,
) {
    private val sensorTimes = LongArray(capacity)
    private val arrivalTimes = LongArray(capacity)

    /** Index of the oldest event of the window in the ring buffer, and the number of events in it. */
    private var start = 0
    private var size = 0

    private var totalCount = 0L
    private var firstSensorTime = 0L
    private var lastSensorTime = 0L

    /** Records an event of SensorEvent.timestamp [sensorNanos] that arrived at elapsedRealtimeNanos [arrivalNanos]. */
    fun record(sensorNanos: Long, arrivalNanos: Long) {
        if (totalCount == 0L) firstSensorTime = sensorNanos
        lastSensorTime = sensorNanos
        totalCount++

        // A full buffer drops its oldest event, which only shortens the window of a very fast sensor
        if (size == capacity) {
            start = (start + 1) % capacity
            size--
        }
        val index = (start + size) % capacity
        sensorTimes[index] = sensorNanos
        arrivalTimes[index] = arrivalNanos
        size++
    }

    /** Statistics at elapsedRealtimeNanos [nowNanos]. */
    fun snapshot(nowNanos: Long): RateSnapshot {
        evictBefore(nowNanos - windowNanos)

        val averageHz = if (totalCount >= 2) hz(totalCount - 1, lastSensorTime - firstSensorTime) else 0.0
        if (size < 2) {
            return RateSnapshot(0.0, averageHz, null, size, windowNanos / 1e9, totalCount, null, null, null, null)
        }

        var min = Long.MAX_VALUE
        var max = Long.MIN_VALUE
        var sum = 0.0
        var sumSquares = 0.0
        for (i in 1 until size) {
            val interval = sensorTimes[at(i)] - sensorTimes[at(i - 1)]
            min = minOf(min, interval)
            max = maxOf(max, interval)
            sum += interval
            sumSquares += interval.toDouble() * interval
        }
        val intervals = size - 1
        val mean = sum / intervals
        val variance = (sumSquares / intervals - mean * mean).coerceAtLeast(0.0)

        var span = sensorTimes[at(size - 1)] - sensorTimes[start]
        // Timestamps that do not advance, as of some virtual sensors, fall back to the arrival times
        if (span <= 0) span = arrivalTimes[at(size - 1)] - arrivalTimes[start]

        val lastInterval = sensorTimes[at(size - 1)] - sensorTimes[at(size - 2)]
        return RateSnapshot(
            windowHz = hz(intervals.toLong(), span),
            averageHz = averageHz,
            instantHz = if (lastInterval > 0) 1e9 / lastInterval else null,
            windowCount = size,
            windowSeconds = windowNanos / 1e9,
            totalCount = totalCount,
            intervalMinMs = min / NANOS_PER_MS,
            intervalMaxMs = max / NANOS_PER_MS,
            intervalMeanMs = mean / NANOS_PER_MS,
            intervalStdDevMs = sqrt(variance) / NANOS_PER_MS,
        )
    }

    private fun evictBefore(cutoffNanos: Long) {
        while (size > 0 && arrivalTimes[start] < cutoffNanos) {
            start = (start + 1) % capacity
            size--
        }
    }

    private fun at(offset: Int) = (start + offset) % capacity

    private fun hz(intervals: Long, spanNanos: Long) = if (spanNanos > 0) intervals * 1e9 / spanNanos else 0.0

    companion object {
        private const val NANOS_PER_MS = 1_000_000.0
        const val DEFAULT_WINDOW_NANOS = 1_000_000_000L

        /**
         * A window of at least a second that holds at least three intervals of a sensor of the expected period, so
         * that the frequency of a slow rate such as 1 Hz is measured over more than one or two events.
         */
        fun windowNanosFor(expectedPeriodUs: Int?): Long =
            maxOf(DEFAULT_WINDOW_NANOS, 3L * (expectedPeriodUs ?: 0) * 1_000)
    }
}
