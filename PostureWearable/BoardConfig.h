#pragma once
#include <Arduino.h>
#include <soc/soc_caps.h>

// -1 uses the SDA/SCL assigned by the selected Arduino board variant.
#ifndef PW_SDA0
#define PW_SDA0 -1
#endif
#ifndef PW_SCL0
#define PW_SCL0 -1
#endif
#ifndef PW_SDA1
#if defined(CONFIG_IDF_TARGET_ESP32S3)
#define PW_SDA1 17
#else
#define PW_SDA1 -1
#endif
#endif
#ifndef PW_SCL1
#if defined(CONFIG_IDF_TARGET_ESP32S3)
#define PW_SCL1 18
#else
#define PW_SCL1 -1
#endif
#endif
#ifndef PW_FLEX_MASK
#define PW_FLEX_MASK 0
#endif
#ifndef PW_BATTERY_CHANNEL
#define PW_BATTERY_CHANNEL -1
#endif
#ifndef PW_ADS1115_ADDRESS
#define PW_ADS1115_ADDRESS 0x48
#endif
#ifndef PW_BATTERY_RATIO_PERMILLE
#define PW_BATTERY_RATIO_PERMILLE 2000
#endif
#ifndef PW_BATTERY_EMPTY_MV
#define PW_BATTERY_EMPTY_MV 3300
#endif
#ifndef PW_BATTERY_FULL_MV
#define PW_BATTERY_FULL_MV 4200
#endif
#ifndef PW_PAIR_BUTTON_PIN
#define PW_PAIR_BUTTON_PIN -1
#endif
#ifndef PW_BUZZER_PIN
#define PW_BUZZER_PIN -1
#endif
#ifndef PW_WIFI_AP_ENABLED
#define PW_WIFI_AP_ENABLED 0
#endif

// Optional local alert output (default: none). Drive the gate of a logic-level MOSFET or the
// base of a transistor that switches a vibration motor or buzzer. Never connect a motor to a GPIO.
#ifndef PW_ALERT_PIN
#define PW_ALERT_PIN -1
#endif
#ifndef PW_ALERT_ACTIVE_LOW
#define PW_ALERT_ACTIVE_LOW 0
#endif

namespace board {
constexpr int sda0 = PW_SDA0 < 0 ? SDA : PW_SDA0;
constexpr int scl0 = PW_SCL0 < 0 ? SCL : PW_SCL0;
constexpr int sda1 = PW_SDA1;
constexpr int scl1 = PW_SCL1;
#if SOC_I2C_NUM >= 2
constexpr bool hasBus1 = true;
#else
constexpr bool hasBus1 = false;
#endif
constexpr bool useBus1 = sda1 >= 0 && scl1 >= 0;
static_assert((sda1 >= 0) == (scl1 >= 0), "Specify both bus 1 pins");
static_assert(!useBus1 || hasBus1, "Target has only one hardware I2C controller");
static_assert(sda0 >= 0 && scl0 >= 0 && sda0 != scl0, "Check bus 0 GPIOs");
static_assert(!useBus1 || (sda1 != scl1 && sda1 != sda0 && sda1 != scl0 &&
                            scl1 != sda0 && scl1 != scl0), "I2C buses need distinct pins");
constexpr uint32_t busHz = 100000;
constexpr uint32_t sampleMs = 20;
constexpr uint32_t streamMs = 200;
constexpr uint32_t retryMs = 2500;
constexpr int alertPin = PW_ALERT_PIN;
constexpr bool alertActiveLow = PW_ALERT_ACTIVE_LOW != 0;
constexpr int buzzerPin = PW_BUZZER_PIN, pairPin = PW_PAIR_BUTTON_PIN;
constexpr int batteryChannel = PW_BATTERY_CHANNEL;
constexpr uint8_t adcAddress = PW_ADS1115_ADDRESS;
constexpr uint8_t flexMask = PW_FLEX_MASK;
constexpr uint8_t batteryBit = batteryChannel < 0 ? 0 : (1 << batteryChannel);
constexpr uint8_t adcMask = flexMask | batteryBit;
constexpr uint16_t batteryRatioPermille = PW_BATTERY_RATIO_PERMILLE;
constexpr uint16_t batteryEmpty = PW_BATTERY_EMPTY_MV, batteryFull = PW_BATTERY_FULL_MV;
static_assert(batteryChannel >= -1 && batteryChannel <= 3 && (flexMask & 0xf0) == 0, "Invalid expansion channels");
static_assert(!(flexMask & batteryBit), "The battery input consumes its own ADS1115 channel");
static_assert(adcAddress >= 0x48 && adcAddress <= 0x4b && batteryEmpty < batteryFull, "Invalid analog configuration");
constexpr bool freePin(int pin) {
    return pin < 0 || (pin != sda0 && pin != scl0 && (!useBus1 || (pin != sda1 && pin != scl1)));
}
static_assert(freePin(alertPin) && freePin(buzzerPin) && freePin(pairPin), "An optional GPIO conflicts with an I2C pin");
static_assert(alertPin < 0 || (alertPin != buzzerPin && alertPin != pairPin), "Choose separate optional pins");
static_assert(buzzerPin < 0 || buzzerPin != pairPin, "Choose separate optional pins");
constexpr uint16_t alertPulses = 3, alertOnMs = 250, alertOffMs = 250;
constexpr uint32_t alertCooldownMs = 20000;
}

