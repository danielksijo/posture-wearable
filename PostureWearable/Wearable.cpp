#include "Wearable.h"

namespace {
constexpr uint8_t maskFor(uint8_t id) { return 1u << id; }
constexpr uint8_t busFor(uint8_t id) { return id / 2; }
constexpr uint8_t addressFor(uint8_t id) { return 0x68 + id % 2; }
constexpr uint8_t configuredBuses = 1 | (board::useBus1 ? 2 : 0);
constexpr uint8_t configuredSlots = board::useBus1 ? 0x0F : 0x03;
constexpr uint32_t calibrationMs = 3000;
constexpr uint32_t calibrationTimeoutMs = 15000;
constexpr uint16_t minCalibrationSamples = 125;
constexpr bool thresholdValid(uint16_t value) { return value >= 500 && value <= 6000; }
constexpr bool dwellValid(uint16_t value) { return value >= 500 && value <= 15000; }
int16_t centideg(float value) { return static_cast<int16_t>(lroundf(value * 100.0f)); }
}

uint32_t Wearable::pinSignature(uint8_t id) const {
    const uint8_t bus = busFor(id);
    const uint8_t sda = bus == 0 ? board::sda0 : board::sda1;
    const uint8_t scl = bus == 0 ? board::scl0 : board::scl1;
    return (uint32_t(sda) << 16) | (uint32_t(scl) << 8) | addressFor(id);
}

bool Wearable::calibrated(uint8_t id) const {
    return calibrated(bank_.active, id);
}

bool Wearable::calibrated(uint8_t profile, uint8_t id) const {
    const auto& rest = bank_.profiles[profile].resting;
    return rest.pinSignature[id] == pinSignature(id) && rest.baseline[id].valid();
}

bool Wearable::persist(const ProfileBank& data) {
    if (!storageOpen_ || store_.putBytes("profiles", &data, sizeof(data)) != sizeof(data)) return false;
    bank_ = data;
    return true;
}

void Wearable::clearFilters() {
    for (auto& sensor : sensors_) {
        sensor.filter = {};
        sensor.classifier = {};
    }
}

void Wearable::begin() {
    storageOpen_ = store_.begin("posture-v1", false);
    if (storageOpen_) {
        ProfileBank stored;
        if (store_.getBytesLength("profiles") == sizeof(stored) &&
            store_.getBytes("profiles", &stored, sizeof(stored)) == sizeof(stored) &&
            stored.schema == bank_.schema && stored.active < personal::profileCount &&
            thresholdValid(stored.threshold) && dwellValid(stored.dwell)) {
            bank_ = stored;
        } else {
            SavedCalibration previous;
            if (store_.getBytesLength("baseline") == sizeof(previous) &&
                store_.getBytes("baseline", &previous, sizeof(previous)) == sizeof(previous) &&
                previous.schema == 1) bank_.profiles[0].resting = previous;
            const uint16_t threshold = store_.getUShort("threshold", bank_.threshold);
            const uint16_t dwell = store_.getUShort("dwell", bank_.dwell);
            if (thresholdValid(threshold)) bank_.threshold = threshold;
            if (dwellValid(dwell)) bank_.dwell = dwell;
        }
    }
    Wire.setTimeOut(8);
    busReady_[0] = Wire.begin(board::sda0, board::scl0, board::busHz);
    if (busReady_[0]) expansion_.begin(Wire);
    for (uint8_t i = 0; i < 2; ++i) sensors_[i].driver.bind(&Wire, addressFor(i));
#if SOC_I2C_NUM >= 2
    if (board::useBus1) {
        Wire1.setTimeOut(8);
        busReady_[1] = Wire1.begin(board::sda1, board::scl1, board::busHz);
        for (uint8_t i = 2; i < pw::sensorCount; ++i) sensors_[i].driver.bind(&Wire1, addressFor(i));
    }
#endif
    Serial.printf("I2C0 SDA=%d SCL=%d init=%d; I2C1 SDA=%d SCL=%d init=%d; NVS=%d\n",
                  board::sda0, board::scl0, busReady_[0], board::sda1, board::scl1,
                  busReady_[1], storageOpen_);
}

