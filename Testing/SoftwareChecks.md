> Historical bench notes for the earlier firmware. For the current three-sensor wiring and test procedure, use [Live demo](JudgesDemo.md).

# Software checks

From the package root run:

```sh
sh Testing/HostSim/run.sh
```

This builds the actual portable estimator and sensor manager against simulated Wire and Preferences. It runs posture, acquisition availability, calibration, optional feedback and ADS1115 checks, then writes frames to `${TMPDIR:-/tmp}/posture-hostsim/frames.txt`. The optional ADC test adds a fake ADS1115 that can appear or go offline. No bench wiring is required.

For the explicit firmware-to-Kotlin check, using a Kotlin 2 compiler:

```sh
kotlinc AndroidApp/app/src/main/java/org/posturewearable/app/Protocol.kt AndroidApp/app/src/main/java/org/posturewearable/app/domain/PostureGeometry.kt Testing/HostSim/CrossCheck.kt -include-runtime -d cross-check.jar
java -jar cross-check.jar "${TMPDIR:-/tmp}/posture-hostsim/frames.txt"
```

In AndroidApp run the Gradle wrapper with `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleRelease`. On Windows, run the shell simulation with a Windows-native Unix-style shell and C++ compiler such as Git Bash plus a compatible C++ toolchain, or WSL. Build size, software simulation and physical checks appear in the verification report.

