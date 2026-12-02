#pragma once
#include <math.h>
#include "Protocol.h"

namespace posture {
constexpr float degToRad = 0.01745329252f;
constexpr float radToDeg = 57.29577951f;
struct Vec {
    float x = 0, y = 0, z = 0;
    Vec operator+(Vec b) const { return {x + b.x, y + b.y, z + b.z}; }
    Vec operator-(Vec b) const { return {x - b.x, y - b.y, z - b.z}; }
    Vec operator*(float s) const { return {x * s, y * s, z * s}; }
    float dot(Vec b) const { return x * b.x + y * b.y + z * b.z; }
    Vec cross(Vec b) const { return {y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x}; }
    float magnitude() const { return sqrtf(dot(*this)); }
    Vec unit() const {
        const float length = magnitude();
        return length > 0.00001f ? *this * (1.0f / length) : Vec{};
    }
};
struct Sample {
    int16_t raw[6]{};
    Vec accel() const { return Vec{float(raw[0]), float(raw[1]), float(raw[2])} * (1.0f / 16384); }
    Vec gyro() const { return Vec{float(raw[3]), float(raw[4]), float(raw[5])} * (1.0f / 131); }
};
struct Baseline {
    Vec gravity;
    Vec gyroBias;
    bool valid() const {
        // MPU6050 zero-rate output is specified at up to +/-20 dps per axis (about 35 dps vector).
        return fabsf(gravity.magnitude() - 1.0f) < 0.03f && gyroBias.magnitude() < 36.0f;
    }
};
struct Angles {
    float roll = 0, pitch = 0, deviation = 0;
    bool signedValid = false;
};

inline Angles angles(Vec reference, Vec gravity) {
    const Vec axis = gravity.cross(reference);
    const float length = axis.magnitude();
    const float dot = reference.dot(gravity);
    const float angle = atan2f(length, dot) * radToDeg;
    // Near 180 degrees the axis of a shortest rotation is ambiguous.
    if (dot < -0.999f) return {0, 0, angle, false};
    const Vec rotation = axis.unit() * angle;
    return {rotation.x, rotation.y, angle, true};
}

struct Filter {
    Vec gravity;
    uint32_t lastMs = 0;
    bool valid = false;
    bool moving = true;

    void update(const Sample& sample, Vec bias, uint32_t now) {
        const Vec acceleration = sample.accel();
        const Vec rate = sample.gyro() - bias;
        const float accelNorm = acceleration.magnitude();
        const bool usable = fabsf(accelNorm - 1.0f) <= 0.15f;
        moving = !usable || rate.magnitude() > 12.0f;
        const uint32_t elapsed = now - lastMs;
        lastMs = now;
        if (!valid || elapsed > 150) {
            valid = usable;
            if (valid) gravity = acceleration.unit();
            return;
        }
        const float dt = elapsed / 1000.0f;
        gravity = (gravity + gravity.cross(rate) * (dt * degToRad)).unit();
        if (!moving) {
            const float weight = dt / (0.45f + dt);
            gravity = (gravity * (1.0f - weight) + acceleration.unit() * weight).unit();
        }
    }
};

struct Classifier {
    pw::Posture state = pw::Unknown;
    uint32_t since = 0;
    uint32_t motionSince = 0, lastMotion = 0;
    bool inEpisode = false;
    // A motion episode (fidget, breath, reach) shorter than motionGraceMs keeps the dwell timer
    // running. Motion with pauses shorter than settleMs counts as one continuous episode, so
    // walking (a pause at every swing reversal) is never mistaken for a series of fidgets.
    uint16_t motionGraceMs = 700;
    uint16_t settleMs = 250;

    pw::Posture update(bool valid, bool moving, float angle, float threshold,
                       uint16_t dwellMs, uint32_t now) {
        if (!valid) {
            inEpisode = false;
            return state = pw::Unknown;
        }
        if (moving) {
            lastMotion = now;
            if (!inEpisode) {
                inEpisode = true;
                motionSince = now;
            }
        } else if (inEpisode && now - lastMotion >= settleMs) {
            inEpisode = false;
        }
        if (inEpisode) {
            const bool holding = state == pw::Pending || state == pw::Alert;
            if (holding && now - motionSince < motionGraceMs) return state;
            return state = pw::Moving;
        }
        // Hysteresis: leaving Alert needs 3 degrees of margin, leaving Pending 1.5 degrees,
        // so noise around the threshold cannot keep restarting the dwell timer.
        const float hold = state == pw::Alert ? 3.0f : state == pw::Pending ? 1.5f : 0.0f;
        if (angle < threshold - hold) return state = pw::Neutral;
        if (state == pw::Alert) return state;
        if (state != pw::Pending) {
            since = now;
            return state = pw::Pending;
        }
        if (now - since >= dwellMs) state = pw::Alert;
        return state;
    }
};
}
