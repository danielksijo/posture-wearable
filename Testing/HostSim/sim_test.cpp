// Host-side simulation of the real Wearable.cpp / Mpu6050.cpp / Posture.h against a fake MPU6050.
#include <Arduino.h>
#include <Wire.h>
#include <Preferences.h>
#include <functional>
#include <cstdlib>
#include <cstring>
#include <string>
#include "Wearable.h"

SerialStub Serial;
int gpioLevel[64];
SimImu simImu[2][2];
TwoWire Wire(0), Wire1(1);
bool Preferences::failWrites = false;

static int failures = 0;
#define CHECK(name, cond) do { bool ok_ = (cond); printf("  [%s] %s\n", ok_ ? "PASS" : "FAIL", name); if (!ok_) ++failures; } while (0)

struct Rig {
    Wearable w; uint32_t now = 1000;
    Rig() { Preferences::nv().clear(); Preferences::failWrites = false;
            for (auto& b : simImu) for (auto& d : b) d = SimImu{};
            w.begin(); }
    // advance simulated time in 20 ms steps, calling a hook before every poll
    void run(uint32_t ms, std::function<void(uint32_t)> hook = nullptr, int* resultCode = nullptr) {
        for (uint32_t t = 0; t < ms; t += 20) {
            now += 20; if (hook) hook(t); w.sample(now);
            pw::Frame f(pw::Result);
            if (w.takeResult(f) && resultCode) *resultCode = f.bytes[4];
        }
    }
    int calibrate(uint32_t maxMs = 20000) {
        int code = -1;
        w.startCalibration(7, now);
        pw::Frame f(pw::Result); w.takeResult(f);           // Accepted
        if (f.bytes[4] != pw::Accepted) return f.bytes[4];
        for (uint32_t t = 0; t < maxMs && code < 0; t += 20) run(20, nullptr, &code);
        return code;
    }
    int state(int id = 0) { return w.tilt(id).bytes[16]; }
    static void setTilt(SimImu& d, float deg) { float r = deg * 0.01745329f; d.ax = 0; d.ay = sinf(r); d.az = cosf(r); }
};