void Wearable::sample(uint32_t now) {
    const bool sampleGap = now - sampleTime_ > 150;
    sampleTime_ = now;
    ++sequence_;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        auto& sensor = sensors_[i];
        sensor.sampled = false;
        const uint8_t bus = busFor(i);
        if (!busReady_[bus]) continue;
        if (!sensor.detected || sensor.fault) {
            if (!sensor.initializing && sensor.attempted && now - sensor.lastProbe < board::retryMs) continue;
            sensor.attempted = true;
            sensor.lastProbe = now;
            const auto probe = sensor.driver.begin(now);
            sensor.initializing = probe == Mpu6050::Starting;
            if (sensor.initializing) continue;
            sensor.detected = probe == Mpu6050::Found;
            sensor.fault = probe == Mpu6050::Fault;
            if (!sensor.detected) {
                if (sensor.fault) { ++sensor.errors; ++busFailures_[bus]; }
                continue;
            }
        }
        if (!sensor.driver.read(sensor.sample)) {
            ++sensor.errors;
            ++busFailures_[bus];
            sensor.fault = true;
            sensor.lastProbe = now;
            sensor.filter = {};
            sensor.classifier = {};
            continue;
        }
        sensor.sampled = true;
        if (sampleGap) sensor.classifier = {};
        const bool hasBaseline = calibrated(i);
        const auto& baseline = bank_.profiles[bank_.active].resting.baseline[i];
        const posture::Vec bias = hasBaseline ? baseline.gyroBias : posture::Vec{};
        sensor.filter.update(sensor.sample, bias, now);
        const auto angle = posture::angles(baseline.gravity, sensor.filter.gravity);
        const auto measures = personalMetrics(i);
        const float userThreshold = bank_.threshold / 100.0f;
        float severity = angle.deviation;
        if (measures.valid) {
            const float trained = bank_.profiles[bank_.active].bowAngle[i];
            const float forward = fmaxf(0.0f, measures.flexion) * userThreshold /
                fmaxf(5.0f, trained * userThreshold / 30.0f);
            severity = fmaxf(forward, fabsf(measures.lateral));
        }
        const bool isCalibrating = calibration_.mask & maskFor(i);
        sensor.classifier.update(hasBaseline && sensor.filter.valid && !isCalibrating,
                                 sensor.filter.moving, severity, userThreshold, bank_.dwell, now);
    }
    if (calibration_.mask) calibrateSample(now);
    recoverBus(0, now);
    if (board::useBus1) recoverBus(1, now);
    expansion_.tick(now);
}

void Wearable::startCalibration(uint8_t token, uint32_t now) {
    startTraining(pw::Calibrate, token, bank_.active, now);
}

void Wearable::startTraining(uint8_t op, uint8_t token, uint16_t profile, uint32_t now) {
    auto report = [&](pw::Code code) {
        calibrationResult(token, code);
        result_.bytes[2] = op;
    };
    if (profile >= personal::profileCount) return report(pw::Invalid);
    if (calibration_.mask) {
        report(pw::Busy);
        return;
    }
    uint8_t mask = 0;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        if (sensors_[i].sampled && (op != pw::CalibrateFlexion || calibrated(profile, i))) mask |= maskFor(i);
    }
    if (mask == 0) {
        report(pw::NoSensor);
        return;
    }
    resetAccumulation();
    calibration_.mask = mask;
    calibration_.started = now;
    calibration_.token = token;
    calibration_.profile = profile;
    calibration_.op = op;
    report(pw::Accepted);
}

void Wearable::resetAccumulation() {
    calibration_.count = 0;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        calibration_.accel[i] = {};
        calibration_.gyro[i] = {};
    }
}

