#include "BleLink.h"
#include <sdkconfig.h>

// Arduino ESP32 3.2.0 uses Bluedroid. NimBLE targets use BleLinkNimble.cpp.
#if defined(CONFIG_BLUEDROID_ENABLED)

#include <atomic>
#include <BLE2902.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLESecurity.h>
#include <esp_gap_ble_api.h>
#include <mbedtls/aes.h>
#include <string.h>
#include "BoardConfig.h"
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>

namespace {
struct Queued {
    pw::Command command;
    uint32_t session;
};

QueueHandle_t commands = nullptr;
BLECharacteristic* manifestChar = nullptr;
BLECharacteristic* streamChar = nullptr;
std::atomic<uint32_t> generation{0}; // Odd is connected, even is disconnected.
std::atomic<bool> restartAdvertising{false};
BLE2902* subscription = nullptr;
BLEServer* peripheral = nullptr;
std::atomic<uint16_t> connection{UINT16_MAX};
std::atomic<uint32_t> subscribedSession{0};
std::atomic<bool> hasOwner{false}, forgetting{false};
std::atomic<uint32_t> pairingAt{0};
uint32_t forgetAt = 0, buttonAt = 0;
bool forgetPending = false, buttonTracking = false, buttonHandled = false;
esp_bd_addr_t peer{}; // Only read and written on the BLE callback task.

bool pairingAllowed() { return !hasOwner && !forgetting && millis() - pairingAt.load() < 120000; }

bool readBond(esp_ble_bond_dev_t& bond) {
    int count = 1;
    return esp_ble_get_bond_device_list(&count, &bond) == ESP_OK && count == 1;
}

bool matches(const esp_ble_bond_dev_t& bond, const uint8_t* address) {
    if (!memcmp(bond.bd_addr, address, ESP_BD_ADDR_LEN)) return true;
    if (!(bond.bond_key.key_mask & ESP_BLE_ID_KEY_MASK)) return false;
    const auto& identity = bond.bond_key.pid_key;
    if (!memcmp(identity.static_addr, address, ESP_BD_ADDR_LEN)) return true;
    if ((address[0] & 0xc0) != 0x40) return false;

    // Bluetooth ah(IRK, prand). Bluedroid stores the key in Bluetooth byte order.
    uint8_t key[16], plaintext[16]{}, encrypted[16];
    for (uint8_t i = 0; i < sizeof(key); ++i) key[i] = identity.irk[15 - i];
    memcpy(plaintext + 13, address, 3);
    mbedtls_aes_context aes;
    mbedtls_aes_init(&aes);
    const bool success = mbedtls_aes_setkey_enc(&aes, key, 128) == 0 &&
        mbedtls_aes_crypt_ecb(&aes, MBEDTLS_AES_ENCRYPT, plaintext, encrypted) == 0;
    mbedtls_aes_free(&aes);
    return success && !memcmp(encrypted + 13, address + 3, 3);
}

void clearExtraBonds(bool keepOne) {
    int count = esp_ble_get_bond_device_num();
    if (count <= (keepOne ? 1 : 0) || count > 32) return;
    esp_ble_bond_dev_t bonds[32]{};
    if (esp_ble_get_bond_device_list(&count, bonds) != ESP_OK) return;
    for (int i = keepOne ? 1 : 0; i < count; ++i) esp_ble_remove_bond_device(bonds[i].bd_addr);
}

class SecurityEvents : public BLESecurityCallbacks {
    uint32_t onPassKeyRequest() override { return 0; }
    void onPassKeyNotify(uint32_t) override {}
    bool onConfirmPIN(uint32_t) override { return false; }
    bool onSecurityRequest() override { return !forgetting && (hasOwner || pairingAllowed()); }
    void onAuthenticationComplete(esp_ble_auth_cmpl_t event) override {
        // The encrypted CCCD write authorizes streaming, including bond resumes
        // where there is no new authentication-complete event.
        if (!event.success) {
            Serial.printf("BLE security failed (%u)\n", event.fail_reason);
        } else if (connection != UINT16_MAX && pairingAllowed()) {
            esp_ble_bond_dev_t bond{};
            if (readBond(bond) && matches(bond, peer)) hasOwner = true;
        }
    }
};

class ServerEvents : public BLEServerCallbacks {
    void onConnect(BLEServer* server, esp_ble_gatts_cb_param_t* event) override {
        if (connection != UINT16_MAX) {
            server->disconnect(event->connect.conn_id);
            return;
        }
        connection = event->connect.conn_id;
        memcpy(peer, event->connect.remote_bda, sizeof(peer));
        subscription->setNotifications(false);
        ++generation;
        esp_ble_bond_dev_t bond{};
        if (forgetting || (hasOwner ? !readBond(bond) || !matches(bond, peer) : !pairingAllowed())) {
            Serial.println("BLE connection refused: owner or pairing window required");
            server->disconnect(connection.load());
            return;
        }
        // Android starts initial bonding. For an existing owner, resume link encryption.
        if (hasOwner) esp_ble_set_encryption(event->connect.remote_bda, ESP_BLE_SEC_ENCRYPT);
    }
    void onDisconnect(BLEServer*, esp_ble_gatts_cb_param_t* event) override {
        if (connection != event->disconnect.conn_id) return;
        connection = UINT16_MAX;
        subscribedSession = 0;
        ++generation;
        restartAdvertising = true;
    }
};

class SubscriptionEvents : public BLEDescriptorCallbacks {
    void onWrite(BLEDescriptor*) override { authorize(); }
public:
    void authorize() {
        if (connection == UINT16_MAX || forgetting || !subscription->getNotifications()) {
            subscribedSession = 0;
            return;
        }
        esp_ble_bond_dev_t bond{};
        if (readBond(bond) && matches(bond, peer)) {
            hasOwner = true;
            subscribedSession = generation.load();
            Serial.println("BLE encrypted stream subscribed");
        } else {
            // The stack can finish recording a first bond after the descriptor write.
            // A later encrypted write can recheck the bond without requiring a reconnect.
            subscribedSession = 0;
        }
    }
};

SubscriptionEvents subscriptionEvents;

class ControlEvents : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* characteristic, esp_ble_gatts_cb_param_t* event) override {
        if (event->write.conn_id != connection || event->write.is_prep || forgetting) return;
        const auto value = characteristic->getValue();
        const uint32_t session = generation.load();
        if (!(session & 1u) || !subscription->getNotifications()) return;
        if (subscribedSession != session) subscriptionEvents.authorize();
        if (subscribedSession != session) return;
        Queued queued{pw::decodeCommand(
            reinterpret_cast<const uint8_t*>(value.c_str()), value.length()), session};
        xQueueSend(commands, &queued, 0);
    }
};

