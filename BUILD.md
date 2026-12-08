# Posture Wearable

A rigid PLA half-collar carries an ESP32-S3 and a neck-mounted MPU6050. Two more MPU6050 modules sit along the back. The Android app shows how the three segments move and can flag sustained forward flexion relative to the wearer's own calibration.

## Prototype status

This repository contains the three-sensor development version. Kotlin host checks passed for signed tilt, gravity projection, activity decoding and weight commands. The complete Android build is unverified because Gradle 8.9 could not download in the build environment. Windows also failed to start the installed Xtensa compiler. This release contains source only. BLE pairing, on-body accuracy, activity counts and print slicing still require end-to-end testing on the target equipment.

## Hardware and wiring

Use an ESP32-S3 ET11166, three headerless GY-521 modules, four-conductor ribbon and the medium PLA kit. Disconnect USB before wiring. Use a common ground and 3.3 V-compatible power and signals for the pictured modules.

| Position | SDA | SCL | AD0 connection | I²C address |
| --- | --- | --- | --- | --- |
| Neck | GPIO8 | GPIO9 | GND | 0x68 |
| Middle back | GPIO17 | GPIO18 | GND | 0x68 |
| Lower back | GPIO17 | GPIO18 | 3.3 V | 0x69 |

The open 0x69 address on GPIO8/9 is reserved for a future fourth sensor. The firmware currently samples three. Secure the lower cases to the garment so they follow the wearer. Default chip-centre positions are 0, 150 and 250 mm down from the neck reference.

## Build and run

1. Open `PostureWearable/PostureWearable.ino` in Arduino IDE. Select ESP32S3 Dev Module with the Espressif Arduino ESP32 core (development target 3.3.12). Verify the sketch before uploading.
2. Open `AndroidApp/` as a project in Android Studio with JDK 17 and Android SDK 35. From that directory run `gradlew.bat testDebugUnitTest assembleDebug` on Windows. Install the resulting debug APK on the test phone.
3. Connect through the app and verify three live sensors in Device. Move each module separately before wearing it to confirm neck, middle and lower ordering.
4. Secure all three modules. In Train, capture upright neutral, then capture a forward bend in the same profile. In the 3D view check that a forward bow moves the figure forward and a side lean moves it sideways. Recalibrate after moving a board.
5. Enter measured sensor positions in the demo view. These scale the drawn spine. Angle thresholds, dwell time and detection weights govern alerts independently.

## Detection and evaluation

The firmware combines neck-to-middle flexion, middle-to-lower flexion and personal forward-bend magnitude. It gates alerts on sensor validity, calibration, movement and sustained duration. Activity counters estimate steps, fast-cadence bouts, active time and bend-and-return events since boot. A fast-cadence bout is a proxy for running. The head and limbs in the figure are illustrative.

For a repeatable bench trial, record neutral sitting, a sustained slouch, a hip bend, 30 manually counted steps, and a disconnected lower sensor. Record expected and observed events, false alerts, missed events, firmware revision, mounting distances and alert settings. Keep identifiable wearer recordings outside the repository.

## Files

- `PostureWearable/` contains the firmware, board pin map and BLE protocol.
- `AndroidApp/` contains the phone client and Gradle wrapper.
- `Hardware/` contains both medium print projects, individual STLs and Fusion-compatible STEP solids. Follow `Hardware/PRINT.txt` and inspect the sliced preview before printing.
- `Checks.kt` contains three-sensor Kotlin regression checks. `Testing/` holds inherited demo fixtures and bench procedures. Some inherited fixtures describe the earlier four-slot design.