void Wearable::calibrateSample(uint32_t now) {
    auto& cal = calibration_;
    if (now - cal.started >= calibrationTimeoutMs) {
        calibrationResult(cal.token, pw::Timeout);
        cal.mask = 0;
        return;
    }
    bool stationary = true;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        if (!(cal.mask & maskFor(i))) continue;
        if (!sensors_[i].sampled) {
            calibrationResult(cal.token, pw::SensorLost);
            cal.mask = 0;
            return;
        }
        const auto& sample = sensors_[i].sample;
        // Judge stillness by how much the gyro moves around its own running mean, not by its
        // absolute value: a healthy MPU6050 can have a constant zero-rate offset of 20 dps.
        const posture::Vec rate = sample.gyro();
        const float spread = cal.count ? (rate - cal.gyro[i] * (1.0f / cal.count)).magnitude() : 0.0f;
        if (fabsf(sample.accel().magnitude() - 1.0f) > 0.10f ||
            rate.magnitude() > 36.0f || spread > 4.0f ||
            (cal.count && sample.accel().unit().dot(cal.accel[i].unit()) < 0.9986f)) {
            stationary = false;
        }
    }
    if (!stationary) {
        resetAccumulation();
        return;
    }
    if (!cal.count) cal.steadySince = now;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        if (!(cal.mask & maskFor(i))) continue;
        cal.accel[i] = cal.accel[i] + sensors_[i].sample.accel();
        cal.gyro[i] = cal.gyro[i] + sensors_[i].sample.gyro();
    }
    ++cal.count;
    if (now - cal.steadySince < calibrationMs || cal.count < minCalibrationSamples) return;
    ProfileBank updated = bank_;
    auto& trained = updated.profiles[cal.profile];
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        if (!(cal.mask & maskFor(i))) continue;
        const auto gravity = cal.accel[i].unit();
        if (cal.op == pw::CalibrateFlexion) {
            const auto neutral = trained.resting.baseline[i].gravity;
            trained.axis[i] = personal::bowAxis(neutral, gravity);
            if (trained.axis[i].magnitude() < 0.9f) {
                calibrationResult(cal.token, pw::PoseInvalid);
                cal.mask = 0;
                return;
            }
            trained.bowAngle[i] = posture::angles(neutral, gravity).deviation;
        } else {
            trained.resting.baseline[i] = {gravity, cal.gyro[i] * (1.0f / cal.count)};
            trained.resting.pinSignature[i] = pinSignature(i);
            trained.axis[i] = {};
            trained.bowAngle[i] = 0;
        }
    }
    const bool stored = persist(updated);
    if (stored && cal.profile == bank_.active) clearFilters();
    calibrationResult(cal.token, stored ? pw::Ok : pw::StorageError);
    cal.mask = 0;
}

void Wearable::calibrationResult(uint8_t token, pw::Code code) {
    result_ = pw::Frame(pw::Result);
    result_.bytes[2] = calibration_.op;
    result_.bytes[3] = token;
    result_.bytes[4] = code;
    result_.bytes[5] = calibration_.mask;
    resultReady_ = true;
    result_.bytes[6] = calibration_.profile;
}

bool Wearable::takeResult(pw::Frame& frame) {
    if (!resultReady_) return false;
    frame = result_;
    resultReady_ = false;
    return true;
}

pw::Code Wearable::setSetting(uint8_t op, uint16_t value) {
    if (op != pw::SetThreshold && op != pw::SetDwell) return pw::Invalid;
    if (calibration_.mask) return pw::Busy;
    const bool threshold = op == pw::SetThreshold;
    if (threshold ? !thresholdValid(value) : !dwellValid(value)) return pw::Invalid;
    ProfileBank next = bank_;
    auto& target = threshold ? next.threshold : next.dwell;
    if (target == value) return pw::Ok;
    target = value;
    if (!persist(next)) return pw::StorageError;
    for (auto& sensor : sensors_) sensor.classifier = {};
    return pw::Ok;
}

