package io.github.mrautio.sensormonitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.log10

enum class CaptureStatus { OPENING, CAPTURING, DISCONNECTED, ERROR }

/** This app's microphone recording. */
data class MicrophoneCapture(
    val status: CaptureStatus,
    /** Peak level of the last half second in dBFS, null when the samples were all 0, as of a silenced client. */
    val peakDbfs: Double?,
    /** True when the system gives this app silence, because another app's capture takes precedence. */
    val silenced: Boolean,
    /** AudioRecord session, which tells this app's recording apart in the recording configurations. */
    val sessionId: Int,
    val error: String?,
)

/** This app's stream of a camera. */
data class CameraCapture(val status: CaptureStatus, val fps: Double, val size: String?, val error: String?)

/** What this app captures. */
data class OwnCapture(
    val microphone: MicrophoneCapture? = null,
    val cameras: Map<String, CameraCapture> = emptyMap(),
)

object CaptureRepository {
    private val mutableState = MutableStateFlow(OwnCapture())
    val state: StateFlow<OwnCapture> = mutableState.asStateFlow()

    internal fun publish(state: OwnCapture) {
        mutableState.value = state
    }
}

/**
 * Foreground service of the camera and microphone types that captures the microphone and cameras on request,
 * discarding what it captures, so that another app, or another instance of this one, sees them in use and competes
 * for them. Being a foreground service started from the app's UI, it keeps capturing in the background.
 */
class CaptureService : Service() {

    private lateinit var notificationManager: NotificationManager
    private lateinit var cameraManager: CameraManager
    private val main = Handler(Looper.getMainLooper())

    private var microphone: MicrophoneStream? = null
    private val cameras = sortedMapOf<String, CameraStream>()

