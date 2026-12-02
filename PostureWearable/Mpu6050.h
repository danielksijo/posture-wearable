#pragma once
#include <Wire.h>
#include "Posture.h"

class Mpu6050 {
public:
    enum Probe { Found, Missing, Fault, Starting };
    void bind(TwoWire* wire, uint8_t address) { wire_ = wire; address_ = address; }
    Probe begin(uint32_t now);
    bool read(posture::Sample& sample);
private:
    uint8_t readRegisters(uint8_t first, uint8_t* data, uint8_t size);
    bool writeRegister(uint8_t reg, uint8_t value);
    TwoWire* wire_ = nullptr;
    uint8_t address_ = 0;
    uint8_t stage_ = 0;
    uint32_t stageAt_ = 0;
};

