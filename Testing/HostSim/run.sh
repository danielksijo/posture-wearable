#!/bin/sh
# Host-side checks for the real firmware sources, using fake Arduino/Wire/Preferences and a
# simulated MPU6050. Run from the project root:  sh Testing/HostSim/run.sh
set -e
FW=Firmware/PostureWearable; HS=Testing/HostSim; OUT=${TMPDIR:-/tmp}/posture-hostsim; mkdir -p "$OUT"
echo "== filter, classifier, packet fixtures =="
g++ -std=c++17 -Wall -Wextra -Werror -I $FW Testing/firmware_core.cpp -o "$OUT/core"
"$OUT/core" Testing/vectors.txt && echo "pass"
echo "== Wearable.cpp + Mpu6050.cpp against a simulated sensor (two buses, 4 slots) =="
g++ -std=c++17 -O1 -Wall -Wextra -Werror -DPW_SDA1=25 -DPW_SCL1=26 -I $HS/stubs -I $FW \
    $HS/sim_test.cpp $FW/Wearable.cpp $FW/Mpu6050.cpp $FW/Expansion.cpp -o "$OUT/sim"
"$OUT/sim"
echo "== optional alert output =="
g++ -std=c++17 -Wall -Wextra -Werror -DPW_ALERT_PIN=5 -I $HS/stubs -I $FW $HS/fb_test.cpp -o "$OUT/fb"
"$OUT/fb"
echo "== optional ADC and battery =="
g++ -std=c++17 -Wall -Wextra -Werror -DPW_FLEX_MASK=7 -DPW_BATTERY_CHANNEL=3 -I $HS/stubs -I $FW \
    $HS/analog_test.cpp $FW/Expansion.cpp -o "$OUT/analog"
"$OUT/analog"
echo "== firmware frames -> frames.txt (decode them with CrossCheck.kt, see SoftwareChecks.md) =="
g++ -std=c++17 -DPW_SDA1=25 -DPW_SCL1=26 -I $HS/stubs -I $FW $HS/dump_frames.cpp $FW/Wearable.cpp $FW/Mpu6050.cpp $FW/Expansion.cpp -o "$OUT/dump"
"$OUT/dump" > "$OUT/frames.txt" && echo "wrote $OUT/frames.txt"