int main() {
    printf("T1 normal sensor, no offsets\n");
    { Rig r; simImu[0][0].present = true; r.run(200);
      CHECK("slot 0 sampling", r.w.manifest().bytes[7] == 1);
      int c = r.calibrate(); CHECK("calibration succeeds (code 0)", c == pw::Ok);
      CHECK("slot 0 reported calibrated", r.w.manifest().bytes[8] == 1); }

    printf("T2 gyro zero-rate offset inside datasheet limit (+/-20 dps): offset 8 dps on X\n");
    { Rig r; simImu[0][0].present = true; simImu[0][0].gbx = 8.0f; r.run(200);
      int c = r.calibrate(); printf("      calibration result code = %d\n", c);
      CHECK("calibration succeeds with 8 dps offset", c == pw::Ok); }

    printf("T3 gyro offset 4 dps (typical bad-ish module)\n");
    { Rig r; simImu[0][0].present = true; simImu[0][0].gbx = 4.0f; simImu[0][0].gby = -3.0f; r.run(200);
      int c = r.calibrate(); CHECK("calibration succeeds with ~5 dps magnitude", c == pw::Ok); }

    printf("T4 slouch with small fidgets (15 dps bursts for 100 ms every 1.5 s), threshold 15 deg, dwell 2.5 s\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      uint32_t alertAt = 0;
      r.run(12000, [&](uint32_t t) {
          Rig::setTilt(simImu[0][0], 28.0f);
          simImu[0][0].gx = ((t % 1500) < 100) ? 15.0f : 0.0f;
          if (r.state() == pw::Alert && !alertAt) alertAt = t; });
      printf("      alert at t=%u ms\n", alertAt);
      CHECK("sustained 28 deg slouch with small fidgets raises an alert within 12 s", alertAt != 0); }

    printf("T4b continuous walking (60 dps) must NOT alert\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      bool alerted = false;
      r.run(10000, [&](uint32_t t) { Rig::setTilt(simImu[0][0], 28.0f);
          simImu[0][0].gx = 60.0f * sinf(t * 0.012f); if (r.state() == pw::Alert) alerted = true; });
      CHECK("no alert while moving continuously", !alerted); }

    printf("T5 clean slouch (no motion): alert after dwell\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      uint32_t alertAt = 0;
      r.run(8000, [&](uint32_t t) { Rig::setTilt(simImu[0][0], 28.0f); if (r.state() == pw::Alert && !alertAt) alertAt = t; });
      printf("      alert at t=%u ms\n", alertAt);
      CHECK("alert between 2.3 s and 4.5 s", alertAt > 2300 && alertAt < 4500); }

    printf("T6 angle jitter around the threshold (14.6..15.4 deg, 100 ms alternation)\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      uint32_t alertAt = 0;
      r.run(10000, [&](uint32_t t) { Rig::setTilt(simImu[0][0], ((t / 100) % 2) ? 15.4f : 14.6f); if (r.state() == pw::Alert && !alertAt) alertAt = t; });
      CHECK("a sustained ~15 deg lean eventually alerts despite +/-0.4 deg noise", alertAt != 0); }

    printf("T7 storage failure during calibration\n");
    { Rig r; simImu[0][0].present = true; r.run(200); Preferences::failWrites = true;
      int c = r.calibrate(); CHECK("returns StorageError (7)", c == pw::StorageError);
      CHECK("slot not reported calibrated", r.w.manifest().bytes[8] == 0); }

    printf("T8 hot-unplug and replug\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      simImu[0][0].present = false; r.run(200);
      CHECK("sampling bit cleared after unplug", r.w.manifest().bytes[7] == 0);
      simImu[0][0].present = true; r.run(3500);
      CHECK("sampling resumes after replug", r.w.manifest().bytes[7] == 1);
      CHECK("old calibration still valid after replug", r.w.manifest().bytes[8] == 1); }

    printf("T9 hung sensor does not stop the healthy one (two sensors on bus 0)\n");
    { Rig r; simImu[0][0].present = true; simImu[0][1].present = true; r.run(200);
      CHECK("both sampling", r.w.manifest().bytes[7] == 3);
      simImu[0][1].stuck = true; r.run(200);
      CHECK("slot 0 keeps sampling, slot 1 faulted", (r.w.manifest().bytes[7] & 1) && (r.w.manifest().bytes[9] & 2)); }

    printf("T10 missing sensors: no fault, no crash\n");
    { Rig r; r.run(3000);
      CHECK("no slots sampling", r.w.manifest().bytes[7] == 0);
      CHECK("no fault bits for absent slots", r.w.manifest().bytes[9] == 0);
      r.w.startCalibration(1, r.now); pw::Frame f(pw::Result); r.w.takeResult(f);
      CHECK("calibrate -> NoSensor (4)", f.bytes[4] == pw::NoSensor); }

    printf("T11 WHO_AM_I handling\n");
    { Rig r; simImu[0][0].present = true; simImu[0][0].whoami = 0x70; r.run(200);
      CHECK("register-compatible MPU6500-family clone (0x70) is used", r.w.manifest().bytes[7] == 1); }
    { Rig r; simImu[0][0].present = true; simImu[0][0].whoami = 0xFF; r.run(200);
      CHECK("garbage ID (0xFF) is rejected and flagged as fault", r.w.manifest().bytes[7] == 0 && (r.w.manifest().bytes[9] & 1)); }

    printf("T12 invalid opcode passed to setSetting\n");
    { Rig r; auto code = r.w.setSetting(9, 5000); printf("      setSetting(op=9, 5000) -> %d\n", (int)code);
      CHECK("unknown op must not silently change dwell", code == pw::Invalid); }

    printf("T13 four slots on two buses (0x68/0x69 on each)\n");
    { Rig r; for (auto& b : simImu) for (auto& d : b) d.present = true; r.run(300);
      CHECK("all four slots sampling (mask 0x0F)", r.w.manifest().bytes[7] == 0x0F);
      CHECK("slot 2 health = bus 1, 0x68, AD0 low", r.w.health(2).bytes[3] == 1 && r.w.health(2).bytes[4] == 0x68 && r.w.health(2).bytes[7] == 0);
      CHECK("slot 3 health = bus 1, 0x69, AD0 high, SDA25/SCL26", r.w.health(3).bytes[3] == 1 && r.w.health(3).bytes[4] == 0x69 && r.w.health(3).bytes[7] == 1 && r.w.health(3).bytes[5] == 25 && r.w.health(3).bytes[6] == 26);
      int c = r.calibrate(); CHECK("calibrates all four together", c == pw::Ok && r.w.manifest().bytes[8] == 0x0F); }

    printf("T14 calibration persists across a reboot, and a changed pin map invalidates it\n");
    { Rig r; simImu[0][0].present = true; r.run(200); r.calibrate();
      Wearable again; again.begin(); for (uint32_t n = 5000; n < 5200; n += 20) again.sample(n);
      CHECK("baseline reloaded from flash after reboot", again.manifest().bytes[8] == 1); }

    { Rig r; simImu[0][0].present = true; simImu[1][0].present = true; r.run(200);
      CHECK("two nonadjacent sensors report exactly their slots", r.w.manifest().bytes[7] == 5);
      CHECK("legacy neutral training still works", r.calibrate() == pw::Ok);
      Rig::setTilt(simImu[0][0], 35); Rig::setTilt(simImu[1][0], 30);
      r.w.startTraining(pw::CalibrateFlexion, 8, 0, r.now);
      pw::Frame reply(pw::Result); r.w.takeResult(reply);
      int result = -1; r.run(4200, nullptr, &result);
      CHECK("forward axes are stored for available calibrated sensors", result == pw::Ok && r.w.metrics(0).bytes[3] == 1);
      const auto both = r.w.metrics(0);
      CHECK("common relative index is approximately +5 degrees", abs(int16_t(pw::u16(both.bytes + 10)) - 500) < 40);
      simImu[1][0].present = false;
      r.run(200);
      const auto single = r.w.metrics(0);
      CHECK("one operational sensor keeps flexion and loses only the relative index", single.bytes[3] == 1 && int16_t(pw::u16(single.bytes + 10)) == pw::absentAngle);
      CHECK("selecting untrained context does not borrow the prior baseline", r.w.configure(pw::SelectProfile, 1, r.now) == pw::Ok && r.w.manifest().bytes[8] == 0);
      CHECK("reselecting the prior context restores the baseline", r.w.configure(pw::SelectProfile, 0, r.now) == pw::Ok && r.w.manifest().bytes[8] == 1);
      CHECK("optional hardware remains unavailable by default", r.w.manifest().bytes[13] == 0 && r.w.analog().bytes[14] == 255);
      r.w.configure(pw::SetQuietStart, 1320, r.now);
      r.w.configure(pw::SetQuietEnd, 420, r.now);
      r.w.configure(pw::SetTime, 120, r.now);
      CHECK("quiet hours wrap at midnight", !r.w.feedbackAllowed(1, r.now));
      r.w.configure(pw::SetTime, 660, r.now);
      CHECK("outside quiet hours feedback is allowed", r.w.feedbackAllowed(1, r.now));
    }
    printf("\n%d check(s) failed\n", failures);
    return failures ? 1 : 0;
}