ServerEvents serverEvents;
ControlEvents controlEvents;
SecurityEvents securityEvents;
BLESecurity security;
}

void bleLink::begin(const pw::Frame& manifest) {
    commands = xQueueCreate(8, sizeof(Queued));
    if (!commands) {
        Serial.println("Unable to allocate BLE command queue");
        return;
    }
    BLEDevice::init("Posture Wearable");
    pairingAt = millis();
    if (board::pairPin >= 0) pinMode(board::pairPin, INPUT_PULLUP);
    hasOwner = esp_ble_get_bond_device_num() > 0;
    clearExtraBonds(true);
    BLEDevice::setSecurityCallbacks(&securityEvents);
    security.setAuthenticationMode(ESP_LE_AUTH_REQ_SC_BOND);
    security.setCapability(ESP_IO_CAP_NONE);
    security.setInitEncryptionKey(ESP_BLE_ENC_KEY_MASK | ESP_BLE_ID_KEY_MASK);
    security.setRespEncryptionKey(ESP_BLE_ENC_KEY_MASK | ESP_BLE_ID_KEY_MASK);
    uint8_t strict = ESP_BLE_ONLY_ACCEPT_SPECIFIED_AUTH_ENABLE;
    esp_ble_gap_set_security_param(ESP_BLE_SM_ONLY_ACCEPT_SPECIFIED_SEC_AUTH, &strict, sizeof(strict));
    auto* server = BLEDevice::createServer();
    peripheral = server;
    server->setCallbacks(&serverEvents);
    auto* service = server->createService(pw::service);
    manifestChar = service->createCharacteristic(pw::manifestUuid, BLECharacteristic::PROPERTY_READ);
    streamChar = service->createCharacteristic(pw::streamUuid, BLECharacteristic::PROPERTY_NOTIFY);
    subscription = new BLE2902();
    streamChar->setAccessPermissions(ESP_GATT_PERM_READ_ENCRYPTED);
    subscription->setAccessPermissions(ESP_GATT_PERM_READ_ENCRYPTED | ESP_GATT_PERM_WRITE_ENCRYPTED);
    subscription->setCallbacks(&subscriptionEvents);
    streamChar->addDescriptor(subscription);
    auto* control = service->createCharacteristic(pw::controlUuid, BLECharacteristic::PROPERTY_WRITE);
    control->setAccessPermissions(ESP_GATT_PERM_WRITE_ENCRYPTED);
    control->setCallbacks(&controlEvents);
    publishManifest(manifest);
    service->start();
    auto* advertising = BLEDevice::getAdvertising();
    // A 128-bit service UUID and the full name cannot share one 31-byte payload.
    BLEAdvertisementData primary;
    primary.setFlags(ESP_BLE_ADV_FLAG_GEN_DISC | ESP_BLE_ADV_FLAG_BREDR_NOT_SPT);
    primary.setCompleteServices(BLEUUID(pw::service));
    BLEAdvertisementData response;
    response.setName("Posture Wearable");
    if (advertising->setAdvertisementData(primary) && advertising->setScanResponseData(response) &&
        advertising->start()) {
        Serial.println("BLE advertising as Posture Wearable");
    } else {
        Serial.println("BLE advertising setup failed");
    }
}

