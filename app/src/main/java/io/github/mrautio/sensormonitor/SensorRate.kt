package io.github.mrautio.sensormonitor

/**
 * The sampling rate hints of SensorManager.registerListener, as the value passed to it, a SENSOR_DELAY_* constant or
 * a period in microseconds, and the sampling period the framework maps it to (SensorManager.getDelay).
 */
enum class SensorRate(val constant: Int, private val nominalPeriodUs: Int, val label: String) {
    /** SENSOR_DELAY_FASTEST: as fast as the sensor can, its minDelay. */
    FASTEST(0, 0, "FASTEST"),

    /** SENSOR_DELAY_GAME: 20 ms, 50 Hz. */
    GAME(1, 20_000, "GAME"),

    /** SENSOR_DELAY_UI: 66.667 ms, 15 Hz. */
    UI(2, 66_667, "UI"),

    /** SENSOR_DELAY_NORMAL: 200 ms, 5 Hz. */
    DEFAULT(3, 200_000, "DEFAULT"),

    /**
     * 1 Hz, a period of its own, as there is no constant this slow: as a monitor's rate, the one of the fewest other
     * rates it cannot tell apart from its own (ARMOUR, Long et al., WiSec 2025). The sensor's maxDelay may clamp it.
     */
    ONE_HZ(1_000_000, 1_000_000, "1 Hz"),
    ;

    /**
     * The period requested by this hint, in microseconds, for a sensor of [minDelayUs] (Sensor.getMinDelay): the
     * nominal period, or for FASTEST the sensor's minimum. Null when FASTEST has no known minimum, such as of an
     * on-change sensor, whose minDelay is 0.
     */
    fun requestedPeriodUs(minDelayUs: Int): Int? = when (this) {
        FASTEST -> minDelayUs.takeIf { it > 0 }
        else -> nominalPeriodUs
    }

    /**
     * The period the sensor can actually deliver for this hint: the requested period clamped to the sensor's
     * [minDelayUs] and, when it has one, [maxDelayUs] (Sensor.getMaxDelay), as the framework clamps it.
     */
    fun expectedPeriodUs(minDelayUs: Int, maxDelayUs: Int): Int? {
        var period = requestedPeriodUs(minDelayUs) ?: return null
        if (minDelayUs > 0) period = maxOf(period, minDelayUs)
        if (maxDelayUs > 0) period = minOf(period, maxDelayUs)
        return period
    }
}

/** Frequency in Hz of a sampling period in microseconds. */
fun periodUsToHz(periodUs: Int): Double = 1_000_000.0 / periodUs
