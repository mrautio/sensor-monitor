package io.github.mrautio.sensormonitor

import io.github.mrautio.sensormonitor.DeviceTimeline.AppEvent
import io.github.mrautio.sensormonitor.DeviceTimeline.AppEventType.PAUSED
import io.github.mrautio.sensormonitor.DeviceTimeline.AppEventType.RESUMED
import io.github.mrautio.sensormonitor.DeviceTimeline.AppEventType.SERVICE_START
import io.github.mrautio.sensormonitor.DeviceTimeline.AppEventType.SERVICE_STOP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTimelineTest {

    @Test
    fun `timeline tells the value at a time and during a span`() {
        val timeline = Timeline("a")
        timeline.set(100, "b")
        timeline.set(200, "c")

        assertEquals("a", timeline.at(50))
        assertEquals("b", timeline.at(100))
        assertEquals("b", timeline.at(199))
        assertEquals(listOf("b", "c"), timeline.during(150, 250))
        assertEquals(listOf("c"), timeline.during(200, 250))
    }

    @Test
    fun `timeline keeps only the retention, carrying the value before it`() {
        val timeline = Timeline(0, retentionMillis = 1_000)
        timeline.set(100, 1)
        timeline.set(200, 2)
        timeline.set(5_000, 3)

        assertEquals(2, timeline.at(4_000))
        assertEquals(3, timeline.current)
    }

    @Test
    fun `a late change is taken as of the last one`() {
        val timeline = Timeline(0)
        timeline.set(200, 1)
        timeline.set(100, 2)
        // Not rewriting what was before the last change
        assertEquals(0, timeline.at(150))
        assertEquals(2, timeline.at(200))
        assertEquals(2, timeline.current)
    }

    private val own = "io.github.mrautio.sensormonitor.a"

    @Test
    fun `episode tells the apps on screen at its start and during it, and services`() {
        val timeline = DeviceTimeline(own)
        timeline.applyAppEvents(
            listOf(
                AppEvent(1_000, "com.launcher", "Home", RESUMED),
                AppEvent(2_000, "com.launcher", "Home", PAUSED),
                AppEvent(2_000, "com.shop", "Main", RESUMED),
                AppEvent(2_500, own, "Monitor", SERVICE_START),
                AppEvent(2_600, "com.tracker", "Collect", SERVICE_START),
                AppEvent(4_000, "com.shop", "Main", PAUSED),
                AppEvent(4_000, own, "MainActivity", RESUMED),
            ),
            untilMillis = 10_000,
        )

        val context = timeline.context(3_000, 5_000)
        assertEquals(listOf("com.shop"), context.foregroundAtStart)
        assertEquals(listOf("com.shop", DeviceTimeline.OWN), context.foreground)
        // This app's own service, which listens, is left out
        assertEquals(listOf("com.tracker"), context.services)
        assertTrue(timeline.isFinal(5_000))
        assertFalse(timeline.isFinal(11_000))
    }

    @Test
    fun `an app of two activities stays on screen until both pause`() {
        val timeline = DeviceTimeline(own)
        timeline.applyAppEvents(
            listOf(
                AppEvent(1_000, "com.app", "A", RESUMED),
                AppEvent(1_100, "com.app", "B", RESUMED),
                AppEvent(1_200, "com.app", "A", PAUSED),
                AppEvent(1_300, "com.tracker", "S", SERVICE_START),
                AppEvent(1_400, "com.tracker", "S", SERVICE_STOP),
            ),
            untilMillis = 2_000,
        )
        val context = timeline.context(1_500, 1_600)
        assertEquals(listOf("com.app"), context.foregroundAtStart)
        assertEquals(emptyList<String>(), context.services)
    }

    @Test
    fun `without usage access apps are unknown, capture is known`() {
        val timeline = DeviceTimeline(own)
        timeline.setCapture(1_000, CaptureFlags(camera = true))
        timeline.setCapture(2_000, CaptureFlags())

        val during = timeline.context(1_500, 3_000)
        assertNull(during.foreground)
        assertNull(during.services)
        assertTrue(during.camera)
        assertFalse(during.microphone)
        assertFalse(timeline.context(2_500, 3_000).camera)
        assertFalse(timeline.isFinal(3_000))
    }

    @Test
    fun `running services of other apps, the latest first, and the likely one of a capture`() {
        val timeline = DeviceTimeline(own)
        timeline.applyAppEvents(
            listOf(
                AppEvent(1_000, "com.music", "com.music.PlaybackService", SERVICE_START),
                AppEvent(50_000, own, "Monitor", SERVICE_START),
                AppEvent(60_000, "com.recorder", "com.recorder.RecordService", SERVICE_START),
                AppEvent(60_500, "com.recorder", "com.recorder.RecordService", SERVICE_START),
                AppEvent(70_000, "com.gone", "com.gone.S", SERVICE_START),
                AppEvent(80_000, "com.gone", "com.gone.S", SERVICE_STOP),
            ),
            untilMillis = 90_000,
        )
        val services = timeline.runningServices()
        assertEquals(listOf("com.recorder", "com.music"), services.map { it.packageName })
        // A repeated start keeps the first
        assertEquals(60_000L, services.first().sinceMillis)
        assertEquals("RecordService", services.first().shortComponent)

        // A capture of 2 s after the recorder's service started is likely of it
        assertEquals("com.recorder", DeviceTimeline.likelyService(services, 62_000)?.packageName)
        // Not one long after any service started, nor one of an unknown start
        assertNull(DeviceTimeline.likelyService(services, 200_000))
        assertNull(DeviceTimeline.likelyService(services, null))
    }

    @Test
    fun `a device start ends what ran before it`() {
        val timeline = DeviceTimeline(own)
        timeline.applyAppEvents(
            listOf(
                AppEvent(1_000, "com.app", "A", RESUMED),
                AppEvent(1_000, "com.tracker", "S", SERVICE_START),
                AppEvent(5_000, "android", "", DeviceTimeline.AppEventType.DEVICE_START),
            ),
            untilMillis = 6_000,
        )
        assertEquals(emptyList<RunningService>(), timeline.runningServices())
        assertEquals(emptyList<String>(), timeline.foregroundNow)
    }

    @Test
    fun `capture flags are bits of the chart`() {
        assertEquals(0, CaptureFlags().bits)
        assertEquals(CaptureFlags.CAMERA or CaptureFlags.MICROPHONE, CaptureFlags(camera = true, microphone = true).bits)
    }
}
