#include "Mpu6050.h"

uint8_t Mpu6050::readRegisters(uint8_t first, uint8_t* data, uint8_t size) {
    wire_->beginTransmission(address_);
    wire_->write(first);
    const uint8_t status = wire_->endTransmission(false);
    if (status != 0) return status;
    // Wire may defer the repeated start to requestFrom, collapsing NACK/timeout to zero.
    if (wire_->requestFrom(address_, size, true) != size) return 4;
    for (uint8_t i = 0; i < size; ++i) data[i] = wire_->read();
    return 0;
}

bool Mpu6050::writeRegister(uint8_t reg, uint8_t value) {
    wire_->beginTransmission(address_);
    wire_->write(reg);
    wire_->write(value);
    return wire_->endTransmission() == 0;
}

namespace {
// Genuine MPU6050 reports 0x68. Some low-cost "MPU6050" breakouts carry register-compatible
// MPU6500/ICM-class parts that report 0x70, 0x71, 0x72, 0x73 or 0x98. The accel and gyro data
// registers used here are laid out identically. Validate your own board before relying on this.
bool compatible(uint8_t who) {
    return who == 0x68 || who == 0x70 || who == 0x71 || who == 0x72 || who == 0x73 || who == 0x98;
}
}

Mpu6050::Probe Mpu6050::begin(uint32_t now) {
    if (stage_ == 1) {
        uint8_t power = 0xff;
        if (readRegisters(0x6B, &power, 1) == 0 && !(power & 0x80)) {
            stage_ = 2;
            stageAt_ = now;
            return Starting;
        }
        if (now - stageAt_ < 100) return Starting;
        stage_ = 0;
        return Fault;
    }
    if (stage_ == 2) {
        if (now - stageAt_ < 50) return Starting;
        stage_ = 0;
        // DLPF on: 1 kHz internal base divided by five. Retain ±250 dps for v1 raw-frame compatibility.
        if (!writeRegister(0x6B, 0x01) || !writeRegister(0x6C, 0) ||
            !writeRegister(0x1A, 3) || !writeRegister(0x19, 4) ||
            !writeRegister(0x1B, 0) || !writeRegister(0x1C, 0)) return Fault;
        return Found;
    }
    // A stop-terminated address probe preserves the address-NACK error code.
    wire_->beginTransmission(address_);
    const uint8_t ack = wire_->endTransmission();
    if (ack == 2) return Missing;
    if (ack != 0) return Fault;
    uint8_t who = 0;
    if (readRegisters(0x75, &who, 1) != 0 || !compatible(who)) return Fault;
    if (!writeRegister(0x6B, 0x80)) return Fault;
    stage_ = 1;
    stageAt_ = now;
    return Starting;
}

bool Mpu6050::read(posture::Sample& sample) {
    uint8_t data[14];
    if (readRegisters(0x3B, data, sizeof(data)) != 0) return false;
    for (uint8_t axis = 0; axis < 6; ++axis) {
        const uint8_t offset = axis * 2 + (axis >= 3 ? 2 : 0);
        const uint16_t value = (uint16_t(data[offset]) << 8) | data[offset + 1];
        sample.raw[axis] = static_cast<int16_t>(value);
    }
    return true;
}