pw::Frame Wearable::manifest() const {
    pw::Frame frame(pw::Manifest);
    frame.bytes[2] = board::hasBus1 ? 3 : 1;
    frame.bytes[3] = configuredBuses;
    frame.bytes[4] = (busReady_[0] ? 1 : 0) | (busReady_[1] ? 2 : 0);
    frame.bytes[5] = configuredSlots;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        const auto& sensor = sensors_[i];
        const uint8_t bit = maskFor(i);
        if (sensor.detected) frame.bytes[6] |= bit;
        if (sensor.sampled) frame.bytes[7] |= bit;
        if (sensor.sampled && calibrated(i)) frame.bytes[8] |= bit;
        if ((configuredSlots & bit) && (!busReady_[busFor(i)] || sensor.fault)) frame.bytes[9] |= bit;
    }
    frame.bytes[10] = calibration_.mask;
    frame.bytes[11] = storageOpen_ ? 1 : 0;
    frame.bytes[12] = 0x3d; // ADS1115, vibration, buzzer, battery, flex channels.
    frame.bytes[13] = (board::adcMask ? 1 : 0) | (board::alertPin >= 0 ? 4 : 0) |
        (board::buzzerPin >= 0 ? 8 : 0) | (board::batteryChannel >= 0 ? 16 : 0) | (board::flexMask ? 32 : 0);
    frame.bytes[14] = (expansion_.ready() ? 1 : 0) | (expansion_.frame().bytes[3] ? 32 : 0) |
        (expansion_.frame().bytes[14] != 255 ? 16 : 0);
    frame.bytes[15] = 1;
    frame.bytes[16] = 2;
    frame.bytes[17] = 0;
    frame.bytes[18] = (configuredBuses & ~frame.bytes[4]);
    return frame;
}

pw::Frame Wearable::settings() const {
    pw::Frame frame(pw::Settings);
    frame.u16(2, bank_.threshold);
    frame.u16(4, bank_.dwell);
    frame.u16(6, board::sampleMs);
    frame.u16(8, board::streamMs);
    frame.u16(10, calibrationMs);
    frame.u16(12, calibrationTimeoutMs);
    return frame;
}

pw::Frame Wearable::tilt(uint8_t id) const {
    const auto& sensor = sensors_[id];
    const bool hasBaseline = calibrated(id);
    const bool haveTilt = sensor.filter.valid;
    const auto angles = posture::angles(hasBaseline ? bank_.profiles[bank_.active].resting.baseline[id].gravity : posture::Vec{0, 0, 1},
                                        sensor.filter.gravity);
    pw::Frame frame(pw::Tilt);
    frame.bytes[2] = id;
    frame.bytes[3] = (haveTilt ? 1 : 0) | (hasBaseline ? 2 : 0) | (sensor.filter.moving ? 4 : 0);
    frame.u16(4, sequence_);
    frame.u32(6, sampleTime_);
    frame.u16(10, haveTilt && angles.signedValid ? centideg(angles.roll) : pw::absentAngle);
    frame.u16(12, haveTilt && angles.signedValid ? centideg(angles.pitch) : pw::absentAngle);
    frame.u16(14, haveTilt && hasBaseline ? centideg(angles.deviation) : pw::absentAngle);
    frame.bytes[16] = sensor.classifier.state;
    return frame;
}

pw::Frame Wearable::orientation(uint8_t id) const {
    const auto& sensor = sensors_[id];
    const bool valid = sensor.sampled && sensor.filter.valid;
    const bool hasBaseline = calibrated(id);
    pw::Frame frame(pw::Orientation);
    frame.bytes[2] = id;
    frame.bytes[3] = (valid ? 1 : 0) | (hasBaseline ? 2 : 0);
    frame.u16(4, sequence_);
    const auto pack = [&](uint8_t offset, posture::Vec vector) {
        frame.u16(offset, static_cast<int16_t>(lroundf(vector.x * 16384.0f)));
        frame.u16(offset + 2, static_cast<int16_t>(lroundf(vector.y * 16384.0f)));
        frame.u16(offset + 4, static_cast<int16_t>(lroundf(vector.z * 16384.0f)));
    };
    if (valid) pack(6, sensor.filter.gravity);
    if (hasBaseline) pack(12, bank_.profiles[bank_.active].resting.baseline[id].gravity);
    return frame;
}

