package io.github.mrautio.sensormonitor

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.os.Build
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mrautio.sensormonitor.ui.MonitorScreen

class MainActivity : ComponentActivity() {

    private lateinit var captureMonitor: CaptureMonitor

    /** Whether usage access is granted, of the last time the activity was resumed, as it is granted in Settings. */
    private val usageAccess = mutableStateOf(false)

    // Apps on screen and foreground services, of which one likely captures what the capture panel shows in use
    private lateinit var deviceTimeline: DeviceTimeline
    private lateinit var appUsage: AppUsage.Reader
    private val apps = mutableStateOf<AppsNow?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appsPoll = object : Runnable {
        override fun run() {
            apps.value = if (AppUsage.hasAccess(this@MainActivity)) {
                appUsage.read()
                AppsNow(deviceTimeline.foregroundNow, deviceTimeline.runningServices())
            } else {
                null
            }
            mainHandler.postDelayed(this, 1_000)
        }
    }

    // The service runs without the permission too, only its notification is not shown
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        SensorMonitorService.apply(this)
    }

    /** Capture that waits for the answer to its permission request. */
    private var pendingCapture: (() -> Unit)? = null

    private val capturePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            pendingCapture?.invoke()
        } else {
            Toast.makeText(this, "Capture needs the permission", Toast.LENGTH_SHORT).show()
        }
        pendingCapture = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sensors = SensorInfo.listenable(getSystemService(SensorManager::class.java)).map(SensorInfo::of)
        MonitorRepository.load(this, sensors)
        captureMonitor = CaptureMonitor(this)
        deviceTimeline = DeviceTimeline(packageName)
        appUsage = AppUsage.Reader(this, deviceTimeline)

        setContent {
            val dark = isSystemInDarkTheme()
            val context = LocalContext.current
            val colors = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                val config by MonitorRepository.config.collectAsStateWithLifecycle()
                val sessions by MonitorRepository.sessions.collectAsStateWithLifecycle()
                val running by MonitorRepository.running.collectAsStateWithLifecycle()
                val capture by captureMonitor.state.collectAsStateWithLifecycle()
                val ownCapture by CaptureRepository.state.collectAsStateWithLifecycle()
                MonitorScreen(
                    sensors = sensors,
                    config = config,
                    sessions = sessions,
                    running = running,
                    capture = capture,
                    ownCapture = ownCapture,
                    usageAccess = usageAccess.value,
                    apps = apps.value,
                    onAllowUsageAccess = ::openUsageAccessSettings,
                    onRecordMicrophone = { start ->
                        withPermission(Manifest.permission.RECORD_AUDIO, start) { CaptureService.microphone(this, start) }
                    },
                    onRecordCamera = { id, start ->
                        withPermission(Manifest.permission.CAMERA, start) { CaptureService.camera(this, id, start) }
                    },
                    onConfigChange = { update(it, running) },
                    onStart = ::start,
                    onStop = { SensorMonitorService.stop(this) },
                )
            }
        }
    }

    // Capture is watched only while it is shown
    override fun onStart() {
        super.onStart()
        captureMonitor.start()
        mainHandler.post(appsPoll)
    }

    override fun onResume() {
        super.onResume()
        usageAccess.value = AppUsage.hasAccess(this)
    }

    /** Opens usage access of this app, or of all apps where the device has no page of one. */
    private fun openUsageAccessSettings() {
        try {
            startActivity(AppUsage.settingsIntent(this))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
    }

    override fun onStop() {
        captureMonitor.stop()
        mainHandler.removeCallbacks(appsPoll)
        super.onStop()
    }

    /** Saves the sessions, which the running service switches to right away. */
    private fun update(config: List<SessionConfig>, running: Boolean) {
        MonitorRepository.update(this, config)
        if (running) SensorMonitorService.apply(this)
    }

    /** Runs [action], asking for [permission] first when starting without it. */
    private fun withPermission(permission: String, start: Boolean, action: () -> Unit) {
        if (!start || ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingCapture = action
            capturePermission.launch(permission)
        }
    }

    private fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SensorMonitorService.apply(this)
        }
    }
}
