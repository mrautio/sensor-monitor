package io.github.mrautio.sensormonitor

import android.hardware.Sensor
import android.hardware.SensorManager

/** What the UI shows of a sensor, and what identifies it between the activity and the service. */
data class SensorInfo(
    val type: Int,
    val stringType: String,
    val name: String,
    val vendor: String,
    val version: Int,
    val minDelayUs: Int,
    val maxDelayUs: Int,
    val reportingMode: Int,
    val isWakeUp: Boolean,
    val fifoMaxEventCount: Int,
    val resolution: Float,
    val maximumRange: Float,
    val powerMa: Float,
) {
    /** Short type name, e.g. accelerometer of android.sensor.accelerometer. */
    val shortType: String get() = stringType.substringAfterLast('.').ifEmpty { "type $type" }

    val reportingModeName: String
        get() = when (reportingMode) {
            Sensor.REPORTING_MODE_CONTINUOUS -> "continuous"
            Sensor.REPORTING_MODE_ON_CHANGE -> "on change"
            Sensor.REPORTING_MODE_ONE_SHOT -> "one shot"
            Sensor.REPORTING_MODE_SPECIAL_TRIGGER -> "special trigger"
            else -> "mode $reportingMode"
        }

    /** True of the sensor, matched by what is stable of it within a boot. */
    fun matches(sensor: Sensor) =
        sensor.type == type && sensor.name == name && sensor.vendor == vendor && sensor.version == version

    companion object {
        fun of(sensor: Sensor) = SensorInfo(
            type = sensor.type,
            stringType = sensor.stringType.orEmpty(),
            name = sensor.name,
            vendor = sensor.vendor,
            version = sensor.version,
            minDelayUs = sensor.minDelay,
            maxDelayUs = sensor.maxDelay,
            reportingMode = sensor.reportingMode,
            isWakeUp = sensor.isWakeUpSensor,
            fifoMaxEventCount = sensor.fifoMaxEventCount,
            resolution = sensor.resolution,
            maximumRange = sensor.maximumRange,
            powerMa = sensor.power,
        )

        /**
         * The sensors a listener can be registered to: one-shot sensors, such as significant motion, take a
         * TriggerEventListener instead.
         */
        fun listenable(sensorManager: SensorManager): List<Sensor> =
            sensorManager.getSensorList(Sensor.TYPE_ALL)
                .filter { it.reportingMode != Sensor.REPORTING_MODE_ONE_SHOT }
                .sortedWith(compareBy({ it.type }, { it.name }))
    }
}
