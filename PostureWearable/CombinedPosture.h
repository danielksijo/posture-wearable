#pragma once
#include "Wearable.h"

// All inference uses calibrated angles from the same acquisition cycle.
class CombinedPosture {
    posture::Classifier classifier_;
    uint32_t lastStep_ = 0, lastSample_ = 0, bendAt_ = 0;
    float mean_ = 1, filtered_ = 0;
    bool above_ = false, bending_ = false;
    uint8_t cadenceRun_ = 0, activitySlot_ = 255;
public:
    uint8_t mode = 0, absoluteWeight = 40, relativeWeight = 40, curveWeight = 20;
    uint32_t steps = 0, bends = 0, activeMs = 0, briskMs = 0;
    float score = 0;
    uint8_t validMask = 0;
    pw::Posture state = pw::Unknown;

    void begin() {
        Preferences store;
        if (store.begin("posture-fusion", true)) {
            mode = store.getUChar("mode", 0);
            absoluteWeight = store.getUChar("abs", 40);
            relativeWeight = store.getUChar("rel", 40);
            curveWeight = store.getUChar("curve", 20);
            store.end();
        }
    }
    void resetDwell() { classifier_ = {}; }
    pw::Code configure(uint8_t op, uint16_t value) {
        const uint8_t oldMode = mode, oldAbs = absoluteWeight, oldRel = relativeWeight, oldCurve = curveWeight;
        if (op == 16 && value <= 3) mode = value;
        else if (op >= 17 && op <= 19 && value <= 100) {
            if (op == 17) absoluteWeight = value;
            if (op == 18) relativeWeight = value;
            if (op == 19) curveWeight = value;
        } else return pw::Invalid;
        Preferences store;
        if (!store.begin("posture-fusion", false)) {
            mode = oldMode; absoluteWeight = oldAbs; relativeWeight = oldRel; curveWeight = oldCurve;
            return pw::StorageError;
        }
        const char* key = op == 16 ? "mode" : op == 17 ? "abs" : op == 18 ? "rel" : "curve";
        const bool saved = store.putUChar(key, value) == 1;
        store.end();
        if (!saved) { mode = oldMode; absoluteWeight = oldAbs; relativeWeight = oldRel; curveWeight = oldCurve; }
        resetDwell();
        return saved ? pw::Ok : pw::StorageError;
    }

    void update(Wearable& wearable, uint32_t now) {
        const uint8_t ids[] = {0, 2, 3};
        float flex[3]{};
        validMask = 0;
        bool moving = false;
        for (uint8_t i = 0; i < 3; ++i) {
            const auto tilt = wearable.tilt(ids[i]);
            const auto metrics = wearable.metrics(ids[i]);
            moving |= wearable.isSampling(ids[i]) && (tilt.bytes[3] & 4);
            if (wearable.isSampling(ids[i]) && (tilt.bytes[3] & 2) && (metrics.bytes[3] & 1)) {
                flex[i] = int16_t(pw::u16(metrics.bytes + 6)) / 100.0f;
                validMask |= 1 << ids[i];
            }
        }
        const float absolute = fmaxf(0, (flex[0] + flex[1] + flex[2]) / 3);
        const float relative = fmaxf(0, flex[0] - flex[2]);
        const float curve = fabsf(flex[0] - 2 * flex[1] + flex[2]);
        const float total = absoluteWeight + relativeWeight + curveWeight;
        score = mode == 1 ? absolute : mode == 2 ? relative : mode == 3 ? curve :
            total > 0 ? (absoluteWeight * absolute + relativeWeight * relative + curveWeight * curve) / total : 0;
        const auto settings = wearable.settings();
        state = classifier_.update(validMask == 13 && (mode != 0 || total > 0), moving, score,
            pw::u16(settings.bytes + 2) / 100.0f, pw::u16(settings.bytes + 4), now);
        // Count complete forward-and-return episodes separately from sustained posture.
        if (validMask == 13 && !moving && absolute > 35 && !bending_) {
            bending_ = true;
            bendAt_ = now;
        }
        if (bending_ && validMask == 13 && absolute < 12) {
            if (now - bendAt_ >= 600 && now - bendAt_ <= 15000) ++bends;
            bending_ = false;
        }
        if (validMask != 13 || (bending_ && now - bendAt_ > 15000)) bending_ = false;

        // One physical sensor supplies the 50 Hz activity signal. Never sum step
        // detections from several sensors. Reinitialize when the source changes.
        const uint8_t source = wearable.isSampling(3) ? 3 : wearable.isSampling(2) ? 2 : 0;
        const uint32_t dt = lastSample_ ? now - lastSample_ : 0;
        lastSample_ = now;
        if (!wearable.isSampling(source)) { activitySlot_ = 255; return; }
        const auto raw = wearable.raw(source);
        const float x = int16_t(pw::u16(raw.bytes + 6)) / 16384.0f;
        const float y = int16_t(pw::u16(raw.bytes + 8)) / 16384.0f;
        const float z = int16_t(pw::u16(raw.bytes + 10)) / 16384.0f;
        const float norm = sqrtf(x*x + y*y + z*z);
        if (source != activitySlot_ || dt > 100) {
            activitySlot_ = source; mean_ = norm; filtered_ = 0;
            above_ = false; cadenceRun_ = 0; lastStep_ = 0;
            return;
        }
        mean_ += 0.025f * (norm - mean_);
        filtered_ += 0.35f * (norm - mean_ - filtered_);
        if (fabsf(filtered_) > 0.06f) activeMs += dt;
        if (filtered_ < 0.02f) above_ = false;
        if (!above_ && filtered_ > 0.12f) {
            above_ = true;
            const uint32_t interval = now - lastStep_;
            if (interval >= 280 && interval <= 1500 && lastStep_) {
                cadenceRun_ = cadenceRun_ < 5 ? cadenceRun_ + 1 : 5;
                if (cadenceRun_ == 3) steps += 3;
                else if (cadenceRun_ > 3) ++steps;
                if (cadenceRun_ >= 4 && interval < 500) briskMs += interval;
            }
            if (interval > 1500) cadenceRun_ = 0;
            if (interval >= 280) lastStep_ = now;
        }
    }

    pw::Frame status() const {
        pw::Frame frame(static_cast<pw::Type>(12));
        frame.bytes[2] = mode; frame.bytes[3] = state;
        frame.bytes[4] = validMask;
        frame.bytes[5] = absoluteWeight; frame.bytes[6] = relativeWeight; frame.bytes[7] = curveWeight;
        frame.u16(8, uint16_t(lroundf(score * 100)));
        return frame;
    }
    pw::Frame activity() const {
        pw::Frame frame(static_cast<pw::Type>(13));
        frame.bytes[2] = activitySlot_;
        frame.u32(4, steps); frame.u32(8, bends);
        frame.u32(12, activeMs / 1000); frame.u32(16, briskMs / 1000);
        return frame;
    }
};
