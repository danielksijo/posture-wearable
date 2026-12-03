# posture-wearable
Posture Wearable
If I lean forward to pick up a pen, should my posture alarm go off? That question is why I put three sensors on this prototype. A sensor at my neck sees a tilt in both a slouch and a reach. With two more points along my back, I can look at how much the upper and lower parts move together.

Building the collar
The first version was blue paper, tape and an ESP32 held against the back of my shirt. Trying it on helped me decide where the case should sit and which way the USB cable should come out. The printed version uses a thin PLA half-collar with an open front. The case hangs from a small pivot at the nape, with the USB ports facing sideways so I can plug it in while working on the firmware.

The neck sensor sits just above the ESP32-S3. A four-wire ribbon runs down the shirt to the middle sensor, about 15 cm below the first, and then another 10 cm to the lowest sensor. The lower cases need to be attached to the garment. A loose sensor will happily measure the swing of its own cable.
What the phone shows
I start by recording two poses in the Android app: standing upright and bending forward. That second pose tells the software which direction is forward for each board. This matters because turning a board 90° in its case can otherwise make a forward bend look like a sideways lean.

The app draws a figure using the three measured back angles. The head and arms give the figure a readable outline. For slouch detection, the firmware compares neck-to-middle bend, middle-to-lower bend and the wearer's calibrated forward bend. The weights and the time before an alert can be adjusted.
Try the demo
1. Connect the wearable and move each sensor separately. Check that the neck, middle and lower readings respond in that order.
2. Fasten the sensors, capture the two calibration poses and switch to the side view.
3. Round the upper back and hold it. Then return upright and bend at the hips to pick up a pen. Watch which segments move together and record whether either movement triggers an alert.
[Wiring and build instructions](BUILD.md) · [Demo checklist](Testing/JudgesDemo.md) · [Print files and CAD](/3D MODEL_FUSION 360_POSTURE _WEARABLE.step) · [ESP32 firmware](PostureWearable/) · [Android app](AndroidApp/)
Current status
I've printed and worn the collar, and the earlier app connected to the prototype over Bluetooth. The orientation and packet checks passed for this three-sensor revision. The full Android and firmware builds still need verification. My next test is to count missed slouches and false alerts during ordinary movements, starting with the pen test above.
