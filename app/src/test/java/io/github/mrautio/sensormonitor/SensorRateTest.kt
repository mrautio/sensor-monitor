package io.github.mrautio.sensormonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SensorRateTest {

    @Test
    fun `constants are the SENSOR_DELAY values, and 1 Hz its period in microseconds`() {
        assertEquals(listOf(0, 1, 2, 3, 1_000_000), SensorRate.entries.map { it.constant })
    }

    @Test
    fun `1 Hz is clamped to the sensor's slowest rate`() {
        assertEquals(1_000_000, SensorRate.ONE_HZ.requestedPeriodUs(10_000))
        // The emulator's accelerometer, of 2..100 Hz, delivers 2 Hz of it
        assertEquals(500_000, SensorRate.ONE_HZ.expectedPeriodUs(10_000, 500_000))
        assertEquals(1_000_000, SensorRate.ONE_HZ.expectedPeriodUs(10_000, 1_000_000))
        assertEquals(1.0, periodUsToHz(SensorRate.ONE_HZ.expectedPeriodUs(10_000, 0)!!), 1e-9)
    }

    @Test
    fun `nominal periods are those of SensorManager getDelay`() {
        assertEquals(20_000, SensorRate.GAME.requestedPeriodUs(2_500))
        assertEquals(66_667, SensorRate.UI.requestedPeriodUs(2_500))
        assertEquals(200_000, SensorRate.DEFAULT.requestedPeriodUs(2_500))
        assertEquals(50.0, periodUsToHz(20_000), 1e-9)
    }

    @Test
    fun `fastest is the sensor minimum, unknown of an on-change sensor`() {
        assertEquals(2_500, SensorRate.FASTEST.requestedPeriodUs(2_500))
        assertNull(SensorRate.FASTEST.requestedPeriodUs(0))
        assertNull(SensorRate.FASTEST.expectedPeriodUs(0, 0))
    }

    @Test
    fun `expected period is clamped to the sensor limits`() {
        // A sensor of 10..100 Hz: GAME fits, faster requests are slowed, slower ones sped up
        assertEquals(20_000, SensorRate.GAME.expectedPeriodUs(10_000, 100_000))
        assertEquals(30_000, SensorRate.GAME.expectedPeriodUs(30_000, 100_000))
        assertEquals(100_000, SensorRate.DEFAULT.expectedPeriodUs(10_000, 100_000))
        // No maximum delay: no lower bound on the rate
        assertEquals(200_000, SensorRate.DEFAULT.expectedPeriodUs(10_000, 0))
    }
}
