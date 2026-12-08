> Historical bench notes for the earlier firmware. For the current three-sensor wiring and test procedure, use [Live demo](JudgesDemo.md).

# Bench procedure

Power down for every wiring change. Start with just one 0x68 MPU6050. Confirm the ESP32 module label, carrier GPIOs, breakout input voltage, 3.3 V I²C pull-ups and common ground.

| Step | Check |
| --- | --- |
| First boot | At 115200, `s` shows the correct mask. One slot samples. Disabled optional features show unavailable. |
| Pair | Start the Android scan within 120 seconds of an unbonded boot. Accept system pairing. Confirm encrypted reading and that a second phone cannot control the device. Repeat with the phone's private address rotation after a reboot. |
| Reconnect | Close the activity or turn the screen off. Confirm recorded minutes, Bluetooth recovery and the user Disconnect command. Check notification and policy behavior on the target Android versions. |
| Train | Capture steady neutral, then a gentle forward bow. Inspect signed flexion and lateral tilt for the actual mount. Hold too-small or moving poses and confirm the expected rejection/timeout. Pool no untrained slots into the index. |
| Posture | Try brief fidgets, walking, sustained tilt and return to acceptable posture. Check dwell, quiet hours, muted and snoozed output. |
| Persistence | Reboot. Confirm the active profile and training survived. Switch profiles and verify each carries its own references. |
| Expand | Add IMU 2 at bus 0/0x69, IMU 3 at bus 1/0x68 and IMU 4 at bus 1/0x69, one powered-off change at a time. Validate same-cycle orientation, no duplicate addresses per bus, and appropriate missing-slot behavior. |
| Recovery | Use a suitable bench fault fixture for stuck-low SDA. Observe nine bounded recovery pulses and health counters. Confirm the other bus remains functional. |
| Analog | Install and validate one actual ADS1115. Verify channel mV against a meter. Add the divider after checking ADC maximum voltage. Confirm absent/disabled channels remain missing. |
| Wi-Fi | Using the optional build, start the bench AP through USB serial. Check the read-only JSON and five-minute timeout. Verify Wi-Fi coexistence, timing and battery draw on the target board. |
| Export | Enable simulation and check the banner, agree that it contributes no history, exit it, and open local CSV/JSON exports. |

[Wiring](../Hardware/Wiring.md) · [Optional circuits](../Hardware/Expansion.md) · [Build setup](../Documentation/Build.md)

