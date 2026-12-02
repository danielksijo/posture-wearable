#include "Expansion.h"
#include "BoardConfig.h"

void Expansion::begin(TwoWire& wire) {
    if (board::adcMask) bus_ = &wire;
}

bool Expansion::write(uint8_t reg, uint16_t value) {
    bus_->beginTransmission(board::adcAddress);
    bus_->write(reg);
    bus_->write(value >> 8);
    bus_->write(value & 255);
    return bus_->endTransmission() == 0;
}
bool Expansion::read(uint8_t reg, uint16_t& value) {
    bus_->beginTransmission(board::adcAddress);
    bus_->write(reg);
    if (bus_->endTransmission(false) || bus_->requestFrom(board::adcAddress, size_t(2), true) != 2) return false;
    const auto high = bus_->read();
    value = (uint16_t(high) << 8) | bus_->read();
    return true;
}
void Expansion::fault(uint32_t now) {
    ready_ = false;
    converting_ = false;
    valid_ = 0;
    batterySum_ = 0;
    batteryCount_ = 0;
    next_ = now + 2500;
}
void Expansion::tick(uint32_t now) {
    if (!bus_ || int32_t(now - next_) < 0) return;
    if (!converting_) {
        do { channel_ = (channel_ + 1) % 4; } while (!(board::adcMask & (1 << channel_)));
        // Single-ended, ±4.096 V full scale, single shot at 128 samples/s, comparator off.
        if (!write(1, 0x8383 | ((4 + channel_) << 12))) return fault(now);
        converting_ = true;
        started_ = now;
        next_ = now + 10;
        return;
    }
    uint16_t config = 0, sample = 0;
    if (!read(1, config)) return fault(now);
    if (!(config & 0x8000)) {
        if (now - started_ > 80) fault(now);
        return;
    }
    if (!read(0, sample)) return fault(now);
    const int16_t counts = static_cast<int16_t>(sample);
    const uint16_t measured = counts > 0 ? uint32_t(counts) * 4096 / 32768 : 0;
    values_[channel_] = measured;
    valid_ |= 1 << channel_;
    if (channel_ == board::batteryChannel) {
        const uint32_t battery = uint32_t(measured) * board::batteryRatioPermille / 1000;
        const bool plausible = battery >= 2500 && battery <= 4350;
        if (plausible) {
            batterySum_ = batteryCount_ ? (7 * batterySum_ + battery) / 8 : battery;
            if (batteryCount_ < 4) ++batteryCount_;
        } else {
            batteryCount_ = 0;
        }
    }
    ready_ = true;
    converting_ = false;
    next_ = now + 40;
}
pw::Frame Expansion::frame() const {
    pw::Frame frame(pw::Analog);
    frame.bytes[2] = board::flexMask;
    frame.bytes[3] = valid_ & board::flexMask;
    for (uint8_t i = 0; i < 4; ++i) frame.u16(4 + 2 * i, (frame.bytes[3] & (1 << i)) ? values_[i] : UINT16_MAX);
    frame.u16(12, batteryCount_ == 4 ? batterySum_ : UINT16_MAX);
    if (batteryCount_ == 4) {
        const auto mv = batterySum_;
        const uint32_t level = mv <= board::batteryEmpty ? 0 : mv >= board::batteryFull ? 100 :
            (mv - board::batteryEmpty) * 100 / (board::batteryFull - board::batteryEmpty);
        frame.bytes[14] = level;
        frame.bytes[15] = level <= 15;
    } else {
        frame.bytes[14] = UINT8_MAX;
    }
    return frame;
}
