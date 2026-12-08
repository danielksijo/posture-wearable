#pragma once
#include <cstdint>
#include <cstddef>
#include <cmath>
// ---- simulated MPU6050 on two buses -------------------------------------------------
struct SimImu {
    bool present = false;
    bool stuck = false;            // simulates a hung device: every transaction fails
    float ax = 0, ay = 0, az = 1;  // true specific force in g (sensor frame)
    float gx = 0, gy = 0, gz = 0;  // true angular rate in dps
    float gbx = 0, gby = 0, gbz = 0; // zero-rate offset in dps
    float accelScale = 1.0f;       // sensitivity error
    uint8_t whoami = 0x68;
    bool awake = false;
};
extern SimImu simImu[2][2];        // [bus][addr-0x68]
struct SimAdc { bool present = false; uint16_t config = 0; int16_t counts[4]{}; };
inline SimAdc simAdc;
struct TwoWire {
    int bus = 0;
    uint8_t cur = 0, regPtr = 0; bool havePtr = false; uint8_t txBuf[4]; int txLen = 0;
    uint8_t rx[32]; int rxPos = 0, rxLen = 0;
    explicit TwoWire(int b) : bus(b) {}
    void setTimeOut(uint16_t) {}
    bool begin(int, int, uint32_t) { return true; }
    void beginTransmission(uint8_t a) { cur = a; txLen = 0; }
    size_t write(uint8_t v) { if (txLen < 4) txBuf[txLen++] = v; return 1; }
    SimImu* dev() { int i = cur - 0x68; return (i == 0 || i == 1) ? &simImu[bus][i] : nullptr; }
    uint8_t endTransmission(bool stop = true) {
        if (bus == 0 && cur == 0x48 && simAdc.present) {
            if (txLen) regPtr = txBuf[0];
            if (txLen == 3 && regPtr == 1) simAdc.config = (uint16_t(txBuf[1]) << 8) | txBuf[2];
            return 0;
        }
        SimImu* d = dev();
        if (!d || !d->present) return 2;            // address NACK
        if (d->stuck) return 5;                     // timeout
        if (txLen >= 1) regPtr = txBuf[0];
        if (txLen >= 2) { if (regPtr == 0x6B) d->awake = !(txBuf[1] & 0x40); }
        (void)stop; return 0;
    }
    static int16_t clamp16(float v) { if (v > 32767) return 32767; if (v < -32768) return -32768; return (int16_t)lroundf(v); }
    size_t requestFrom(uint8_t, size_t len, bool) {
        if (bus == 0 && cur == 0x48 && simAdc.present && len == 2) {
            const auto channel = ((simAdc.config >> 12) & 7) - 4;
            uint16_t value = regPtr == 1 ? simAdc.config | 0x8000 : simAdc.counts[channel];
            rx[0] = value >> 8; rx[1] = value; rxPos = 0; rxLen = 2;
            return 2;
        }
        SimImu* d = dev();
        if (!d || !d->present || d->stuck) return 0;
        rxLen = 0; rxPos = 0;
        if (regPtr == 0x75) { rx[rxLen++] = d->whoami; return len; }
        if (regPtr == 0x3B && len == 14) {
            int16_t v[7] = { clamp16(d->ax * 16384 * d->accelScale), clamp16(d->ay * 16384 * d->accelScale), clamp16(d->az * 16384 * d->accelScale), 0,
                             clamp16((d->gx + d->gbx) * 131), clamp16((d->gy + d->gby) * 131), clamp16((d->gz + d->gbz) * 131) };
            for (int i = 0; i < 7; ++i) { rx[rxLen++] = (uint8_t)((uint16_t)v[i] >> 8); rx[rxLen++] = (uint8_t)((uint16_t)v[i] & 0xFF); }
            return len;
        }
        for (size_t i = 0; i < len; ++i) rx[rxLen++] = 0;
        return len;
    }
    int read() { return rxPos < rxLen ? rx[rxPos++] : -1; }
};
extern TwoWire Wire;
extern TwoWire Wire1;
