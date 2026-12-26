package io.github.mrautio.sensormonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Foreground service that listens to the sessions of [MonitorRepository.config], each a sensor at a rate hint of a
 * listener of its own, and publishes what they receive to [MonitorRepository.sessions]. Being a foreground service,
 * it keeps receiving events while the app is in the background, and its partial wake lock keeps non-wake-up sensors
 * reporting with the screen off.
 *
 * Events are received and measured on a thread of their own, so that fast sensors do not load the main thread and
 * the UI does not delay events.
 *
 * It also follows what else runs, camera and microphone capture and, with usage access, the apps on screen and of
 * foreground services, so that each episode of another listener tells what ran during it.
 */
class SensorMonitorService : Service() {

    private lateinit var sensorManager: SensorManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var wakeLock: PowerManager.WakeLock? = null

    /** Listening sessions by id, accessed only on the handler thread. */
    private val sessions = LinkedHashMap<Int, Session>()
    private var ticks = 0

    // What else runs, accessed only on the handler thread but for the capture monitor, of the main thread
    private lateinit var timeline: DeviceTimeline
    private lateinit var appUsage: AppUsage.Reader
    private lateinit var captureMonitor: CaptureMonitor
    private lateinit var aloneRates: AloneRates

    /** Capture since the last sample, so that a capture shorter than a sample is not missed. */
    private var captureSinceSample = 0

