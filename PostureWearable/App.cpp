#include "BleLink.h"
#include "CombinedPosture.h"
#include "Feedback.h"
#include "Wearable.h"
#include "LocalWifi.h"
#include <esp_system.h>
#include <esp_task_wdt.h>
#include <esp_timer.h>
#include <freertos/queue.h>
#include <string.h>

namespace {
struct Request { pw::Command command; uint32_t session; };
struct Reply { pw::Frame frame{pw::Result}; uint32_t session = 0; };
struct Snapshot {
    pw::Frame manifest{pw::Manifest}, settings{pw::Settings}, extra{pw::Settings2};
    pw::Frame analog{pw::Analog}, system{pw::System};
    pw::Frame fusion{static_cast<pw::Type>(12)}, activity{static_cast<pw::Type>(13)};
    pw::Frame tilt[4]{pw::Frame(pw::Tilt), pw::Frame(pw::Tilt), pw::Frame(pw::Tilt), pw::Frame(pw::Tilt)};
    pw::Frame raw[4]{pw::Frame(pw::Raw), pw::Frame(pw::Raw), pw::Frame(pw::Raw), pw::Frame(pw::Raw)};
    pw::Frame health[4]{pw::Frame(pw::Health), pw::Frame(pw::Health), pw::Frame(pw::Health), pw::Frame(pw::Health)};
    pw::Frame metrics[4]{pw::Frame(pw::Metrics), pw::Frame(pw::Metrics), pw::Frame(pw::Metrics), pw::Frame(pw::Metrics)};
    pw::Frame orientation[4]{pw::Frame(pw::Orientation), pw::Frame(pw::Orientation),
                             pw::Frame(pw::Orientation), pw::Frame(pw::Orientation)};
};
Wearable wearable;
CombinedPosture combined;
Feedback vibration;
Feedback buzzer(board::buzzerPin, false);
QueueHandle_t requests, replies, snapshots;
uint32_t bootCount = 0;
uint32_t calibrationSession = 0, identifyAt = 0;
bool identifying = false;
uint32_t lastStream = 0, lastHealth = 0, lastStatus = 0;
uint8_t nextHealth = 0, nextStreamSlot = pw::sensorCount;
pw::Frame previousManifest(pw::Manifest);
Snapshot streamSnapshot;

void reply(const Request& request, pw::Code code) {
    Reply msg;
    msg.session = request.session;
    msg.frame.bytes[2] = request.command.op;
    msg.frame.bytes[3] = request.command.token;
    msg.frame.bytes[4] = code;
    xQueueSend(replies, &msg, 0);
}

void handle(const Request& request, uint32_t now) {
    const auto cmd = request.command;
    if (!cmd.valid) return reply(request, pw::Invalid);
    if (cmd.op >= 16 && cmd.op <= 19) return reply(request, combined.configure(cmd.op, cmd.value));
    if (cmd.op == pw::Calibrate || cmd.op == pw::CalibrateProfile || cmd.op == pw::CalibrateFlexion) {
        if (cmd.op == pw::Calibrate) {
            if (cmd.value) return reply(request, pw::Invalid);
            wearable.startCalibration(cmd.token, now);
        } else {
            wearable.startTraining(cmd.op, cmd.token, cmd.value, now);
        }
        Reply msg;
        if (wearable.takeResult(msg.frame)) {
            if (msg.frame.bytes[4] == pw::Accepted) calibrationSession = request.session;
            msg.session = request.session;
            xQueueSend(replies, &msg, 0);
        }
        return;
    }
    if (cmd.op == pw::Identify) {
        if (cmd.value) return reply(request, pw::Invalid);
        if (board::alertPin < 0 && board::buzzerPin < 0) return reply(request, pw::Unsupported);
        identifying = true;
        identifyAt = now;
        return reply(request, pw::Ok);
    }
    const auto result = cmd.op == pw::SetThreshold || cmd.op == pw::SetDwell
        ? wearable.setSetting(cmd.op, cmd.value) : wearable.configure(cmd.op, cmd.value, now);
    reply(request, result);
}

void acquisition(void*) {
    wearable.begin();
    combined.begin();
    vibration.begin();
    buzzer.begin();
    if (esp_task_wdt_status(nullptr) == ESP_ERR_INVALID_STATE) {
        const esp_task_wdt_config_t config{5000, 0, true};
        esp_task_wdt_init(&config);
    }
    const bool watched = esp_task_wdt_add(nullptr) == ESP_OK;
    TickType_t scheduled = xTaskGetTickCount();
    const auto period = pdMS_TO_TICKS(board::sampleMs);
    uint32_t previous = 0, overruns = 0;
    Snapshot snapshot;
    for (;;) {
        const uint32_t now = uint64_t(esp_timer_get_time()) / 1000;
        if (previous && now - previous > board::sampleMs + 15) ++overruns;
        previous = now;
        wearable.sample(now);
        Reply terminal;
        if (wearable.takeResult(terminal.frame)) {
            terminal.session = calibrationSession;
            xQueueSend(replies, &terminal, 0);
        }
        Request request;
        if (xQueueReceive(requests, &request, 0) == pdTRUE) handle(request, now);
        combined.update(wearable, now);
        bool alert = combined.state == pw::Alert;
        for (uint8_t i = 0; i < pw::sensorCount; ++i) {
            snapshot.tilt[i] = wearable.tilt(i);
            snapshot.raw[i] = wearable.raw(i);
            snapshot.health[i] = wearable.health(i);
            snapshot.metrics[i] = wearable.metrics(i);
            snapshot.orientation[i] = wearable.orientation(i);
            snapshot.tilt[i].bytes[16] = combined.state;
        }
        if (identifying && now - identifyAt >= 2000) identifying = false;
        if (identifying) {
            vibration.identify((now - identifyAt) % 400 < 150);
            buzzer.identify(board::alertPin < 0 && (now - identifyAt) % 400 < 150);
        } else {
            vibration.update(alert && wearable.feedbackAllowed(1, now), now);
            buzzer.update(alert && wearable.feedbackAllowed(2, now), now);
        }
        snapshot.fusion = combined.status();
        snapshot.activity = combined.activity();
        snapshot.manifest = wearable.manifest();
        snapshot.settings = wearable.settings();
        snapshot.extra = wearable.settings2();
        snapshot.analog = wearable.analog();
        snapshot.system.bytes[2] = esp_reset_reason();
        snapshot.system.bytes[3] = watched;
        snapshot.system.u32(4, bootCount);
        snapshot.system.u32(8, ESP.getFreeHeap());
        snapshot.system.u32(12, overruns);
        snapshot.system.u32(16, now);
        xQueueOverwrite(snapshots, &snapshot);
        if (watched) esp_task_wdt_reset();
        // Resynchronize after overruns. Do not issue catch-up I2C reads.
        if (xTaskGetTickCount() - scheduled > period) scheduled = xTaskGetTickCount();
        vTaskDelayUntil(&scheduled, period);
    }
}

void sendStatus(const Snapshot& snapshot) {
    bleLink::send(snapshot.manifest);
    bleLink::send(snapshot.settings);
    bleLink::send(snapshot.extra);
}
}

