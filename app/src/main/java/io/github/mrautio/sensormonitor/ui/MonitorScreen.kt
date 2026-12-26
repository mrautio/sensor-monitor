package io.github.mrautio.sensormonitor.ui

import android.hardware.Sensor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mrautio.sensormonitor.AppsNow
import io.github.mrautio.sensormonitor.CameraCapture
import io.github.mrautio.sensormonitor.DeviceTimeline
import io.github.mrautio.sensormonitor.CaptureFlags
import io.github.mrautio.sensormonitor.EpisodeContext
import io.github.mrautio.sensormonitor.CaptureState
import io.github.mrautio.sensormonitor.CaptureStatus
import io.github.mrautio.sensormonitor.MicrophoneCapture
import io.github.mrautio.sensormonitor.OwnCapture
import io.github.mrautio.sensormonitor.R
import io.github.mrautio.sensormonitor.SensorInfo
import io.github.mrautio.sensormonitor.SensorRate
import io.github.mrautio.sensormonitor.SessionConfig
import io.github.mrautio.sensormonitor.SessionState
import io.github.mrautio.sensormonitor.expectedHz
import io.github.mrautio.sensormonitor.periodUsToHz
import io.github.mrautio.sensormonitor.requestedHz
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Picker target of a new session, instead of the id of the session whose sensor is changed. */
private const val NEW_SESSION = -1

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorScreen(
    sensors: List<SensorInfo>,
    config: List<SessionConfig>,
    sessions: Map<Int, SessionState>,
    running: Boolean,
    capture: CaptureState,
    ownCapture: OwnCapture,
    usageAccess: Boolean,
    apps: AppsNow?,
    onAllowUsageAccess: () -> Unit,
    onRecordMicrophone: (Boolean) -> Unit,
    onRecordCamera: (String, Boolean) -> Unit,
    onConfigChange: (List<SessionConfig>) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }

    fun replace(id: Int, change: (SessionConfig) -> SessionConfig) =
        onConfigChange(config.map { if (it.id == id) change(it) else it })

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = { TextButton(onClick = { picking = NEW_SESSION }) { Text("+ Add sensor") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (sensors.isEmpty()) {
                Text("This device has no sensors that can be listened to.")
                return@Column
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStart, enabled = !running && config.isNotEmpty()) { Text("Start") }
                OutlinedButton(onClick = onStop, enabled = running) { Text("Stop") }
            }
            CaptureCard(capture, ownCapture, apps, onRecordMicrophone, onRecordCamera)
            if (!usageAccess) UsageAccessCard(onAllowUsageAccess)
            Text(
                "Each sensor has a listener of its own. Rate hints are hints: a sensor runs at the fastest rate any " +
                    "listener of any app asks for, and the system may deliver that to all of them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (config.isEmpty()) {
                Text("Add a sensor to listen to.", style = MaterialTheme.typography.bodyMedium)
            }
            config.forEach { session ->
                SessionCard(
                    config = session,
                    // Results of an earlier sensor or rate of the session are not shown as its own
                    state = sessions[session.id]?.takeIf { it.config == session },
                    running = running,
                    // Listeners of this app to the same sensor, which are other listeners to it as well
                    siblings = config.filter { it.id != session.id && it.sensor == session.sensor }.map { it.rate },
                    onRateChange = { rate -> replace(session.id) { it.copy(rate = rate) } },
                    onChangeSensor = { picking = session.id },
                    onRemove = { onConfigChange(config.filter { it.id != session.id }) },
                )
            }
        }
    }

    picking?.let { target ->
        SensorPicker(
            sensors = sensors,
            selected = config.firstOrNull { it.id == target }?.sensor,
            onPick = { sensor ->
                picking = null
                if (target == NEW_SESSION) {
                    val id = (config.maxOfOrNull { it.id } ?: 0) + 1
                    onConfigChange(config + SessionConfig(id, sensor, SensorRate.GAME))
                } else {
                    replace(target) { it.copy(sensor = sensor) }
                }
            },
            onDismiss = { picking = null },
        )
    }
}

/**
 * Whether the microphone and the cameras capture, by any app, which can make sensors run faster, e.g. OIS, and
 * buttons to capture them from this app, so that another app sees them in use.
 */
