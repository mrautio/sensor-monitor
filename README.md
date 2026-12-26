# Sensor Monitor

[![Build](https://github.com/mrautio/sensor-monitor/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/mrautio/sensor-monitor/actions/workflows/build.yml?query=branch%3Amain)

An Android app that measures the rate at which sensors deliver events, and uses it to detect when another app is listening to the same sensor.

A sensor runs at the fastest rate any listener requests, and the system may deliver that rate to every listener. Receiving events faster than a sensor delivers alone therefore suggests that someone else is using it. The method is based on [ARMOUR](https://doi.org/10.1145/3734477.3734704) (Long et al., WiSec 2025).

<img src="docs/screenshot.png" width="300" alt="Sensor Monitor listening to the accelerometer at 1 Hz and detecting another listener as the received rate jumps from 15 Hz to 100 Hz">

## Features

- Listen to several sensors at once, or to one sensor at custom rates
- Requested and received rate, jitter and a rate chart, also in the background and with the screen off
- Time, duration and peak rate of each use by another listener
- What ran at the time: apps on screen, foreground services, camera and microphone use
- Capture the microphone or cameras to see how other apps and sensors react; captured data is discarded

## Build

Requires JDK 17+ and the Android SDK (API 37). Runs on Android 10+.

```sh
./gradlew installADebug   # build and install instance A
./gradlew installDebug    # install both instances, A and B
./gradlew test            # unit tests
```

Instances A and B are the same app under different application IDs, so one can act as the "other app" when trying out detection.

## Usage

1. Add a sensor and choose a rate. Slow rates such as 1 Hz detect the most, as only faster listeners can be seen.
2. Tap **Start**, ideally while nothing else uses the sensor, so that the app learns its rate alone.
3. Optionally allow usage access to see which apps ran during each detection.

## Limitations

- Android does not tell which app uses a sensor. The apps shown are candidates, not proof.
- Listeners at the same or a slower rate than the monitor's cannot be detected.
- On-change sensors, such as light, have no steady rate, so detection is unreliable on them.

## References

- Long et al., "ARMOUR US: Android Runtime Zero-permission Sensor Usage Monitoring from User Space", WiSec 2025. [doi:10.1145/3734477.3734704](https://doi.org/10.1145/3734477.3734704)
- Owusu et al., "ACCessory: Password Inference Using Accelerometers on Smartphones", HotMobile 2012. [doi:10.1145/2162081.2162095](https://doi.org/10.1145/2162081.2162095)
- Xu et al., "TapLogger: Inferring User Inputs on Smartphone Touchscreens Using On-board Motion Sensors", WiSec 2012. [doi:10.1145/2185448.2185465](https://doi.org/10.1145/2185448.2185465)
- Miluzzo et al., "Tapprints: Your Finger Taps Have Fingerprints", MobiSys 2012. [doi:10.1145/2307636.2307666](https://doi.org/10.1145/2307636.2307666)
- Dey et al., "AccelPrint: Imperfections of Accelerometers Make Smartphones Trackable", NDSS 2014. [doi:10.14722/ndss.2014.23059](https://doi.org/10.14722/ndss.2014.23059)
- Michalevsky et al., "Gyrophone: Recognizing Speech from Gyroscope Signals", USENIX Security 2014. [USENIX](https://www.usenix.org/conference/usenixsecurity14/technical-sessions/presentation/michalevsky) (no DOI)
- Anand et al., "Spearphone: A Lightweight Speech Privacy Exploit via Accelerometer-Sensed Reverberations from Smartphone Loudspeakers", WiSec 2021. [doi:10.1145/3448300.3468499](https://doi.org/10.1145/3448300.3468499)

## License

[zlib](LICENSE)
