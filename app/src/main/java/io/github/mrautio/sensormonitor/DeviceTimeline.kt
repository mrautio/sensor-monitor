package io.github.mrautio.sensormonitor

/**
 * A value over time, of the wall clock in milliseconds, as changes, keeping those of the last [retentionMillis].
 * Changes are appended in order; one older than the last is taken as of the last, as a late one.
 */
class Timeline<T>(private var initial: T, private val retentionMillis: Long = DEFAULT_RETENTION_MILLIS) {
    private val changes = ArrayDeque<Pair<Long, T>>()

    val current: T get() = changes.lastOrNull()?.second ?: initial

    fun set(timeMillis: Long, value: T) {
        if (value == current) return
        val time = maxOf(timeMillis, changes.lastOrNull()?.first ?: Long.MIN_VALUE)
        changes.addLast(time to value)
        // The value before the first kept change becomes the initial one
        while (changes.size > 1 && changes[1].first < time - retentionMillis) initial = changes.removeFirst().second
    }

    fun at(timeMillis: Long): T = changes.lastOrNull { it.first <= timeMillis }?.second ?: initial

    /** Values of [startMillis] to [endMillis], the one at the start first. */
    fun during(startMillis: Long, endMillis: Long): List<T> =
        listOf(at(startMillis)) + changes.filter { it.first in (startMillis + 1)..endMillis }.map { it.second }

    companion object {
        const val DEFAULT_RETENTION_MILLIS = 3_600_000L
    }
}

/** Packages of apps of an activity on screen, and of a foreground service running. */
data class AppActivity(val foreground: Set<String> = emptySet(), val services: Set<String> = emptySet())

/** A foreground service of another app that runs, of its [component] class, since [sinceMillis]. */
data class RunningService(val packageName: String, val component: String, val sinceMillis: Long) {
    val shortComponent: String get() = component.substringAfterLast('.')
}

/** Other apps on screen and other apps' foreground services that run now, the latest started first. */
data class AppsNow(val foreground: List<String>, val services: List<RunningService>)

/** Camera and microphone capture, by any app. */
data class CaptureFlags(val camera: Boolean = false, val microphone: Boolean = false) {
    val bits: Int get() = (if (microphone) MICROPHONE else 0) or (if (camera) CAMERA else 0)

    companion object {
        const val MICROPHONE = 1
        const val CAMERA = 2
    }
}

/** What ran on the device during an episode of another listener, of which one is likely what used the sensor. */
data class EpisodeContext(
    /** Apps on screen when the episode started, and all that were during it; null without usage access. */
    val foregroundAtStart: List<String>?,
    val foreground: List<String>?,
    /** Apps of a foreground service during it, a background app's only way to sensors since Android 9. */
    val services: List<String>?,
    val camera: Boolean,
    val microphone: Boolean,
)

/**
 * Apps on screen and of foreground services over time, of app usage events, as UsageStatsManager tells them, and
 * camera and microphone capture over time, so that an episode of another listener tells what ran during it.
 *
 * Not thread safe: used on the sensor service's handler thread.
 */
class DeviceTimeline(private val ownPackage: String, retentionMillis: Long = Timeline.DEFAULT_RETENTION_MILLIS) {
    enum class AppEventType { RESUMED, PAUSED, SERVICE_START, SERVICE_STOP, DEVICE_START }

    /** An app usage event, of an activity or service [component] of [packageName]. */
    data class AppEvent(val timeMillis: Long, val packageName: String, val component: String, val type: AppEventType)

    private val apps = Timeline(AppActivity(), retentionMillis)
    private val capture = Timeline(CaptureFlags(), retentionMillis)
    private val resumed = mutableMapOf<String, MutableSet<String>>()
    private val services = mutableMapOf<String, MutableSet<String>>()
    private val serviceSince = mutableMapOf<Pair<String, String>, Long>()

    /** Time until which app events are known, null without usage access. */
    var appsKnownUntil: Long? = null
        private set