@Composable
private fun CaptureCard(
    capture: CaptureState,
    own: OwnCapture,
    apps: AppsNow?,
    onRecordMicrophone: (Boolean) -> Unit,
    onRecordCamera: (String, Boolean) -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Capture in use", style = MaterialTheme.typography.titleSmall)

            val mine = own.microphone
            val others = capture.recordings.filter { mine == null || it.sessionId != mine.sessionId }
            val microphone = buildList {
                mine?.let { add("this app: " + microphoneDetail(it)) }
                if (capture.inCall) add("phone call")
                if (others.isNotEmpty()) {
                    add(
                        "other: " + others.joinToString(", ") { it.source + if (it.silenced) " (silenced)" else "" } +
                            since(capture.microphoneSinceMillis),
                    )
                }
            }
            StatusRow(
                label = "Microphone",
                busy = capture.microphoneInUse,
                detail = microphone.joinToString("\n").ifEmpty { "idle" },
                recording = mine != null,
                onRecord = onRecordMicrophone,
            )

            if (capture.cameras.isEmpty()) {
                Text("No cameras", style = MaterialTheme.typography.bodyMedium)
            }
            capture.cameras.forEach { camera ->
                val stream = own.cameras[camera.id]
                val detail = when {
                    stream != null -> "this app: " + cameraDetail(stream) +
                        if (stream.status != CaptureStatus.CAPTURING && camera.inUse) "\nother: in use" else ""
                    camera.inUse -> "other: in use" + since(camera.sinceMillis)
                    else -> "idle"
                }
                StatusRow(
                    label = "Camera ${camera.id} · ${camera.facing}",
                    busy = camera.inUse,
                    detail = detail,
                    recording = stream != null,
                    onRecord = { onRecordCamera(camera.id, it) },
                )
            }

            // Who captures, of the capture of other apps, which the system does not tell
            val otherCaptures = buildList {
                if (others.isNotEmpty()) add("microphone" to capture.microphoneSinceMillis)
                capture.cameras
                    .filter { it.inUse && own.cameras[it.id]?.status != CaptureStatus.CAPTURING }
                    .forEach { add("camera ${it.id}" to it.sinceMillis) }
            }
            if (otherCaptures.isNotEmpty() && apps != null) CaptureCandidates(apps, otherCaptures)
        }
    }
}

/**
 * The apps likely capturing [captures], each a name and the time it started: the other apps' foreground services,
 * the only way of capture in the background since Android 11, of which the one started just before a capture is
 * likely its app, and the other apps on screen.
 */
