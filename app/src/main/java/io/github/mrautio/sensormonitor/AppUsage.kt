package io.github.mrautio.sensormonitor

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.Settings

/**
 * Usage access, the special app access of Settings that lets this app read which apps were on screen and ran
 * foreground services, of UsageStatsManager events, to tell which app likely used a sensor.
 */
object AppUsage {

    // Deprecated of the newest SDK, the only check of the app op that Android 10, minSdk, has
    @Suppress("DEPRECATION")
    fun hasAccess(context: Context): Boolean {
        val mode = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        // The default mode defers to the permission, as of some devices
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /** Settings of usage access, of this app's own page where the device has one. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    /** Reads the app events of [UsageStatsManager] into a [DeviceTimeline], from an hour back and then as they come. */
    class Reader(private val context: Context, private val timeline: DeviceTimeline) {
        private val usageStats = context.getSystemService(UsageStatsManager::class.java)
        private var lastMillis: Long? = null

        /** Reads the events since the last read, nothing without usage access. */
        fun read() {
            if (!hasAccess(context)) return
            val now = System.currentTimeMillis()
            // The first read goes a day back, so that the apps already on screen and services running are known
            val from = lastMillis ?: (now - FIRST_READ_MILLIS)
            val events = usageStats.queryEvents(from, now)
            val read = mutableListOf<DeviceTimeline.AppEvent>()
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val type = when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> DeviceTimeline.AppEventType.RESUMED
                    UsageEvents.Event.ACTIVITY_PAUSED -> DeviceTimeline.AppEventType.PAUSED
                    UsageEvents.Event.FOREGROUND_SERVICE_START -> DeviceTimeline.AppEventType.SERVICE_START
                    UsageEvents.Event.FOREGROUND_SERVICE_STOP -> DeviceTimeline.AppEventType.SERVICE_STOP
                    UsageEvents.Event.DEVICE_STARTUP -> DeviceTimeline.AppEventType.DEVICE_START
                    else -> continue
                }
                read += DeviceTimeline.AppEvent(event.timeStamp, event.packageName, event.className.orEmpty(), type)
            }
            timeline.applyAppEvents(read, now)
            lastMillis = now
        }
    }

    private const val FIRST_READ_MILLIS = 24 * 3_600_000L
}