    private val tick = object : Runnable {
        override fun run() {
            publish()
            main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        cameraManager = getSystemService(CameraManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.capture_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        main.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cameraId = intent?.getStringExtra(EXTRA_CAMERA)
        when (intent?.action) {
            ACTION_MICROPHONE_START -> if (microphone == null) {
                // In the foreground with the microphone type before capturing, which capture in the background needs
                enterForeground(microphone = true, camera = cameras.isNotEmpty())
                microphone = MicrophoneStream().also { it.start() }
            }
            ACTION_MICROPHONE_STOP -> {
                microphone?.stop()
                microphone = null
            }
            ACTION_CAMERA_START -> if (cameraId != null && cameraId !in cameras) {
                enterForeground(microphone = microphone != null, camera = true)
                cameras[cameraId] = CameraStream(cameraId).also { it.open() }
            }
            ACTION_CAMERA_STOP -> cameras.remove(cameraId)?.close()
            ACTION_STOP -> stopAll()
        }

        if (microphone == null && cameras.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            // Drops the type of what no longer captures
            enterForeground(microphone = microphone != null, camera = cameras.isNotEmpty())
        }
        publish()
        return START_NOT_STICKY
    }

    private fun enterForeground(microphone: Boolean, camera: Boolean) {
        val notification = notification(microphone, camera)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var types = 0
            if (microphone) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (camera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notification(microphone: Boolean, camera: Boolean): Notification {
        val what = buildList {
            if (microphone) add("microphone")
            if (camera) add(if (cameras.size > 1) "cameras ${cameras.keys.joinToString()}" else "camera ${cameras.keys.joinToString()}")
        }.joinToString(", ").ifEmpty { "nothing" }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sensor)
            // The color of the instance, which tells A's notifications from B's
            .setColor(getColor(R.color.instance_color))
            .setContentTitle("Capturing")
            .setContentText("${what.replaceFirstChar { it.uppercase() }}, discarded")
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun publish() {
        CaptureRepository.publish(OwnCapture(microphone?.state(), cameras.mapValues { it.value.state() }))
    }

    private fun stopAll() {
        microphone?.stop()
        microphone = null
        cameras.values.forEach { it.close() }
        cameras.clear()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        stopAll()
        publish()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Records the microphone on a thread of its own, keeping only the peak level. */
    private inner class MicrophoneStream {
        private var record: AudioRecord? = null
        private var thread: Thread? = null
        private val peak = AtomicInteger(0)
        @Volatile private var running = false
        @Volatile private var error: String? = null
        private var lastPeak = 0

        @SuppressLint("MissingPermission") // Checked, the activity asks for it before starting
        fun start() {
            if (ContextCompat.checkSelfPermission(this@CaptureService, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                error = "no permission"
                return
            }
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE / 5 * 2),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                error = "could not initialize"
                record.release()
                return
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                error = "could not start recording"
                record.release()
                return
            }
            this.record = record
            running = true
            thread = Thread({ read(record) }, "microphone").apply { start() }
            Log.i(TAG, "recording the microphone, session ${record.audioSessionId}")
        }

        private fun read(record: AudioRecord) {
            val buffer = ShortArray(SAMPLE_RATE / 20)
            while (running) {
                val count = record.read(buffer, 0, buffer.size)
                if (count < 0) {
                    error = "read error $count"
                    break
                }
                var max = 0
                for (i in 0 until count) max = maxOf(max, abs(buffer[i].toInt()))
                peak.accumulateAndGet(max) { a, b -> maxOf(a, b) }
            }
        }

        fun state(): MicrophoneCapture {
            val record = record
            // The peak of a tick, or of the last one when no buffer was read since, so that the level does not flicker
            val tickPeak = peak.getAndSet(0).takeIf { it > 0 } ?: lastPeak
            lastPeak = tickPeak
            return MicrophoneCapture(
                status = if (error != null) CaptureStatus.ERROR else CaptureStatus.CAPTURING,
                peakDbfs = tickPeak.takeIf { it > 0 }?.let { 20 * log10(it / 32768.0) },
                silenced = record?.activeRecordingConfiguration?.isClientSilenced == true,
                sessionId = record?.audioSessionId ?: 0,
                error = error,
            )
        }

        fun stop() {
            running = false
            thread?.join(500)
            record?.run {
                stop()
                release()
            }
            record = null
        }
    }

    /** Streams a camera at a small size into a reader that discards the frames, counting them. */
    private inner class CameraStream(private val id: String) {
        private val thread = HandlerThread("camera-$id").apply { start() }
        private val handler = Handler(thread.looper)
        private var device: CameraDevice? = null
        private var session: CameraCaptureSession? = null
        private var reader: ImageReader? = null

        @Volatile private var status = CaptureStatus.OPENING
        @Volatile private var error: String? = null
        private val frames = AtomicInteger(0)
        private var lastTick = SystemClock.elapsedRealtime()
        private var size: Size? = null

        @SuppressLint("MissingPermission") // Checked, the activity asks for it before starting
        fun open() {
            if (ContextCompat.checkSelfPermission(this@CaptureService, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                fail("no permission")
                return
            }
            try {
                val map = cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
                // The smallest of at least VGA, or the largest of a camera of only smaller ones
                val size = sizes.filter { it.width * it.height >= 640 * 480 }.minByOrNull { it.width * it.height }
                    ?: sizes.maxByOrNull { it.width * it.height }
                    ?: Size(640, 480)
                this.size = size
                reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).apply {
                    setOnImageAvailableListener({
                        it.acquireLatestImage()?.close()
                        frames.incrementAndGet()
                    }, handler)
                }
                cameraManager.openCamera(id, deviceCallback, handler)
            } catch (e: CameraAccessException) {
                fail(e.message ?: "camera access ${e.reason}")
            } catch (e: IllegalArgumentException) {
                fail(e.message ?: "no such camera")
            } catch (e: SecurityException) {
                fail(e.message ?: "not allowed")
            }
        }

        private val deviceCallback = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                device = camera
                val surface = reader!!.surface
                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(OutputConfiguration(surface)),
                    { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            this@CameraStream.session = session
                            try {
                                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    .apply { addTarget(surface) }.build()
                                session.setRepeatingRequest(request, null, handler)
                                status = CaptureStatus.CAPTURING
                                Log.i(TAG, "streaming camera $id at $size")
                            } catch (e: CameraAccessException) {
                                fail(e.message ?: "camera access ${e.reason}")
                            } catch (e: IllegalStateException) {
                                fail(e.message ?: "session closed")
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) = fail("could not configure a session")
                    },
                )
                try {
                    camera.createCaptureSession(config)
                } catch (e: CameraAccessException) {
                    fail(e.message ?: "camera access ${e.reason}")
                }
            }

            // A client of a higher priority, such as the app on top, took the camera
            override fun onDisconnected(camera: CameraDevice) {
                Log.i(TAG, "camera $id disconnected")
                status = CaptureStatus.DISCONNECTED
                error = "taken by another app"
                release()
            }

            override fun onError(camera: CameraDevice, code: Int) {
                fail(
                    when (code) {
                        ERROR_CAMERA_IN_USE -> "in use by a client of higher priority"
                        ERROR_MAX_CAMERAS_IN_USE -> "too many cameras open"
                        ERROR_CAMERA_DISABLED -> "disabled by policy"
                        ERROR_CAMERA_DEVICE -> "device error"
                        ERROR_CAMERA_SERVICE -> "camera service error"
                        else -> "error $code"
                    },
                )
            }
        }

        private fun fail(message: String) {
            Log.w(TAG, "camera $id: $message")
            status = CaptureStatus.ERROR
            error = message
            release()
        }

        fun state(): CameraCapture {
            val now = SystemClock.elapsedRealtime()
            val fps = frames.getAndSet(0) * 1000.0 / (now - lastTick).coerceAtLeast(1)
            lastTick = now
            return CameraCapture(status, if (status == CaptureStatus.CAPTURING) fps else 0.0, size?.let { "${it.width}×${it.height}" }, error)
        }

        private fun release() {
            session?.close()
            session = null
            device?.close()
            device = null
        }

        fun close() {
            handler.post {
                release()
                reader?.close()
                reader = null
                thread.quitSafely()
            }
        }
    }

    companion object {
        private const val TAG = "CaptureService"
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 2
        private const val TICK_MS = 500L
        private const val SAMPLE_RATE = 48_000
        private const val ACTION_MICROPHONE_START = "io.github.mrautio.sensormonitor.MICROPHONE_START"
        private const val ACTION_MICROPHONE_STOP = "io.github.mrautio.sensormonitor.MICROPHONE_STOP"
        private const val ACTION_CAMERA_START = "io.github.mrautio.sensormonitor.CAMERA_START"
        private const val ACTION_CAMERA_STOP = "io.github.mrautio.sensormonitor.CAMERA_STOP"
        private const val ACTION_STOP = "io.github.mrautio.sensormonitor.CAPTURE_STOP"
        private const val EXTRA_CAMERA = "camera"

        fun microphone(context: Context, start: Boolean) =
            send(context, if (start) ACTION_MICROPHONE_START else ACTION_MICROPHONE_STOP, start, null)

        fun camera(context: Context, id: String, start: Boolean) =
            send(context, if (start) ACTION_CAMERA_START else ACTION_CAMERA_STOP, start, id)

        private fun send(context: Context, action: String, start: Boolean, camera: String?) {
            val intent = Intent(context, CaptureService::class.java).setAction(action).putExtra(EXTRA_CAMERA, camera)
            // A start has to bring the service to the foreground; a stop only changes the one that runs
            if (start) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
        }
    }
}