    /** A sensor listened to at a rate hint, of a listener of its own, so that each has a connection of its own. */
    private inner class Session(val config: SessionConfig, private val sensor: Sensor) : SensorEventListener {
        private val stats = RateStats(
            RateStats.windowNanosFor(config.rate.expectedPeriodUs(config.sensor.minDelayUs, config.sensor.maxDelayUs)),
        )
        private val history = ArrayDeque<Float>(SessionState.HISTORY_SIZE)
        private val usageHistory = ArrayDeque<Boolean>(SessionState.HISTORY_SIZE)
        private val peakHistory = ArrayDeque<Float>(SessionState.HISTORY_SIZE)
        private val captureHistory = ArrayDeque<Int>(SessionState.HISTORY_SIZE)

        /** Contexts of finished episodes, by their start, which no longer change. */
        private val contexts = HashMap<Long, EpisodeContext>()
        private val learnedHz = aloneRates.get(config)
        private val detector = UsageDetector(config.expectedHz, learnedHz)
        private var recordedHz = learnedHz
        private var lastTimestamp = 0L
        private var latestValues: FloatArray? = null
        private var accuracy: Int? = null

        // No batching, maxReportLatency 0, so that events arrive as they are sampled
        fun start() = sensorManager.registerListener(this, sensor, config.rate.constant, 0, handler)

        fun stop() = sensorManager.unregisterListener(this)

        override fun onSensorChanged(event: SensorEvent) {
            stats.record(event.timestamp, SystemClock.elapsedRealtimeNanos())
            if (lastTimestamp != 0L) detector.record(event.timestamp - lastTimestamp, event.timestamp)
            lastTimestamp = event.timestamp
            latestValues = event.values
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
            this.accuracy = accuracy
        }

        /** Current results, adding them, and the [capture] flags of the sample, to the history when [sample] is true. */
        fun state(nowNanos: Long, running: Boolean, sample: Boolean, capture: Int): SessionState {
            val snapshot = stats.snapshot(nowNanos)
            // A listener that receives no events, as one stopped, detects nothing
            val detected = detector.detected && snapshot.windowCount > 0
            if (sample) {
                val (detectedInSample, peakHz) = detector.takeSample()
                history.push(snapshot.windowHz.toFloat())
                usageHistory.push(detectedInSample && snapshot.windowCount > 0)
                peakHistory.push(peakHz?.toFloat() ?: 0f)
                captureHistory.push(capture)
            }
            // A lower baseline is a lower rate alone, which later sessions start of
            detector.baselineHz?.let { baseline ->
                if (recordedHz == null || baseline < recordedHz!!) {
                    aloneRates.record(config, baseline)
                    recordedHz = baseline
                }
            }
            // Sensor timestamps are of elapsedRealtimeNanos, shown of the wall clock
            val wallOffsetMillis = System.currentTimeMillis() - nowNanos / 1_000_000
            val usage = UsageState(
                detected = detected,
                cleanedHz = detector.cleanedHz,
                baselineHz = detector.baselineHz,
                learnedHz = learnedHz,
                fasterThanExpected = detector.fasterThanExpected,
                episodeCount = detector.episodeCount,
                detectedSeconds = detector.detectedSeconds,
                episodes = detector.episodes.asReversed().map { episode ->
                    val start = wallOffsetMillis + episode.startNanos / 1_000_000
                    val end = if (episode.ongoing) System.currentTimeMillis() else wallOffsetMillis + episode.endNanos / 1_000_000
                    val context = contexts[episode.startNanos] ?: timeline.context(start, end).also {
                        if (!episode.ongoing && timeline.isFinal(end)) contexts[episode.startNanos] = it
                    }
                    EpisodeView(start, episode.seconds, episode.peakHz, episode.ongoing, context)
                },
            )
            contexts.keys.retainAll(detector.episodes.map { it.startNanos }.toSet())
            return SessionState(
                config, running, snapshot, history.toList(), latestValues?.copyOf(), accuracy, usage,
                usageHistory.toList(), peakHistory.toList(), captureHistory.toList(),
            )
        }

        private fun <T> ArrayDeque<T>.push(value: T) {
            if (size == SessionState.HISTORY_SIZE) removeFirst()
            addLast(value)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            // App events are read every second, as they are read of the system's records
            if (ticks % NOTIFICATION_EVERY_TICKS == 0) appUsage.read()
            publish(running = true)
            // The notification is updated less often than the UI, the system rate limits its updates
            if (++ticks % NOTIFICATION_EVERY_TICKS == 0) updateNotification()
            handler.postDelayed(this, SessionState.HISTORY_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(SensorManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        thread = HandlerThread("sensor-monitor", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
        handler = Handler(thread.looper)

        aloneRates = AloneRates(this)
        timeline = DeviceTimeline(packageName)
        appUsage = AppUsage.Reader(this, timeline)
        captureMonitor = CaptureMonitor(this) { state ->
            val flags = CaptureFlags(camera = state.cameraInUse, microphone = state.microphoneInUse)
            val time = System.currentTimeMillis()
            handler.post {
                timeline.setCapture(time, flags)
                captureSinceSample = captureSinceSample or flags.bits
            }
        }
        captureMonitor.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val config = MonitorRepository.config.value

        // A service started with startForegroundService has to be in the foreground within seconds, also when it
        // stops right away
        val notification = notification(config.map { it to null })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (config.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        MonitorRepository.setRunning(true)
        handler.post { apply(config) }
        return START_NOT_STICKY
    }

    /**
     * Listens to the sessions of [config]: those that are new or changed start anew, those that are gone stop, and
     * those that are the same go on undisturbed.
     */
    private fun apply(config: List<SessionConfig>) {
        val wanted = config.associateBy { it.id }
        sessions.entries.removeAll { (id, session) ->
            (wanted[id] != session.config).also { if (it) session.stop() }
        }
        for (entry in config) {
            if (entry.id in sessions) continue
            val sensor = sensorManager.getSensorList(entry.sensor.type).firstOrNull(entry.sensor::matches)
            val session = sensor?.let { Session(entry, it) }
            if (session == null || !session.start()) {
                Log.w(TAG, "could not listen to ${entry.sensor.name}")
                continue
            }
            Log.i(TAG, "session ${entry.id}: listening to ${entry.sensor.name} at ${entry.rate}")
            sessions[entry.id] = session
        }
        // Keeps the order of the configuration, which the notification lists them in
        val ordered = config.mapNotNull { entry -> sessions[entry.id]?.let { entry.id to it } }
        sessions.clear()
        sessions.putAll(ordered)

        if (sessions.isEmpty()) {
            stopSelf()
            return
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun publish(running: Boolean) {
        val now = SystemClock.elapsedRealtimeNanos()
        val capture = captureSinceSample
        if (running) captureSinceSample = timeline.currentCapture.bits
        MonitorRepository.publish(sessions.mapValues { (_, session) -> session.state(now, running, sample = running, capture) })
    }

    private fun updateNotification() {
        val results = MonitorRepository.sessions.value
        notificationManager.notify(
            NOTIFICATION_ID,
            notification(sessions.values.map { it.config to results[it.config.id] }),
        )
    }

    private fun notification(sessions: List<Pair<SessionConfig, SessionState?>>): Notification {
        val lines = sessions.map { (config, state) ->
            val requested = config.requestedHz?.let { "%.1f".format(Locale.ROOT, it) } ?: "max"
            val received = state?.stats?.let { "%.1f".format(Locale.ROOT, it.windowHz) } ?: "–"
            val other = if (state?.usage?.detected == true) " · other listener" else ""
            "${config.sensor.name} · ${config.rate.label}: $requested → $received Hz$other"
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, SensorMonitorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (sessions.size == 1) "Listening to 1 sensor" else "Listening to ${sessions.size} sensors"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sensor)
            // The color of the instance, which tells A's notifications from B's
            .setColor(getColor(R.color.instance_color))
            .setContentTitle(title)
            .setContentText(lines.firstOrNull().orEmpty())
            .setStyle(NotificationCompat.InboxStyle().also { style -> lines.forEach(style::addLine) })
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SensorMonitor:monitor")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    override fun onDestroy() {
        captureMonitor.stop()
        // The last results stay visible, marked stopped
        handler.post {
            handler.removeCallbacks(tick)
            sessions.values.forEach { it.stop() }
            publish(running = false)
            sessions.clear()
        }
        thread.quitSafely()
        wakeLock?.release()
        wakeLock = null
        MonitorRepository.setRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "SensorMonitor"
        private const val CHANNEL_ID = "monitor"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_EVERY_TICKS = 4
        private const val ACTION_STOP = "io.github.mrautio.sensormonitor.STOP"

        /** Listens to the sessions of [MonitorRepository.config], starting the service or updating the running one. */
        fun apply(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, SensorMonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SensorMonitorService::class.java))
        }
    }
}
