#pragma once
#include <stddef.h>
#include <stdint.h>

namespace pw {
constexpr uint8_t version = 1;
constexpr size_t frameSize = 20;
constexpr size_t commandSize = 8;
constexpr uint8_t sensorCount = 4;
constexpr char service[] = "449c0000-7abc-4a13-846b-4c971d33c120";
constexpr char manifestUuid[] = "449c0001-7abc-4a13-846b-4c971d33c120";
constexpr char streamUuid[] = "449c0002-7abc-4a13-846b-4c971d33c120";
constexpr char controlUuid[] = "449c0003-7abc-4a13-846b-4c971d33c120";
enum Type : uint8_t { Manifest = 1, Tilt = 2, Raw = 3, Health = 4, Result = 5, Settings = 6,
                      Settings2 = 7, Metrics = 8, Analog = 9, System = 10, Orientation = 11 };
enum Op : uint8_t { Query = 1, Calibrate = 2, SetThreshold = 3, SetDwell = 4,
    SetFeedback = 5, SelectProfile = 6, CalibrateProfile = 7, CalibrateFlexion = 8,
    SetTime = 9, SetQuietStart = 10, SetQuietEnd = 11, Identify = 12, ForgetBond = 13,
    FactoryReset = 14, Acknowledge = 15 };
enum Code : uint8_t {
    Ok = 0, Accepted = 1, Busy = 2, Invalid = 3, NoSensor = 4,
    Timeout = 5, SensorLost = 6, StorageError = 7, PoseInvalid = 8, Unsupported = 9
};
enum Posture : uint8_t { Unknown = 0, Neutral = 1, Pending = 2, Alert = 3, Moving = 4 };
constexpr int16_t absentAngle = INT16_MIN;
struct Frame {
    uint8_t bytes[frameSize]{};
    explicit Frame(Type type) {
        bytes[0] = version;
        bytes[1] = type;
    }
    void u16(size_t offset, uint16_t value) {
        bytes[offset] = static_cast<uint8_t>(value);
        bytes[offset + 1] = static_cast<uint8_t>(value >> 8);
    }
    void u32(size_t offset, uint32_t value) {
        u16(offset, static_cast<uint16_t>(value));
        u16(offset + 2, static_cast<uint16_t>(value >> 16));
    }
};
inline uint16_t u16(const uint8_t* bytes) {
    return static_cast<uint16_t>(bytes[0]) | (static_cast<uint16_t>(bytes[1]) << 8);
}
struct Command {
    uint8_t op = 0;
    uint8_t token = 0;
    uint16_t value = 0;
    bool valid = false;
};
inline Command decodeCommand(const uint8_t* data, size_t length) {
    Command cmd;
    if (length > 1) cmd.op = data[1];
    if (length > 2) cmd.token = data[2];
    if (length == commandSize) {
        cmd.value = u16(data + 4);
        cmd.valid = data[0] == version && data[3] == 0 && data[6] == 0 && data[7] == 0;
    }
    return cmd;
}
}

