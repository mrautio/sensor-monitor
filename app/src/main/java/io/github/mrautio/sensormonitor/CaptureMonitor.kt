package io.github.mrautio.sensormonitor

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A camera, and since when it is in use, of the wall clock, null when it was already when watching started. */
data class CameraStatus(val id: String, val facing: String, val inUse: Boolean, val sinceMillis: Long? = null)

/**
 * A recording of any app. Since Android 10 the app of another app's recording is not told; its source and session
 * are, of which the session tells this app's own recording apart.
 */
data class RecordingStatus(val source: String, val silenced: Boolean, val sessionId: Int)

data class CaptureState(
    val cameras: List<CameraStatus> = emptyList(),
    val recordings: List<RecordingStatus> = emptyList(),
    /** AudioManager.getMode: a cellular call captures the microphone in the modem, without a recording to see. */
    val audioMode: Int = AudioManager.MODE_NORMAL,
    /** Since when the microphone is in use, of the wall clock, null when it was already when watching started. */
    val microphoneSinceMillis: Long? = null,
) {
    val inCall: Boolean get() = audioMode == AudioManager.MODE_IN_CALL || audioMode == AudioManager.MODE_CALL_SCREENING
    val microphoneInUse: Boolean get() = recordings.isNotEmpty() || inCall
    val cameraInUse: Boolean get() = cameras.any { it.inUse }
}

/**
 * Whether the cameras and the microphone are capturing, by any app. Needs no permission: camera availability and
 * recording configurations are told to every app, without who captures.
 *
 * Callbacks arrive on the main thread, between [start] and [stop], and so do the calls of [onChange] of each new state.
 */
class CaptureMonitor(context: Context, private val onChange: (CaptureState) -> Unit = {}) {
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private val mutableState = MutableStateFlow(CaptureState())
    val state: StateFlow<CaptureState> = mutableState.asStateFlow()

    /** Ids of the cameras that some client has open, and since when, null of those open when watching started. */
    private val busyCameras = mutableMapOf<String, Long?>()
    private var microphoneSince: Long? = null
    private var microphoneWasInUse = false
    private var startedMillis = 0L

    /** The time of a change, null within the callbacks of the state at the start, which tell no change. */
    private fun changeTime(): Long? = System.currentTimeMillis().takeIf { it - startedMillis > INITIAL_MILLIS }

    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            busyCameras.remove(cameraId)
            update()
        }

        override fun onCameraUnavailable(cameraId: String) {
            if (cameraId !in busyCameras) busyCameras[cameraId] = changeTime()
            update()
        }
    }

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = update()
    }

    private val modeListener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AudioManager.OnModeChangedListener { update() }
    } else {
        null
    }

    /** Before Android 12 the audio mode has no listener, it is polled. */
    private val modePoll = object : Runnable {
        override fun run() {
            if (audioManager.mode != mutableState.value.audioMode) update()
            handler.postDelayed(this, 1_000)
        }
    }

    fun start() {
        busyCameras.clear()
        microphoneWasInUse = false
        microphoneSince = null
        startedMillis = System.currentTimeMillis()
        // Registering calls back with the current availability of every camera
        cameraManager.registerAvailabilityCallback(cameraCallback, handler)
        audioManager.registerAudioRecordingCallback(recordingCallback, handler)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.addOnModeChangedListener({ handler.post(it) }, modeListener as AudioManager.OnModeChangedListener)
        } else {
            handler.post(modePoll)
        }
        update()
    }

    fun stop() {
        cameraManager.unregisterAvailabilityCallback(cameraCallback)
        audioManager.unregisterAudioRecordingCallback(recordingCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.removeOnModeChangedListener(modeListener as AudioManager.OnModeChangedListener)
        } else {
            handler.removeCallbacks(modePoll)
        }
    }

    private fun update() {
        val cameras = runCatching { cameraManager.cameraIdList.toList() }
            .onFailure { Log.w(TAG, "camera list", it) }
            .getOrDefault(emptyList())
            .map { CameraStatus(it, facing(it), it in busyCameras, busyCameras[it]) }
        val recordings = audioManager.activeRecordingConfigurations.map {
            RecordingStatus(sourceName(it.audioSource), it.isClientSilenced, it.clientAudioSessionId)
        }
        val state = CaptureState(cameras, recordings, audioManager.mode)
        if (state.microphoneInUse && !microphoneWasInUse) microphoneSince = changeTime()
        microphoneWasInUse = state.microphoneInUse
        val withSince = state.copy(microphoneSinceMillis = if (state.microphoneInUse) microphoneSince else null)
        mutableState.value = withSince
        onChange(withSince)
    }

    private fun facing(id: String) = runCatching {
        when (cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)) {
            CameraCharacteristics.LENS_FACING_BACK -> "back"
            CameraCharacteristics.LENS_FACING_FRONT -> "front"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
            else -> "camera"
        }
    }.getOrDefault("camera")

    private companion object {
        const val TAG = "CaptureMonitor"

        /** Callbacks of the state at registration arrive within this of the start. */
        const val INITIAL_MILLIS = 1_000L

        fun sourceName(source: Int) = when (source) {
            MediaRecorder.AudioSource.DEFAULT -> "default"
            MediaRecorder.AudioSource.MIC -> "mic"
            MediaRecorder.AudioSource.VOICE_UPLINK -> "voice uplink"
            MediaRecorder.AudioSource.VOICE_DOWNLINK -> "voice downlink"
            MediaRecorder.AudioSource.VOICE_CALL -> "voice call"
            MediaRecorder.AudioSource.CAMCORDER -> "camcorder"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice recognition"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "voice communication"
            MediaRecorder.AudioSource.UNPROCESSED -> "unprocessed"
            MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "voice performance"
            1999 -> "hotword" // MediaRecorder.AudioSource.HOTWORD, hidden
            else -> "source $source"
        }
    }
}
