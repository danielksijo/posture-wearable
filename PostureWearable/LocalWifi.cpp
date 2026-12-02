#include "BoardConfig.h"
#include "LocalWifi.h"

#if PW_WIFI_AP_ENABLED
#include <WiFi.h>
#include <WebServer.h>
#include <esp_random.h>

namespace {
WebServer server(80);
bool active = false;
bool routes = false;
uint32_t started = 0;
String report;

void stop() {
    server.stop();
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_OFF);
    active = false;
}
}
#endif

void localWifi::toggle() {
#if PW_WIFI_AP_ENABLED
    if (active) return stop();
    char pass[21];
    snprintf(pass, sizeof(pass), "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
    WiFi.mode(WIFI_AP);
    if (!WiFi.softAP("PostureWearable-Bench", pass, 1, false, 1)) {
        WiFi.mode(WIFI_OFF);
        Serial.println("Bench access point could not start");
        return;
    }
    if (!routes) {
        server.on("/status", HTTP_GET, []() { server.send(200, "application/json", report); });
        routes = true;
    }
    server.begin();
    active = true;
    started = millis();
    Serial.printf("Bench Wi-Fi password %s · status http://%s/status · closes after 5 minutes\n",
        pass, WiFi.softAPIP().toString().c_str());
#else
    Serial.println("Bench Wi-Fi is disabled in this build");
#endif
}

void localWifi::tick(const pw::Frame& caps, const pw::Frame (&tilt)[4], const pw::Frame& system) {
#if PW_WIFI_AP_ENABLED
    if (!active) return;
    const auto now = millis();
    if (now - started >= 300000) return stop();
    static uint32_t last = 0;
    if (now - last >= 200 || report.isEmpty()) {
        last = now;
        report = "{\"protocol\":1,\"activeMask\":";
        report += String(caps.bytes[7]);
        report += ",\"resetReason\":";
        report += String(system.bytes[2]);
        report += ",\"sensors\":[";
        bool more = false;
        for (uint8_t slot = 0; slot < pw::sensorCount; ++slot) {
            if (!(caps.bytes[7] & (1 << slot))) continue;
            if (more) report += ',';
            more = true;
            report += "{\"slot\":";
            report += String(slot + 1);
            report += ",\"state\":";
            report += String(tilt[slot].bytes[16]);
            report += "}";
        }
        report += "]}";
    }
    server.handleClient();
#else
    (void)caps;
    (void)tilt;
    (void)system;
#endif
}