pw::Frame Wearable::raw(uint8_t id) const {
    pw::Frame frame(pw::Raw);
    frame.bytes[2] = id;
    frame.u16(4, sequence_);
    for (uint8_t i = 0; i < 6; ++i) frame.u16(6 + i * 2, sensors_[id].sample.raw[i]);
    return frame;
}

pw::Frame Wearable::health(uint8_t id) const {
    const auto& sensor = sensors_[id];
    pw::Frame frame(pw::Health);
    frame.bytes[2] = id;
    frame.bytes[3] = busFor(id);
    frame.bytes[4] = addressFor(id);
    frame.bytes[5] = busFor(id) ? board::sda1 : board::sda0;
    frame.bytes[6] = busFor(id) ? board::scl1 : board::scl0;
    frame.bytes[7] = addressFor(id) & 1;
    frame.u32(8, sensor.errors);
    frame.bytes[12] = sensor.attempted ? 1 : 0;
    return frame;
}

pw::Code Wearable::configure(uint8_t op, uint16_t value, uint32_t now) {
    if (op == pw::SetTime) {
        if (value >= 1440) return pw::Invalid;
        minute_ = value;
        clockAt_ = now;
        clockSet_ = true;
        return pw::Ok;
    }
    if (op == pw::Acknowledge && value == 0) {
        acknowledged_ = true;
        acknowledgeAt_ = now;
        return pw::Ok;
    }
    if (calibration_.mask) return pw::Busy;
    ProfileBank next = bank_;
    switch (op) {
        case pw::SetFeedback:
            if (value > 7) return pw::Invalid;
            next.feedback = value;
            break;
        case pw::SelectProfile:
            if (value >= personal::profileCount) return pw::Invalid;
            if (value == bank_.active) return pw::Ok;
            next.active = value;
            break;
        case pw::SetQuietStart:
        case pw::SetQuietEnd:
            if (value >= 1440) return pw::Invalid;
            (op == pw::SetQuietStart ? next.quietStart : next.quietEnd) = value;
            break;
        case pw::FactoryReset: {
            if (value != 0xA55A) return pw::Invalid;
            ProfileBank defaults;
            if (!persist(defaults)) return pw::StorageError;
            clearFilters();
            return pw::Ok;
        }
        default: return pw::Invalid;
    }
    if (!persist(next)) return pw::StorageError;
    if (op == pw::SelectProfile) clearFilters();
    return pw::Ok;
}

bool Wearable::feedbackAllowed(uint8_t mask, uint32_t now) const {
    if (!(bank_.feedback & mask) || (bank_.feedback & 4) ||
        (acknowledged_ && now - acknowledgeAt_ < 60000)) return false;
    if (!clockSet_ || bank_.quietStart == bank_.quietEnd) return true;
    const auto at = (minute_ + (now - clockAt_) / 60000) % 1440;
    const bool quiet = bank_.quietStart < bank_.quietEnd
        ? at >= bank_.quietStart && at < bank_.quietEnd
        : at >= bank_.quietStart || at < bank_.quietEnd;
    return !quiet;
}

