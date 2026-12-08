# Posture Wearable

A wearable posture tracker for students and IT employees who spend long hours at a desk. I built it for a familiar moment: you look up from a laptop after an hour and realise you have been leaning forward, but you have no idea for how long. The collar follows movement at three points along the back. The Android app shows when you drift away from your usual posture, how long it lasts, and how your day adds up.

## The prototype in use

| Worn at the desk | Side view |
| --- | --- |
| <img src="docs/media/collar.webp" width="290" alt="Rear view of the neck collar and sensors on the shirt"> | <img src="docs/media/worn.webp" width="290" alt="Side view showing how the USB-powered collar sits at the nape"> |

The open collar carries the electronics at the base of the neck. The ribbon follows the shirt down the back. Comparing tilt at three points lets us see where a sustained lean starts during a study session.

## What the wearer sees

| Live posture | Weekly insights |
| --- | --- |
| <img src="docs/media/live.webp" width="270" alt="Android live 3D figure with one IMU connected"> | <img src="docs/media/insights.webp" width="270" alt="Weekly posture summary recorded on the phone"> |
| This capture shows a one-sensor session. The wearer can rotate the figure to inspect the tilt from the side. | The app groups recorded time into acceptable, tilted and moving periods. The chart lets the wearer compare days. |

[Android APK](posture-wearable-three-imu.apk) · [App source](AndroidApp/) · [Collar assembly](Hardware/Assembly.png)

## A study or work session with the tracker

Before sitting down, I put on the collar, secure the two lower sensors and connect the app. I record my comfortable upright position and a forward bend. During the session I can glance at the side view to see where my back has tilted. When forward flexion persists beyond the configured delay, the tracker can flag it.

Afterwards I care more about minutes than individual reminders. Like the activity goal on a smartwatch, the app lets me pick a daily target and see whether I keep coming back to it.

| In the app | What it means |
| --- | --- |
| Daily goal | Minutes the tracker classifies as acceptable relative to my calibration. The default is 30 minutes, adjustable from 5 to 240. |
| Current streak | Consecutive days meeting the target. Yesterday’s streak still shows while I’m working towards today’s goal. |
| Weekly progress | How many of the last seven days reached the target, plus a milestone for the first goal day in the displayed history. |

The goal is a personal tracking preference. The prototype measures the orientation of the three boards; it cannot establish which posture is healthy for a particular wearer.

## Building the collar

The first version was blue paper, tape and an ESP32 held against the back of my shirt. Trying it on helped me decide where the case should sit and which way the USB cable should come out. The printed version uses a thin PLA half-collar with an open front. The case hangs from a small pivot at the nape, with the USB ports facing sideways so I can plug it in while working on the firmware.

The neck sensor sits just above the ESP32-S3. A four-wire ribbon runs down the shirt to the middle sensor, about 15 cm below the first, and then another 10 cm to the lowest sensor. The lower cases need to be attached to the garment. A loose sensor will happily measure the swing of its own cable.

## What the phone shows

I start by recording two poses in the Android app: standing upright and bending forward. That second pose tells the software which direction is forward for each board. This matters because turning a board 90° in its case can otherwise make a forward bend look like a sideways lean.

The app draws a figure using the three measured back angles. The head and arms give the figure a readable outline. For slouch detection, the firmware compares neck-to-middle bend, middle-to-lower bend and the wearer's calibrated forward bend. The weights and the time before an alert can be adjusted.

## Build this version

The prototype runs from USB. The parts I used are an ESP32-S3 N16R8 development board (ET11166), three GY-521/MPU6050 modules with the headers removed, four-conductor ribbon cable and the medium PLA print set. The pivot pin is a 25.5 mm piece of ordinary 1.75 mm filament. [Board listing](https://www.etstore.in/products/d11166) · [Print quantities](Hardware/PRINT.txt)

| Sensor | Distance down the back | SDA / SCL | AD0 |
| --- | --- | --- | --- |
| Neck | Reference point | GPIO8 / GPIO9 | GND (0x68) |
| Middle | 15 cm from neck | GPIO17 / GPIO18 | GND (0x68) |
| Lower | 25 cm from neck | GPIO17 / GPIO18 | 3.3 V (0x69) |

Both lower boards share power, ground, SDA and SCL on the same ribbon. Tie AD0 locally at each board so the ESP32 can tell them apart. The neck board has its own bus. Measure the actual spacing between sensor centres after fitting the cases. Entering those positions changes the proportions of the figure. Alert sensitivity has its own settings.

Open the two numbered print projects separately in Bambu Studio. For the electronics, start with the Arduino sketch and then open the Android project in Android Studio. The build guide gives the board selection, SDK version and Windows build command. [Print projects](Hardware/) · [Build guide](BUILD.md)

## What I would show at a judging table

Start with the collar on the table. Move each sensor once so the audience can see which part of the figure it controls. Put it on, calibrate, then sit as you would at a laptop. Gradually round the upper back and hold past the reminder delay. Return upright and show how the live view responds. Finish on **Goals**: the daily minutes, weekly count and streak explain why someone might wear it again tomorrow.

[Build and wiring](BUILD.md) · [Demo checklist](Testing/JudgesDemo.md) · [ESP32 firmware](PostureWearable/) · [Android app](AndroidApp/)

## Where the prototype stands

I’ve printed and worn the collar, and the earlier app connected to the wearable over Bluetooth. The three-sensor revision has recorded software checks for tilt direction and packet handling. The complete app and firmware build still needs verification. The next on-body test is a desk session with timed periods of upright sitting, sustained forward leaning and ordinary movement. Comparing those notes with the app history will show how often reminders arrive early, late or during a movement that should pass.

## How a company could use it

An IT company could rent a batch of trackers for employees who want to try one during their usual workday. Each person would fit a collar, calibrate it and use the app on their own phone to review their posture and set a daily goal. A student could use the same tracker during lectures or revision.

For a first workplace pilot, we would lend units to volunteers for two weeks and ask about fit, useful reminders and how often they chose to wear it. The company could use anonymous feedback to decide whether to rent more units. Bulk rental is a proposed business model. Pricing, cleaning between users and support costs still need testing.
## From prototype to everyday wearable

| Next version | How we would decide it is ready |
| --- | --- |
| A smaller PCB, rechargeable battery and removable, washable fabric sensor strip | Measure weight and runtime, then check whether the sensors stay aligned through a full study session. |
| A quiet vibration reminder with a snooze control | Compare reminders with a wearer's session notes and count unwanted alerts per hour, including ordinary reaches and breaks. |
| A repeatable fit and calibration guide | Have first-time users fit the device independently and repeat the same movements after removing and refitting it. |
| A student and desk-worker pilot | Track comfort, charging frequency and repeat use across several days. Use those observations and actual assembly costs to set the next design targets. |