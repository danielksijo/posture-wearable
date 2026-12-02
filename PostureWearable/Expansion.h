#pragma once
#include <Wire.h>
#include "Protocol.h"

// Optional ADS1115 at an explicitly enabled address. I2C acknowledgement alone
// identifies a responding address, so verify the actual part before enabling it.
class Expansion {
public:
    void begin(TwoWire& wire);
    void tick(uint32_t now);
    pw::Frame frame() const;
    bool ready() const { return ready_; }
private:
    bool write(uint8_t reg, uint16_t value);
    bool read(uint8_t reg, uint16_t& value);
    void fault(uint32_t now);
    TwoWire* bus_ = nullptr;
    uint32_t next_ = 0, started_ = 0, batterySum_ = 0;
    uint16_t values_[4]{};
    uint8_t channel_ = 3, valid_ = 0, batteryCount_ = 0;
    bool ready_ = false, converting_ = false;
};