void setup() {
    Serial.begin(115200);
    Preferences diagnostics;
    if (diagnostics.begin("posture-diag", false)) {
        bootCount = diagnostics.getUInt("boots", 0) + 1;
        diagnostics.putUInt("boots", bootCount);
        diagnostics.end();
    }
    requests = xQueueCreate(8, sizeof(Request));
    replies = xQueueCreate(8, sizeof(Reply));
    snapshots = xQueueCreate(1, sizeof(Snapshot));
    if (!requests || !replies || !snapshots ||
        xTaskCreate(acquisition, "posture-imu", 8192, nullptr, 3, nullptr) != pdPASS) {
        Serial.println("Could not start acquisition");
        return;
    }
    Snapshot first;
    if (xQueuePeek(snapshots, &first, pdMS_TO_TICKS(500)) == pdTRUE) previousManifest = first.manifest;
    bleLink::begin(previousManifest);
    Serial.println("c neutral, s status, b clear BLE bond");
}

void loop() {
    Snapshot snapshot;
    if (!snapshots || xQueuePeek(snapshots, &snapshot, 0) != pdTRUE) {
        delay(10);
        return;
    }
    const uint32_t now = millis();
    bleLink::tick();
    localWifi::tick(snapshot.manifest, snapshot.tilt, snapshot.system);
    Request request{};
    if (Serial.available()) {
        const int key = Serial.read();
        if (key == 'c') {
            request.command.op = pw::Calibrate;
            request.command.valid = true;
            xQueueSend(requests, &request, 0);
        } else if (key == 's') {
            Serial.printf("Slot masks: configured 0x%X, detected 0x%X, sampling 0x%X, calibrated 0x%X, faults 0x%X\n",
                snapshot.manifest.bytes[5], snapshot.manifest.bytes[6], snapshot.manifest.bytes[7],
                snapshot.manifest.bytes[8], snapshot.manifest.bytes[9]);
        } else if (key == 'b') {
            bleLink::scheduleForget();
        } else if (key == 'w') {
            localWifi::toggle();
        }
    }
    if (bleLink::receive(request.command, request.session)) {
        if (request.command.valid && request.command.op == pw::Query && !request.command.value) {
            sendStatus(snapshot);
            reply(request, pw::Ok);
        } else if (request.command.valid && request.command.op == pw::ForgetBond) {
            reply(request, request.command.value == 0xA55A ? pw::Ok : pw::Invalid);
            if (request.command.value == 0xA55A) bleLink::scheduleForget();
        } else if (xQueueSend(requests, &request, 0) != pdTRUE) {
            reply(request, pw::Busy);
        }
    }
    Reply response;
    while (xQueueReceive(replies, &response, 0) == pdTRUE) {
        if (!response.session) {
            Serial.printf("Command %u result %u\n", response.frame.bytes[2], response.frame.bytes[4]);
        } else if (response.session == bleLink::session()) {
            bleLink::send(response.frame);
        }
    }
    if (memcmp(snapshot.manifest.bytes, previousManifest.bytes, pw::frameSize)) {
        previousManifest = snapshot.manifest;
        bleLink::publishManifest(previousManifest);
        bleLink::send(previousManifest);
    }
    if (now - lastStream >= board::streamMs) {
        lastStream = now;
        nextStreamSlot = 0;
        streamSnapshot = snapshot;
    }
    // Spread slot data across loop iterations so a four-IMU burst leaves
    // room for calibration replies and other status notifications.
    if (nextStreamSlot < pw::sensorCount) {
        const uint8_t i = nextStreamSlot++;
        if (streamSnapshot.manifest.bytes[7] & (1 << i)) {
            bleLink::send(streamSnapshot.tilt[i]);
            bleLink::send(streamSnapshot.orientation[i]);
            bleLink::send(streamSnapshot.metrics[i]);
        }
    }
    if (now - lastHealth >= 250) {
        lastHealth = now;
        bleLink::send(snapshot.health[nextHealth]);
        if (snapshot.manifest.bytes[7] & (1 << nextHealth)) bleLink::send(snapshot.raw[nextHealth]);
        nextHealth = (nextHealth + 1) % pw::sensorCount;
    }
    if (now - lastStatus >= 1000) {
        lastStatus = now;
        sendStatus(snapshot);
        bleLink::send(snapshot.analog);
        bleLink::send(snapshot.system);
        bleLink::send(snapshot.fusion);
        bleLink::send(snapshot.activity);
    }
    delay(5);
}
