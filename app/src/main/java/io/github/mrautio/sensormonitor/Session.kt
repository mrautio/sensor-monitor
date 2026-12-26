package io.github.mrautio.sensormonitor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A sensor to listen to at a rate hint. The same sensor may be in several, each of a listener of its own, to see how
 * the hints of one app affect each other.
 */
data class SessionConfig(val id: Int, val sensor: SensorInfo, val rate: SensorRate)

/** What a session of the service received. */
data class SessionState(
    val config: SessionConfig,
    /** True while the service listens, false of the last results after it stopped. */
    val running: Boolean,
    val stats: RateSnapshot,
    /** Received frequency of the window, sampled every [HISTORY_INTERVAL_MS], oldest first. */
    val history: List<Float>,
    val latestValues: FloatArray?,
    val accuracy: Int?,
    val usage: UsageState,
    /** Whether another listener was detected, of each sample of [history], also between two samples. */
    val usageHistory: List<Boolean>,
    /** Highest cleaned rate of each sample of [history], which shows a burst the window averages away; 0 of none. */
    val peakHistory: List<Float>,
    /** Capture by any app of each sample of [history], of [CaptureFlags] bits, also between two samples. */
    val captureHistory: List<Int>,
) {
    val sensor: SensorInfo get() = config.sensor
    val rate: SensorRate get() = config.rate

    // FloatArray compares by identity, which is enough for a state that is replaced, never mutated
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)

    companion object {
        const val HISTORY_INTERVAL_MS = 250L
        const val HISTORY_SIZE = 240 // 60 seconds
    }
}

/** Whether another listener uses the sensor of a session, see [UsageDetector]. */
data class UsageState(
    val detected: Boolean,
    val cleanedHz: Double?,
    val baselineHz: Double?,
    /** The rate the sensor delivered alone of the request in earlier sessions, null before one did. */
    val learnedHz: Double?,
    val fasterThanExpected: Boolean,
    /** Times another listener was detected, and for how long in all, since the start. */
    val episodeCount: Int,
    val detectedSeconds: Double,
    /** The latest episodes, newest first. */
    val episodes: List<EpisodeView>,
)

/** An episode of [UsageEpisode], of a wall clock start, and what ran during it. */
data class EpisodeView(
    val startMillis: Long,
    val seconds: Double,
    val peakHz: Double,
    val ongoing: Boolean,
    val context: EpisodeContext,
)

/** Period requested by the hint, null for FASTEST of a sensor of no minimum period. */
val SessionConfig.requestedHz: Double? get() = rate.requestedPeriodUs(sensor.minDelayUs)?.let(::periodUsToHz)

/** Frequency the sensor can deliver of the request, which differs from it when clamped to the sensor's limits. */
val SessionConfig.expectedHz: Double?
    get() = rate.expectedPeriodUs(sensor.minDelayUs, sensor.maxDelayUs)?.let(::periodUsToHz)

/**
 * The lowest rate each sensor has delivered of each request, learned across sessions, as the rate it delivers alone:
 * the paper's profiling of a device, done as the app is used. It is the baseline of a session that starts while
 * another listener already runs, and so never receives its own rate.
 */
class AloneRates(context: Context) {
    private val prefs = context.getSharedPreferences("alone_rates", Context.MODE_PRIVATE)

    fun get(config: SessionConfig): Double? =
        key(config).let { if (prefs.contains(it)) prefs.getFloat(it, 0f).toDouble() else null }

    /** Records [hz] as the rate alone of the sensor and request of [config], when lower than the one known. */
    fun record(config: SessionConfig, hz: Double) {
        val known = get(config)
        if (known == null || hz < known) prefs.edit().putFloat(key(config), hz.toFloat()).apply()
    }

    private fun key(config: SessionConfig) = with(config.sensor) { "$type|$name|$vendor|$version|${config.rate.name}" }
}

/**
 * The sessions the user has defined and what the service received of them. The service lives in the same process as
 * the activity, so they share this instead of passing the configuration in intents.
 */
object MonitorRepository {
    private val mutableConfig = MutableStateFlow<List<SessionConfig>>(emptyList())
    private val mutableSessions = MutableStateFlow<Map<Int, SessionState>>(emptyMap())
    private val mutableRunning = MutableStateFlow(false)
    private var loaded = false

    /** The sessions to listen to, in the order they were added. */
    val config: StateFlow<List<SessionConfig>> = mutableConfig.asStateFlow()

    /** Results of the sessions, by id. */
    val sessions: StateFlow<Map<Int, SessionState>> = mutableSessions.asStateFlow()

    val running: StateFlow<Boolean> = mutableRunning.asStateFlow()

    /** Loads the saved sessions once a process, or the accelerometer at GAME when none are saved. */
    fun load(context: Context, sensors: List<SensorInfo>) {
        if (loaded) return
        loaded = true
        val saved = prefs(context).getString(KEY_SESSIONS, null)
        mutableConfig.value = if (saved != null) {
            decode(saved, sensors)
        } else {
            listOfNotNull(sensors.firstOrNull { it.type == android.hardware.Sensor.TYPE_ACCELEROMETER }?.let { SessionConfig(1, it, SensorRate.GAME) })
        }
    }

    fun update(context: Context, config: List<SessionConfig>) {
        mutableConfig.value = config
        prefs(context).edit().putString(KEY_SESSIONS, encode(config)).apply()
    }

    internal fun publish(sessions: Map<Int, SessionState>) {
        mutableSessions.value = sessions
    }

    internal fun setRunning(running: Boolean) {
        mutableRunning.value = running
    }

    private fun prefs(context: Context) = context.getSharedPreferences("sessions", Context.MODE_PRIVATE)

    private fun encode(config: List<SessionConfig>) = JSONArray(
        config.map {
            JSONObject()
                .put("id", it.id)
                .put("type", it.sensor.type)
                .put("name", it.sensor.name)
                .put("vendor", it.sensor.vendor)
                .put("version", it.sensor.version)
                .put("rate", it.rate.name)
        },
    ).toString()

    /** Saved sessions of the sensors of the device, without those of sensors it no longer has. */
    private fun decode(json: String, sensors: List<SensorInfo>): List<SessionConfig> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { i ->
            val o = array.getJSONObject(i)
            val sensor = sensors.firstOrNull {
                it.type == o.getInt("type") && it.name == o.getString("name") &&
                    it.vendor == o.getString("vendor") && it.version == o.getInt("version")
            } ?: return@mapNotNull null
            val rate = SensorRate.entries.firstOrNull { it.name == o.getString("rate") } ?: return@mapNotNull null
            SessionConfig(o.getInt("id"), sensor, rate)
        }
    }.getOrDefault(emptyList())

    private const val KEY_SESSIONS = "sessions"
}
