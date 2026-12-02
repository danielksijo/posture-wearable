#pragma once
#include "Posture.h"

namespace personal {
constexpr uint8_t profileCount = 4;
constexpr uint8_t modelVersion = 1;
struct Metrics {
    float flexion = 0;
    float lateral = 0;
    float similarity = 0;
    bool valid = false;
};

inline posture::Vec bowAxis(posture::Vec neutral, posture::Vec bow) {
    const auto axis = bow.cross(neutral);
    const float angle = atan2f(axis.magnitude(), neutral.dot(bow)) * posture::radToDeg;
    return angle >= 8.0f && angle <= 75.0f ? axis.unit() : posture::Vec{};
}

inline Metrics infer(posture::Vec neutral, posture::Vec current, posture::Vec axis, float trainedAngle) {
    if (axis.magnitude() < 0.9f) return {};
    const auto rotationAxis = current.cross(neutral);
    if (neutral.dot(current) < -0.999f) return {};
    const float angle = atan2f(rotationAxis.magnitude(), neutral.dot(current)) * posture::radToDeg;
    const auto rotation = rotationAxis.unit() * angle;
    const float flex = rotation.dot(axis);
    const float lateral = rotation.dot(neutral.cross(axis));
    // Bounded similarity to the personal forward template. This is a heuristic score.
    const float similarity = trainedAngle > 0 ? fmaxf(0.0f, 1.0f -
        sqrtf((flex - trainedAngle) * (flex - trainedAngle) + lateral * lateral) / trainedAngle) : 0.0f;
    return {flex, lateral, similarity, true};
}
}