@Composable
private fun CaptureCandidates(apps: AppsNow, captures: List<Pair<String, Long?>>) {
    val likely = captures.mapNotNull { (name, since) -> DeviceTimeline.likelyService(apps.services, since)?.let { it to name } }
        .groupBy({ it.first }, { it.second })
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(start = 18.dp)) {
        Text("Apps that may capture", style = MaterialTheme.typography.labelMedium)
        if (apps.services.isEmpty()) {
            Text("No other app runs a foreground service", style = MaterialTheme.typography.bodySmall)
        }
        apps.services.take(6).forEach { service ->
            val of = likely[service]
            Text(
                "${service.packageName} · ${service.shortComponent} · since ${clock(service.sinceMillis).substringBeforeLast('.')}" +
                    (of?.let { " — likely ${it.joinToString()}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = if (of != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (apps.foreground.isNotEmpty()) {
            Text(
                "On screen: " + apps.foreground.joinToString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** " · since 22:06:29" of a known start of a capture, " · since before watching" of one in use already. */
private fun since(millis: Long?) =
    if (millis != null) " · since " + clock(millis).substringBeforeLast('.') else " · already in use"

private fun microphoneDetail(capture: MicrophoneCapture) = when (capture.status) {
    CaptureStatus.CAPTURING -> buildString {
        append(capture.peakDbfs?.let { "%.0f dBFS".format(Locale.ROOT, it) } ?: "zeros")
        if (capture.silenced) append(" · silenced")
    }
    else -> capture.error ?: capture.status.name.lowercase()
}

private fun cameraDetail(capture: CameraCapture) = when (capture.status) {
    CaptureStatus.OPENING -> "opening"
    CaptureStatus.CAPTURING -> "%.0f fps".format(Locale.ROOT, capture.fps) + (capture.size?.let { " · $it" } ?: "")
    else -> capture.error ?: capture.status.name.lowercase()
}

@Composable
private fun StatusRow(label: String, busy: Boolean, detail: String, recording: Boolean, onRecord: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(10.dp).clip(CircleShape)
                .background(if (busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.4f))
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = if (busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.6f),
        )
        TextButton(onClick = { onRecord(!recording) }) {
            Text(if (recording) "■ Stop" else "● Rec", color = if (recording) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SessionCard(
    config: SessionConfig,
    state: SessionState?,
    running: Boolean,
    siblings: List<SensorRate>,
    onRateChange: (SensorRate) -> Unit,
    onChangeSensor: () -> Unit,
    onRemove: () -> Unit,
) {
    val sensor = config.sensor
    val stats = state?.stats
    val requested = config.requestedHz
    val expected = config.expectedHz
    val clamped = expected != null && expected != requested

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(10.dp).clip(CircleShape).background(
                        if (running && state?.running == true) Color(0xFF4CAF50) else MaterialTheme.colorScheme.outline,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f).clickable(onClick = onChangeSensor)) {
                    Text(sensor.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        sensorSummary(sensor),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onRemove) { Text("Remove") }
            }

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SensorRate.entries.forEachIndexed { i, entry ->
                    SegmentedButton(
                        selected = config.rate == entry,
                        onClick = { onRateChange(entry) },
                        shape = SegmentedButtonDefaults.itemShape(i, SensorRate.entries.size),
                        icon = {},
                        // Five hints fit a phone's width with less padding than the default
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(entry.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) }
                }
            }

            Row(Modifier.fillMaxWidth()) {
                BigValue("Requested", requested?.let(::hz) ?: "max", MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                BigValue("Received", stats?.let { hz(it.windowHz) } ?: "–", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
            }
            if (clamped) {
                Text(
                    "The sensor's limits clamp the request to ${hz(expected)}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (sensor.reportingMode != Sensor.REPORTING_MODE_CONTINUOUS) {
                Text(
                    "This sensor reports on change, so it can send fewer events than requested.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state != null) {
                UsageStatus(state, siblings)
                RateChart(state.history, requested, expected, state.usageHistory, state.peakHistory, state.captureHistory)
                Legend(
                    showExpected = clamped,
                    showOther = state.usageHistory.any { it },
                    showCamera = state.captureHistory.any { it and CaptureFlags.CAMERA != 0 },
                    showMicrophone = state.captureHistory.any { it and CaptureFlags.MICROPHONE != 0 },
                )
                HorizontalDivider()
                InfoRow("Received / expected", expected?.let { "%.1f %%".format(Locale.ROOT, state.stats.windowHz / it * 100) } ?: "–")
                InfoRow("Average since start", hz(state.stats.averageHz))
                InfoRow("Instant (last interval)", state.stats.instantHz?.let(::hz) ?: "–")
                InfoRow("Cleaned / baseline", "${state.usage.cleanedHz?.let(::hz) ?: "–"} / ${state.usage.baselineHz?.let(::hz) ?: "–"}")
                InfoRow("Rate alone (learned)", state.usage.learnedHz?.let(::hz) ?: "not yet")
                InfoRow(
                    "Other listener",
                    when {
                        state.usage.episodeCount > 0 ->
                            "${state.usage.episodeCount}× · %.2f s in all".format(Locale.ROOT, state.usage.detectedSeconds)
                        state.usage.fasterThanExpected -> "possibly all along"
                        else -> "not detected"
                    },
                )
                // Exact bounds of each episode, of a burst of half a second as well as of a long use
                state.usage.episodes.take(5).forEach { episode ->
                    InfoRow(
                        if (episode.ongoing) "  now" else "  " + clock(episode.startMillis),
                        "%.2f s · peak %s".format(Locale.ROOT, episode.seconds, hz(episode.peakHz)) +
                            if (episode.ongoing) " · ongoing" else "",
                    )
                    EpisodeContextText(episode.context)
                }
                InfoRow("Events", "${state.stats.totalCount} (${state.stats.windowCount} in the last ${seconds(state.stats.windowSeconds)})")
                InfoRow("Interval mean", ms(state.stats.intervalMeanMs))
                InfoRow("Interval min / max", "${ms(state.stats.intervalMinMs)} / ${ms(state.stats.intervalMaxMs)}")
                InfoRow("Jitter (std dev)", ms(state.stats.intervalStdDevMs))
                InfoRow("Accuracy", state.accuracy?.let(::accuracyName) ?: "–")
                state.latestValues?.let { values ->
                    InfoRow("Values", values.joinToString("  ") { "%.4f".format(Locale.ROOT, it) })
                }
            }
        }
    }
}

@Composable
private fun BigValue(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.headlineMedium, color = color)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(showExpected: Boolean, showOther: Boolean, showCamera: Boolean, showMicrophone: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LegendItem("received", MaterialTheme.colorScheme.primary)
        LegendItem("requested", MaterialTheme.colorScheme.tertiary)
        if (showExpected) LegendItem("expected", MaterialTheme.colorScheme.outline)
        if (showOther) LegendItem("other listener", MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
        if (showCamera) LegendItem("camera", CAMERA_COLOR)
        if (showMicrophone) LegendItem("microphone", MICROPHONE_COLOR)
    }
}

/**
 * What ran during an episode: the apps on screen, of which the first is the one at its start, the apps of foreground
 * services, and capture, of which one likely caused it.
 */
@Composable
private fun EpisodeContextText(context: EpisodeContext) {
    val parts = buildList {
        context.foreground?.let { apps ->
            val atStart = context.foregroundAtStart.orEmpty()
            // The apps at the start first, as the likeliest cause, then those that came on screen during it
            val ordered = atStart + (apps - atStart.toSet())
            add("on screen: " + ordered.joinToString().ifEmpty { "none recorded" })
        }
        context.services?.takeIf { it.isNotEmpty() }?.let { add("services: " + it.joinToString()) }
        if (context.camera) add("camera in use")
        if (context.microphone) add("microphone in use")
    }
    if (parts.isEmpty()) return
    Text(
        parts.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp),
    )
}

/** Asks for usage access, without which episodes do not tell the apps that ran during them. */
@Composable
private fun UsageAccessCard(onAllow: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Allow usage access to see which apps were on screen or running services when another listener used a sensor.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAllow) { Text("Allow") }
        }
    }
}

/**
 * Whether another listener uses the sensor, by the rate this one receives: of another app, or of another session of
 * this app to the same sensor, of [siblings] rates, which cannot be told apart.
 */
@Composable
private fun UsageStatus(state: SessionState, siblings: List<SensorRate>) {
    val usage = state.usage
    val (color, text) = when {
        !state.running -> MaterialTheme.colorScheme.outline to "Stopped"
        usage.cleanedHz == null -> MaterialTheme.colorScheme.outline to "Measuring…"
        usage.detected -> MaterialTheme.colorScheme.error to
            "Another listener is using this sensor: receiving ${hz(usage.cleanedHz)}, alone ${usage.baselineHz?.let(::hz)}"
        usage.fasterThanExpected -> MaterialTheme.colorScheme.tertiary to
            "Faster than requested since the start: another listener has used this sensor all along, or the " +
            "sensor's slowest rate of this request is ${usage.baselineHz?.let(::hz)}. Run it once with no " +
            "other listener to learn its rate alone; later runs then detect a listener that was there first."
        else -> Color(0xFF4CAF50) to "No other listener detected"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (usage.detected) color else Color.Unspecified)
        }
        if (siblings.isNotEmpty() && state.running) {
            Text(
                "This app listens to it too, at ${siblings.joinToString { it.label }}: those listeners count as others.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 14.dp, height = 3.dp).background(color))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f))
    }
}

@Composable
private fun SensorPicker(sensors: List<SensorInfo>, selected: SensorInfo?, onPick: (SensorInfo) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Sensor") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(sensors) { sensor ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(sensor) }
                            .background(if (sensor == selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Text(sensor.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            sensorSummary(sensor),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    )
}

/** Type, reporting mode and rate range of a sensor, e.g. "accelerometer · continuous · 2.0–100 Hz". */
private fun sensorSummary(sensor: SensorInfo): String {
    val fastest = sensor.minDelayUs.takeIf { it > 0 }?.let { periodUsToHz(it) }
    val slowest = sensor.maxDelayUs.takeIf { it > 0 }?.let { periodUsToHz(it) }
    val range = when {
        fastest != null && slowest != null -> " · ${num(slowest)}–${hz(fastest)}"
        fastest != null -> " · max ${hz(fastest)}"
        else -> ""
    }
    val wakeUp = if (sensor.isWakeUp) " · wake-up" else ""
    return "${sensor.shortType} · ${sensor.reportingModeName}$range$wakeUp"
}

private fun num(value: Double) = if (value >= 100) "%.0f".format(Locale.ROOT, value) else "%.1f".format(Locale.ROOT, value)

private fun hz(value: Double) = "${num(value)} Hz"

private fun clock(millis: Long) = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date(millis))

private fun seconds(value: Double) = if (value == 1.0) "second" else "%.0f s".format(Locale.ROOT, value)

private fun ms(value: Double?) = value?.let { "%.2f ms".format(Locale.ROOT, it) } ?: "–"

private fun accuracyName(accuracy: Int) = when (accuracy) {
    3 -> "high"
    2 -> "medium"
    1 -> "low"
    0 -> "unreliable"
    -1 -> "no contact"
    else -> accuracy.toString()
}