    /** Applies the events of [events], in time order, which are all there were until [untilMillis]. */
    fun applyAppEvents(events: List<AppEvent>, untilMillis: Long) {
        for (event in events) {
            when (event.type) {
                AppEventType.SERVICE_START -> serviceSince.putIfAbsent(event.packageName to event.component, event.timeMillis)
                AppEventType.SERVICE_STOP -> serviceSince.remove(event.packageName to event.component)
                else -> {}
            }
            val components = when (event.type) {
                AppEventType.RESUMED, AppEventType.PAUSED -> resumed
                AppEventType.SERVICE_START, AppEventType.SERVICE_STOP -> services
                AppEventType.DEVICE_START -> {
                    // Nothing runs of before a restart, of which no app logged a stop
                    resumed.clear()
                    services.clear()
                    serviceSince.clear()
                    apps.set(event.timeMillis, AppActivity())
                    continue
                }
            }
            val set = components.getOrPut(event.packageName) { mutableSetOf() }
            when (event.type) {
                AppEventType.RESUMED, AppEventType.SERVICE_START -> set += event.component
                AppEventType.PAUSED, AppEventType.SERVICE_STOP -> set -= event.component
            }
            if (set.isEmpty()) components -= event.packageName
            apps.set(event.timeMillis, AppActivity(resumed.keys.toSet(), services.keys.toSet()))
        }
        appsKnownUntil = untilMillis
    }

    fun setCapture(timeMillis: Long, flags: CaptureFlags) = capture.set(timeMillis, flags)

    /** Foreground services of other apps that run now, the latest started first. */
    fun runningServices(): List<RunningService> = serviceSince
        .filterKeys { (packageName, _) -> packageName != ownPackage }
        .map { (key, since) -> RunningService(key.first, key.second, since) }
        .sortedByDescending { it.sinceMillis }

    /** Other apps on screen now. */
    val foregroundNow: List<String> get() = (apps.current.foreground - ownPackage).sorted()

    val currentCapture: CaptureFlags get() = capture.current

    /** What ran from [startMillis] to [endMillis], this app's own services left out, as named [OWN]. */
    fun context(startMillis: Long, endMillis: Long): EpisodeContext {
        val known = appsKnownUntil != null
        val during = if (known) apps.during(startMillis, endMillis) else emptyList()
        fun List<String>.named() = map { if (it == ownPackage) OWN else it }
        val captures = capture.during(startMillis, endMillis)
        return EpisodeContext(
            foregroundAtStart = if (known) during.first().foreground.sorted().named() else null,
            foreground = if (known) during.flatMap { it.foreground }.distinct().sorted().named() else null,
            services = if (known) during.flatMap { it.services }.distinct().filter { it != ownPackage }.sorted() else null,
            camera = captures.any { it.camera },
            microphone = captures.any { it.microphone },
        )
    }

    /**
     * True when app events are known past [timeMillis], so that a context of an episode ended then is final; not
     * without usage access, which granted later tells the apps of the episodes of the last hour.
     */
    fun isFinal(timeMillis: Long) = appsKnownUntil.let { it != null && it >= timeMillis }

    companion object {
        const val OWN = "this app"

        /**
         * The service of [services] likely of a capture that started at [captureSinceMillis]: since Android 11 an
         * app captures in the background only of a foreground service, which it starts just before, so the one that
         * started last before the capture, within a few seconds of it. Null of none, or of an unknown start.
         */
        fun likelyService(services: List<RunningService>, captureSinceMillis: Long?): RunningService? {
            val since = captureSinceMillis ?: return null
            return services
                .filter { it.sinceMillis in (since - LIKELY_BEFORE_MILLIS)..(since + LIKELY_AFTER_MILLIS) }
                .minByOrNull { kotlin.math.abs(since - it.sinceMillis) }
        }

        private const val LIKELY_BEFORE_MILLIS = 15_000L
        private const val LIKELY_AFTER_MILLIS = 2_000L
    }
}