pw::Frame Wearable::settings2() const {
    pw::Frame frame(pw::Settings2);
    frame.bytes[2] = bank_.feedback;
    frame.bytes[3] = bank_.active;
    for (uint8_t profile = 0; profile < personal::profileCount; ++profile) {
        for (uint8_t slot = 0; slot < pw::sensorCount; ++slot)
            if (calibrated(profile, slot)) frame.bytes[4 + profile] |= maskFor(slot);
    }
    frame.u16(8, bank_.quietStart);
    frame.u16(10, bank_.quietEnd);
    frame.bytes[12] = (board::alertPin >= 0 ? 1 : 0) | (board::buzzerPin >= 0 ? 2 : 0) |
        (board::pairPin >= 0 ? 4 : 0);
    frame.bytes[13] = personal::modelVersion;
    frame.bytes[14] = clockSet_;
    frame.bytes[15] = calibration_.mask ? calibration_.profile : 255;
    return frame;
}

personal::Metrics Wearable::personalMetrics(uint8_t id) const {
    const auto& sensor = sensors_[id];
    if (!sensor.sampled || !sensor.filter.valid || !calibrated(id)) return {};
    const auto& profile = bank_.profiles[bank_.active];
    return personal::infer(profile.resting.baseline[id].gravity, sensor.filter.gravity,
                           profile.axis[id], profile.bowAngle[id]);
}

pw::Frame Wearable::metrics(uint8_t id) const {
    pw::Frame frame(pw::Metrics);
    frame.bytes[2] = id;
    const auto own = personalMetrics(id);
    frame.bytes[3] = own.valid ? 1 : 0;
    frame.u16(4, sequence_);
    frame.u16(6, own.valid ? centideg(own.flexion) : pw::absentAngle);
    frame.u16(8, own.valid ? centideg(own.lateral) : pw::absentAngle);
    uint8_t first = pw::sensorCount, last = pw::sensorCount, count = 0;
    for (uint8_t i = 0; i < pw::sensorCount; ++i) {
        if (!personalMetrics(i).valid || sensors_[i].filter.moving) continue;
        if (count++ == 0) first = i;
        last = i;
    }
    frame.u16(10, count > 1 ? centideg(fmaxf(-180.0f, fminf(180.0f,
        personalMetrics(first).flexion - personalMetrics(last).flexion))) : pw::absentAngle);
    frame.bytes[12] = own.valid && !sensors_[id].filter.moving ? lroundf(own.similarity * 100) : 255;
    frame.bytes[13] = bank_.active;
    frame.bytes[14] = first;
    frame.bytes[15] = last;
    return frame;
}

void Wearable::recoverBus(uint8_t bus, uint32_t now) {
#if defined(ARDUINO_ARCH_ESP32)
    if (busFailures_[bus] < 3 || now - recoveryAt_[bus] < 10000) return;
    recoveryAt_[bus] = now;
    busFailures_[bus] = 0;
    const int sda = bus ? board::sda1 : board::sda0;
    const int scl = bus ? board::scl1 : board::scl0;
    if (digitalRead(sda) == HIGH && digitalRead(scl) == HIGH) return;
    TwoWire* wire = &Wire;
#if SOC_I2C_NUM >= 2
    if (bus) wire = &Wire1;
#endif
    wire->end();
    pinMode(sda, OUTPUT_OPEN_DRAIN);
    pinMode(scl, OUTPUT_OPEN_DRAIN);
    digitalWrite(sda, HIGH);
    digitalWrite(scl, HIGH);
    for (uint8_t pulse = 0; pulse < 9 && digitalRead(sda) == LOW && digitalRead(scl) == HIGH; ++pulse) {
        digitalWrite(scl, LOW);
        delayMicroseconds(5);
        digitalWrite(scl, HIGH);
        delayMicroseconds(5);
    }
    if (digitalRead(scl) == HIGH) {
        digitalWrite(scl, LOW);
        digitalWrite(sda, LOW);
        delayMicroseconds(5);
        digitalWrite(scl, HIGH);
        delayMicroseconds(5);
        digitalWrite(sda, HIGH);
    }
    busReady_[bus] = wire->begin(sda, scl, board::busHz);
    if (!busReady_[bus]) busFailures_[bus] = 3;
#else
    (void)bus;
    (void)now;
#endif
}

