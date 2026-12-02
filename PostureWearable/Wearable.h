#pragma once
#include <Preferences.h>
#include "BoardConfig.h"
#include "Mpu6050.h"
#include "Personalization.h"
#include "Expansion.h"

class Wearable {
public:
    void begin();
    void sample(uint32_t now);
    void startCalibration(uint8_t token, uint32_t now);
    void startTraining(uint8_t op, uint8_t token, uint16_t profile, uint32_t now);
    pw::Code configure(uint8_t op, uint16_t value, uint32_t now);
    pw::Frame settings2() const;
    pw::Frame metrics(uint8_t id) const;
    pw::Frame analog() const { return expansion_.frame(); }
    bool feedbackAllowed(uint8_t mask, uint32_t now) const;
    bool takeResult(pw::Frame& frame);
    pw::Code setSetting(uint8_t op, uint16_t value);
    pw::Frame manifest() const;
    pw::Frame settings() const;
    pw::Frame tilt(uint8_t id) const;
    pw::Frame orientation(uint8_t id) const;
    pw::Frame raw(uint8_t id) const;
    pw::Frame health(uint8_t id) const;
    bool isSampling(uint8_t id) const { return sensors_[id].sampled; }
    pw::Posture posture(uint8_t id) const { return sensors_[id].classifier.state; }
private:
    struct Sensor {
        Mpu6050 driver;
        posture::Sample sample;
        posture::Filter filter;
        posture::Classifier classifier;
        uint32_t errors = 0;
        uint32_t lastProbe = 0;
        bool detected = false;
        bool fault = false;
        bool attempted = false;
        bool initializing = false;
        bool sampled = false;
    };
    struct SavedCalibration {
        uint32_t schema = 1;
        uint32_t pinSignature[pw::sensorCount]{};
        posture::Baseline baseline[pw::sensorCount]{};
    };
    struct PersonalProfile {
        SavedCalibration resting;
        posture::Vec axis[pw::sensorCount]{};
        float bowAngle[pw::sensorCount]{};
    };
    struct ProfileBank {
        uint32_t schema = 1;
        PersonalProfile profiles[personal::profileCount]{};
        uint16_t threshold = 1500, dwell = 2500, quietStart = 0, quietEnd = 0;
        uint8_t active = 0, feedback = 3;
    };
    struct Calibration {
        uint8_t mask = 0, token = 0, profile = 0, op = pw::Calibrate;
        uint32_t started = 0, steadySince = 0;
        uint16_t count = 0;
        posture::Vec accel[pw::sensorCount]{}, gyro[pw::sensorCount]{};
    };
    void calibrateSample(uint32_t now);
    void calibrationResult(uint8_t token, pw::Code code);
    void resetAccumulation();
    uint32_t pinSignature(uint8_t id) const;
    bool calibrated(uint8_t id) const;
    bool calibrated(uint8_t profile, uint8_t id) const;
    personal::Metrics personalMetrics(uint8_t id) const;
    void clearFilters();
    bool persist(const ProfileBank& settings);
    void recoverBus(uint8_t bus, uint32_t now);

    Sensor sensors_[pw::sensorCount];
    Preferences store_;
    ProfileBank bank_;
    Expansion expansion_;
    Calibration calibration_;
    bool storageOpen_ = false, busReady_[2]{};
    uint16_t sequence_ = 0;
    uint32_t sampleTime_ = 0;
    uint16_t minute_ = 0;
    uint32_t clockAt_ = 0, acknowledgeAt_ = 0, recoveryAt_[2]{};
    bool clockSet_ = false, acknowledged_ = false;
    uint8_t busFailures_[2]{};
    bool resultReady_ = false;
    pw::Frame result_{pw::Result};
};