void bleLink::publishManifest(const pw::Frame& frame) {
    if (manifestChar) manifestChar->setValue(const_cast<uint8_t*>(frame.bytes), pw::frameSize);
}

void bleLink::send(const pw::Frame& frame) {
    const uint32_t session = generation.load();
    if (!(session & 1u) || subscribedSession != session || forgetting) return;
    streamChar->setValue(const_cast<uint8_t*>(frame.bytes), pw::frameSize);
    streamChar->notify();
}

uint32_t bleLink::session() { return generation.load(); }

bool bleLink::receive(pw::Command& command, uint32_t& session) {
    if (!commands) return false;
    Queued queued;
    while (xQueueReceive(commands, &queued, 0) == pdTRUE) {
        if (queued.session == generation.load()) {
            command = queued.command;
            session = queued.session;
            return true;
        }
    }
    return false;
}

void bleLink::tick() {
    const uint32_t now = millis();
    if (board::pairPin >= 0 && digitalRead(board::pairPin) == LOW) {
        if (!buttonTracking) { buttonAt = now; buttonTracking = true; }
        if (!buttonHandled && now - buttonAt >= 2000) {
            buttonHandled = true;
            scheduleForget();
        }
    } else {
        buttonHandled = false;
        buttonTracking = false;
    }
    if (forgetPending && now - forgetAt >= 350) {
        forgetPending = false;
        forgetting = true;
        subscribedSession = 0;
        clearExtraBonds(false);
        if (connection != UINT16_MAX) peripheral->disconnect(connection.load());
    }
    if (forgetting && esp_ble_get_bond_device_num() == 0 && connection == UINT16_MAX) {
        pairingAt = now;
        hasOwner = false;
        forgetting = false;
        Serial.println("BLE bond cleared. Pair again within two minutes.");
    }
    if (restartAdvertising.exchange(false) && !(generation.load() & 1u)) {
        BLEDevice::startAdvertising();
    }
}

void bleLink::scheduleForget() {
    forgetAt = millis();
    forgetPending = true;
}
#elif !defined(CONFIG_NIMBLE_ENABLED)
#error "Posture Wearable needs a BLE-capable ESP32 board package with NimBLE or Bluedroid enabled."
#endif

