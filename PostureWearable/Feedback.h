#pragma once
#include <Arduino.h>
#include "BoardConfig.h"

// Optional standalone alert output. Does nothing unless PW_ALERT_PIN is set (>= 0).
// Pattern: a short burst of pulses when a sustained tilt starts, then one reminder burst per
// cooldown while it persists. Returning to neutral re-arms it so the next slouch alerts at once.
class Feedback {
public:
    explicit Feedback(int pin = board::alertPin, bool activeLow = board::alertActiveLow)
        : pin_(pin), activeLow_(activeLow) {}
    void begin() {
        if (pin_ < 0) return;
        pinMode(pin_, OUTPUT);
        drive(false);
    }

    void update(bool alertActive, uint32_t now) {
        if (pin_ < 0) return;
        if (!alertActive) {
            bursting_ = false;
            armed_ = true;
            drive(false);
            return;
        }
        if (!bursting_ && (armed_ || now - burstStart_ >= board::alertCooldownMs)) {
            bursting_ = true;
            armed_ = false;
            burstStart_ = now;
        }
        if (!bursting_) {
            drive(false);
            return;
        }
        const uint32_t period = board::alertOnMs + board::alertOffMs;
        const uint32_t elapsed = now - burstStart_;
        if (elapsed >= board::alertPulses * period) {
            bursting_ = false;
            drive(false);
        } else {
            drive(elapsed % period < board::alertOnMs);
        }
    }

    bool outputOn() const { return on_; }
    void identify(bool active) { if (pin_ >= 0) drive(active); }

private:
    void drive(bool on) {
        on_ = on;
        digitalWrite(pin_, (on != activeLow_) ? HIGH : LOW);
    }
    int pin_;
    bool activeLow_;
    bool bursting_ = false, armed_ = true, on_ = false;
    uint32_t burstStart_ = 0;
};
