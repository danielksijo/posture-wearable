#include <Arduino.h>
#include <Wire.h>
#include <Preferences.h>
#include "Wearable.h"
SerialStub Serial; int gpioLevel[64]; SimImu simImu[2][2]; TwoWire Wire(0), Wire1(1); bool Preferences::failWrites = false;
static void dump(const char* label, const pw::Frame& f) { printf("%s ", label); for (size_t i = 0; i < pw::frameSize; ++i) printf("%02X", f.bytes[i]); printf("\n"); }
int main() {
    for (auto& b : simImu) for (auto& d : b) d.present = true;
    Wearable w; w.begin(); uint32_t now = 1000;
    auto run = [&](uint32_t ms) { for (uint32_t t = 0; t < ms; t += 20) { now += 20; w.sample(now); } };
    run(200);
    w.startCalibration(9, now); pw::Frame res(pw::Result); w.takeResult(res); dump("accepted", res);
    bool done = false; for (int i = 0; i < 1500 && !done; ++i) { run(20); done = w.takeResult(res); }
    dump("calfinal", res);
    // slot 1: tilt 28 deg about X (ay = sin, az = cos); slot 3: 40 deg the other way
    float a = 28 * 0.01745329f, b = -40 * 0.01745329f;
    simImu[0][1].ay = sinf(a); simImu[0][1].az = cosf(a);
    simImu[1][1].ay = sinf(b); simImu[1][1].az = cosf(b);
    run(6000);
    dump("manifest", w.manifest()); dump("settings", w.settings());
    dump("settings2", w.settings2()); dump("analog", w.analog()); dump("metrics0", w.metrics(0));
    for (uint8_t i = 0; i < 4; ++i) { char l[16]; snprintf(l, sizeof l, "tilt%u", i); dump(l, w.tilt(i)); }
    for (uint8_t i = 0; i < 4; ++i) { char l[16]; snprintf(l, sizeof l, "orientation%u", i); dump(l, w.orientation(i)); }
    for (uint8_t i = 0; i < 4; ++i) { char l[16]; snprintf(l, sizeof l, "raw%u", i); dump(l, w.raw(i)); }
    for (uint8_t i = 0; i < 4; ++i) { char l[16]; snprintf(l, sizeof l, "health%u", i); dump(l, w.health(i)); }

    Preferences::nv().clear();
    for (auto& bus : simImu) for (auto& sensor : bus) sensor = SimImu{};
    simImu[0][0].present = true;
    Wearable single;
    single.begin();
    for (uint32_t t = 20; t <= 200; t += 20) single.sample(t);
    dump("singlepreview", single.orientation(0));
    // The actual Android Train tab sends opcode 7 and the selected context.
    const uint8_t command[] = {pw::version, pw::CalibrateProfile, 21, 0, 0, 0, 0, 0};
    const auto cmd = pw::decodeCommand(command, sizeof command);
    if (!cmd.valid) return 1;
    single.startTraining(cmd.op, cmd.token, cmd.value, 200);
    if (!single.takeResult(res)) return 1;
    dump("singleaccepted", res);
    done = false;
    for (uint32_t t = 220; t <= 5000 && !done; t += 20) {
        single.sample(t);
        done = single.takeResult(res);
    }
    if (!done) return 1;
    dump("singlefinal", res);
    dump("singlecalibrated", single.orientation(0));
    dump("singlemissing", single.orientation(1));
}
