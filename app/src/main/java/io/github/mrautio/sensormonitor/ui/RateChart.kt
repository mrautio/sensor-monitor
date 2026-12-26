package io.github.mrautio.sensormonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import io.github.mrautio.sensormonitor.CaptureFlags
import io.github.mrautio.sensormonitor.SessionState
import java.util.Locale

/**
 * Received frequency over the last minute as a line, against the requested and the expected frequency as dashed
 * lines, on a scale from 0 that fits all of them. Samples of [flagged], of the same length as [history], are shaded.
 */
@Composable
fun RateChart(
    history: List<Float>,
    requestedHz: Double?,
    expectedHz: Double?,
    flagged: List<Boolean> = emptyList(),
    /** Highest rate of each sample of [history], drawn thin where above it, 0 of none. */
    peaks: List<Float> = emptyList(),
    /** Capture of each sample of [history], of [CaptureFlags] bits, drawn as bands at the bottom. */
    capture: List<Int> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val cameraColor = CAMERA_COLOR
    val microphoneColor = MICROPHONE_COLOR
    val peak = MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
    val shade = MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
    val received = MaterialTheme.colorScheme.primary
    val requested = MaterialTheme.colorScheme.tertiary
    val expected = MaterialTheme.colorScheme.outline
    val grid = MaterialTheme.colorScheme.outlineVariant

    val top = (listOfNotNull(history.maxOrNull()?.toDouble(), peaks.maxOrNull()?.toDouble(), requestedHz, expectedHz).maxOrNull() ?: 1.0)
        .coerceAtLeast(1.0) * 1.15

    Box(modifier.fillMaxWidth().height(140.dp)) {
        Canvas(Modifier.matchParentSize().padding(vertical = 4.dp)) {
            fun y(hz: Double) = (size.height * (1 - hz / top)).toFloat()
            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))

            // The newest sample at the right edge, a minute of samples across the width
            val step = size.width / (SessionState.HISTORY_SIZE - 1)
            val flagsX0 = size.width - (flagged.size - 1) * step
            flagged.forEachIndexed { i, flag ->
                if (flag) {
                    drawRect(shade, Offset(flagsX0 + i * step - step / 2, 0f), Size(step, size.height))
                }
            }

            // Camera above microphone, as bands along the bottom
            val band = 4.dp.toPx()
            val captureX0 = size.width - (capture.size - 1) * step
            capture.forEachIndexed { i, bits ->
                val x = captureX0 + i * step - step / 2
                if (bits and CaptureFlags.CAMERA != 0) {
                    drawRect(cameraColor, Offset(x, size.height - 2 * band), Size(step + 0.5f, band))
                }
                if (bits and CaptureFlags.MICROPHONE != 0) {
                    drawRect(microphoneColor, Offset(x, size.height - band), Size(step + 0.5f, band))
                }
            }

            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            expectedHz?.takeIf { it != requestedHz }?.let {
                drawLine(expected, Offset(0f, y(it)), Offset(size.width, y(it)), 1.5.dp.toPx(), pathEffect = dash)
            }
            requestedHz?.let {
                drawLine(requested, Offset(0f, y(it)), Offset(size.width, y(it)), 2.dp.toPx(), pathEffect = dash)
            }

            if (history.size >= 2) {
                val x0 = size.width - (history.size - 1) * step
                val path = Path()
                history.forEachIndexed { i, hz ->
                    val point = Offset(x0 + i * step, y(hz.toDouble()))
                    if (i == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                }
                drawPath(path, received, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

                // Peaks above the average, as of a burst shorter than the window
                val peaksX0 = size.width - (peaks.size - 1) * step
                peaks.forEachIndexed { i, hz ->
                    val average = history.getOrNull(i - peaks.size + history.size) ?: return@forEachIndexed
                    if (hz > average * 1.1f) {
                        val x = peaksX0 + i * step
                        drawLine(peak, Offset(x, y(average.toDouble())), Offset(x, y(hz.toDouble())), 1.5.dp.toPx())
                    }
                }
            }
        }
        Text(
            "%.0f Hz".format(Locale.ROOT, top),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.TopStart),
        )
        Text(
            "60 s",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 6.dp),
        )
    }
}

/** Colors of capture, of the chart's bands and their legend. */
val CAMERA_COLOR = Color(0xFFFF9800)
val MICROPHONE_COLOR = Color(0xFF9C27B0)
