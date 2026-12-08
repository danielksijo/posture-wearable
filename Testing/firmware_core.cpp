#include <cassert>
#include <cmath>
#include <fstream>
#include <map>
#include <string>
#include "Protocol.h"
#include "Posture.h"

using posture::Vec;

std::string hex(const uint8_t* bytes, size_t size) {
    const char digits[] = "0123456789ABCDEF";
    std::string output;
    for (size_t i = 0; i < size; ++i) {
        output += digits[bytes[i] >> 4];
        output += digits[bytes[i] & 15];
    }
    return output;
}

int main(int argc, char** argv) {
    assert(argc == 2);
    std::ifstream fixture(argv[1]);
    assert(fixture);
    std::map<std::string, std::string> vectors;
    for (std::string label, bytes; fixture >> label >> bytes;) vectors[label] = bytes;

    pw::Frame tilt(pw::Tilt);
    tilt.bytes[2] = 2;
    tilt.bytes[3] = 3;
    tilt.u16(4, 0xfff0);
    tilt.u32(6, 0x12345678);
    tilt.u16(10, static_cast<uint16_t>(-2000));
    tilt.u16(12, 1000);
    tilt.u16(14, 2000);
    tilt.bytes[16] = pw::Alert;
    assert(hex(tilt.bytes, pw::frameSize) == vectors.at("tilt"));

    const uint8_t threshold[]{1, 3, 42, 0, 2, 8, 0, 0};
    assert(hex(threshold, sizeof(threshold)) == vectors.at("threshold"));
    const auto command = pw::decodeCommand(threshold, sizeof(threshold));
    assert(command.valid && command.op == pw::SetThreshold && command.token == 42 && command.value == 2050);
    assert(!pw::decodeCommand(threshold, sizeof(threshold) - 1).valid);
    const uint8_t invalid[]{2, 3, 42, 0, 2, 8, 0, 0};
    assert(!pw::decodeCommand(invalid, sizeof(invalid)).valid);

    posture::Filter filter;
    posture::Sample resting;
    resting.raw[2] = 16384;
    filter.update(resting, {}, 20);
    assert(filter.valid && !filter.moving);
    const Vec reference = filter.gravity;
    posture::Sample turned;
    turned.raw[0] = -8192;
    turned.raw[2] = 14189;
    for (uint32_t time = 40; time <= 2000; time += 20) filter.update(turned, {}, time);
    const auto angles = posture::angles(reference, filter.gravity);
    assert(angles.signedValid && std::abs(angles.deviation - 30.0f) < 1.0f);
    assert(std::abs(angles.pitch - angles.deviation) < 0.01f);
    assert(!posture::angles(reference, reference * -1.0f).signedValid);
    turned.raw[3] = 3000;
    filter.update(turned, {}, 2020);
    assert(filter.moving);

    posture::Filter gyroOnly;
    gyroOnly.update(resting, {}, 20);
    posture::Sample rotating = resting;
    rotating.raw[4] = 60 * 131;
    for (uint32_t time = 40; time <= 520; time += 20) gyroOnly.update(rotating, {}, time);
    assert(gyroOnly.moving);
    assert(std::abs(posture::angles(reference, gyroOnly.gravity).pitch - 30.0f) < 0.1f);

    posture::Classifier classifier;
    assert(classifier.update(false, false, 25, 15, 2500, 0) == pw::Unknown);
    assert(classifier.update(true, false, 25, 15, 2500, 20) == pw::Pending);
    assert(classifier.update(true, false, 10, 15, 2500, 1000) == pw::Neutral);
    assert(classifier.update(true, false, 20, 15, 2500, 1100) == pw::Pending);
    assert(classifier.update(true, true, 20, 15, 2500, 3500) == pw::Pending);   // brief motion is held
    assert(classifier.update(true, true, 20, 15, 2500, 4300) == pw::Moving);    // sustained motion resets
    assert(classifier.update(true, false, 20, 15, 2500, 4400) == pw::Moving);   // inside the settle window
    assert(classifier.update(true, false, 20, 15, 2500, 4700) == pw::Pending);  // settled: new dwell starts
    assert(classifier.update(true, false, 20, 15, 2500, 7199) == pw::Pending);
    assert(classifier.update(true, false, 20, 15, 2500, 7200) == pw::Alert);
    // A 150 ms fidget during a sustained tilt does not restart the dwell timer.
    posture::Classifier fidget;
    assert(fidget.update(true, false, 25, 15, 2500, 0) == pw::Pending);
    assert(fidget.update(true, true, 25, 15, 2500, 1000) == pw::Pending);
    assert(fidget.update(true, true, 25, 15, 2500, 1100) == pw::Pending);
    assert(fidget.update(true, false, 25, 15, 2500, 1200) == pw::Pending);
    assert(fidget.update(true, false, 25, 15, 2500, 2500) == pw::Alert);
    // Pending survives 1 degree of noise below the threshold but not 2.
    posture::Classifier noisy;
    assert(noisy.update(true, false, 16, 15, 2500, 0) == pw::Pending);
    assert(noisy.update(true, false, 14, 15, 2500, 500) == pw::Pending);
    assert(noisy.update(true, false, 13, 15, 2500, 600) == pw::Neutral);
    assert(classifier.update(true, false, 13, 15, 2500, 7500) == pw::Alert);
    assert(classifier.update(true, false, 11, 15, 2500, 7700) == pw::Neutral);
    classifier.update(true, false, 20, 15, 500, 0xffffff00);
    assert(classifier.update(true, false, 20, 15, 500, 244) == pw::Alert);
}

