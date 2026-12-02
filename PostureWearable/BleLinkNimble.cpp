#include <sdkconfig.h>

#if defined(CONFIG_NIMBLE_ENABLED) && !defined(CONFIG_BLUEDROID_ENABLED)

#include "BleLink.h"
#include "BoardConfig.h"
#include <atomic>
#include <freertos/queue.h>
#include <host/ble_hs.h>
#include <host/ble_store.h>
#include <host/util/util.h>
#include <nimble/nimble_port.h>
#include <nimble/nimble_port_freertos.h>
#include <services/gap/ble_svc_gap.h>
#include <services/gatt/ble_svc_gatt.h>

// Reserve controller memory before Arduino's startup releases unused Bluetooth RAM.
#if __has_include("esp32-hal-alloc-ble-mem.h")
#include "esp32-hal-alloc-ble-mem.h"
#else
extern "C" bool btInUse() { return true; }
#endif

extern "C" void ble_store_config_init();

namespace {
constexpr char name[] = "Posture Wearable";
struct Queued {
    pw::Command command;
    uint32_t session;
};
QueueHandle_t commands = nullptr;
portMUX_TYPE manifestLock = portMUX_INITIALIZER_UNLOCKED;
pw::Frame manifest(pw::Manifest);
std::atomic<uint32_t> generation{0}, subscribedSession{0};
std::atomic<uint16_t> connection{BLE_HS_CONN_HANDLE_NONE};
std::atomic<bool> ready{false};
ble_uuid_any_t serviceId{}, manifestId{}, streamId{}, controlId{};
uint16_t streamHandle;
uint8_t addressType;
ble_gatt_chr_def characteristics[4]{};
ble_gatt_svc_def services[2]{};
ble_npl_event forgetEvent;

// These fields are used only on the NimBLE host task.
ble_addr_t owner{};
bool hasOwner = false, notifyEnabled = false, forgetting = false;
uint32_t pairingAt = 0;

// Button and deferred reply handling run on the Arduino loop task.
bool forgetPending = false, buttonTracking = false, buttonHandled = false;
uint32_t forgetAt = 0, buttonAt = 0;

using AddressList = ble_addr_t[CONFIG_BT_NIMBLE_MAX_BONDS];
int getBonds(AddressList& peers) {
    int count = 0;
    const int err = ble_store_util_bonded_peers(peers, &count, CONFIG_BT_NIMBLE_MAX_BONDS);
    return err ? -1 : count;
}

bool isOwner(const ble_addr_t& peer) {
    return hasOwner && ble_addr_cmp(&owner, &peer) == 0;
}

bool secureOwner(uint16_t handle) {
    if (handle != connection || forgetting) return false;
    ble_gap_conn_desc link{};
    if (ble_gap_conn_find(handle, &link) || !link.sec_state.encrypted || !link.sec_state.bonded) return false;
    ble_store_key_sec key{};
    key.peer_addr = link.peer_id_addr;
    ble_store_value_sec saved{};
    if (ble_store_read_our_sec(&key, &saved) || !saved.sc) return false;
    if (!hasOwner) {
        // Claim the owner only after the stack has saved the first bond.
        AddressList peers{};
        if (getBonds(peers) == 1 && ble_addr_cmp(&peers[0], &link.peer_id_addr) == 0) {
            owner = peers[0];
            hasOwner = true;
        }
    }
    return isOwner(link.peer_id_addr);
}

void updateSubscription(uint16_t handle) {
    if (handle != connection) return;
    const uint32_t session = generation.load();
    const bool secure = secureOwner(handle);
    if (notifyEnabled && secure) {
        if (subscribedSession.exchange(session) != session) Serial.println("BLE encrypted stream subscribed");
    } else {
        subscribedSession = 0;
    }
}

int access(uint16_t conn, uint16_t, ble_gatt_access_ctxt* context, void*) {
    if (context->op == BLE_GATT_ACCESS_OP_READ_CHR &&
        !ble_uuid_cmp(context->chr->uuid, &manifestId.u)) {
        pw::Frame snapshot(pw::Manifest);
        portENTER_CRITICAL(&manifestLock);
        snapshot = manifest;
        portEXIT_CRITICAL(&manifestLock);
        return os_mbuf_append(context->om, snapshot.bytes, pw::frameSize)
            ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
    }
    if (context->op != BLE_GATT_ACCESS_OP_WRITE_CHR ||
        ble_uuid_cmp(context->chr->uuid, &controlId.u)) return BLE_ATT_ERR_WRITE_NOT_PERMITTED;
    const uint32_t session = generation.load();
    updateSubscription(conn);
    if (!(session & 1u) || subscribedSession != session) return BLE_ATT_ERR_INSUFFICIENT_AUTHOR;
    uint8_t bytes[pw::commandSize];
    const size_t length = OS_MBUF_PKTLEN(context->om);
    if (length != sizeof(bytes) || os_mbuf_copydata(context->om, 0, sizeof(bytes), bytes)) {
        return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    }
    const Queued queued{pw::decodeCommand(bytes, sizeof(bytes)), session};
    return xQueueSend(commands, &queued, 0) == pdTRUE ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
}

void advertise();

void forgetBonds() {
    AddressList peers{};
    const int count = getBonds(peers);
    bool cleared = count >= 0;
    for (int i = 0; i < count; ++i) {
        if (ble_store_util_delete_peer(&peers[i])) cleared = false;
    }
    if (cleared) {
        hasOwner = false;
        pairingAt = millis();
        Serial.println("BLE bond cleared. Pair again within two minutes.");
    } else {
        Serial.println("BLE bond could not be cleared. Retry with serial command b.");
    }
    forgetting = false;
}

void forgetOnHost(ble_npl_event*) {
    forgetting = true;
    subscribedSession = 0;
    const uint16_t conn = connection.load();
    if (conn == BLE_HS_CONN_HANDLE_NONE) forgetBonds();
    else if (ble_gap_terminate(conn, BLE_ERR_REM_USER_CONN_TERM)) {
        forgetting = false;
        Serial.println("BLE disconnect failed. Retry with serial command b.");
    }
}

void clearConnection() {
    if (connection.exchange(BLE_HS_CONN_HANDLE_NONE) != BLE_HS_CONN_HANDLE_NONE) ++generation;
    subscribedSession = 0;
    notifyEnabled = false;
}

int gapEvent(ble_gap_event* event, void*) {
    switch (event->type) {
        case BLE_GAP_EVENT_CONNECT: {
            if (event->connect.status) {
                advertise();
                break;
            }
            const uint16_t handle = event->connect.conn_handle;
            ble_gap_conn_desc link{};
            if (connection != BLE_HS_CONN_HANDLE_NONE || forgetting || ble_gap_conn_find(handle, &link) ||
                (hasOwner ? !isOwner(link.peer_id_addr) : millis() - pairingAt >= 120000)) {
                Serial.println("BLE connection refused: owner or pairing window required");
                ble_gap_terminate(handle, BLE_ERR_REM_USER_CONN_TERM);
                break;
            }
            connection = handle;
            ++generation;
            if (hasOwner) ble_gap_security_initiate(handle);
            break;
        }
        case BLE_GAP_EVENT_DISCONNECT:
            if (event->disconnect.conn.conn_handle == connection) clearConnection();
            if (forgetting) forgetBonds();
            if (connection == BLE_HS_CONN_HANDLE_NONE) advertise();
            break;
        case BLE_GAP_EVENT_SUBSCRIBE:
            if (event->subscribe.conn_handle == connection && event->subscribe.attr_handle == streamHandle) {
                notifyEnabled = event->subscribe.cur_notify != 0;
                updateSubscription(event->subscribe.conn_handle);
            }
            break;
        case BLE_GAP_EVENT_ENC_CHANGE:
            if (event->enc_change.conn_handle == connection) {
                if (event->enc_change.status) Serial.printf("BLE security failed (%d)\n", event->enc_change.status);
                updateSubscription(event->enc_change.conn_handle);
            }
            break;
        case BLE_GAP_EVENT_REPEAT_PAIRING:
            // Keep the stored owner key until explicitly cleared over USB or by the owner.
            return BLE_GAP_REPEAT_PAIRING_IGNORE;
    }
    return 0;
}

void advertise() {
    ble_hs_adv_fields primary{};
    primary.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    primary.uuids128 = &serviceId.u128;
    primary.num_uuids128 = 1;
    primary.uuids128_is_complete = 1;
    ble_hs_adv_fields response{};
    response.name = reinterpret_cast<const uint8_t*>(name);
    response.name_len = sizeof(name) - 1;
    response.name_is_complete = 1;
    ble_gap_adv_params options{};
    options.conn_mode = BLE_GAP_CONN_MODE_UND;
    options.disc_mode = BLE_GAP_DISC_MODE_GEN;
    if (ble_gap_adv_set_fields(&primary) || ble_gap_adv_rsp_set_fields(&response) ||
        ble_gap_adv_start(addressType, nullptr, BLE_HS_FOREVER, &options, gapEvent, nullptr)) {
        Serial.println("BLE advertising setup failed");
    } else {
        Serial.println("BLE advertising as Posture Wearable (NimBLE)");
    }
}

void onSync() {
    if (ble_hs_util_ensure_addr(0) || ble_hs_id_infer_auto(0, &addressType)) {
        Serial.println("BLE could not select a device address");
        return;
    }
    AddressList peers{};
    const int count = getBonds(peers);
    if (count < 0) {
        Serial.println("BLE could not read saved bonds");
        return;
    }
    hasOwner = count > 0;
    if (hasOwner) owner = peers[0];
    for (int i = 1; i < count; ++i) ble_store_util_delete_peer(&peers[i]);
    pairingAt = millis();
    ready = true;
    advertise();
}

void onReset(int reason) {
    ready = false;
    forgetting = false;
    clearConnection();
    Serial.printf("BLE host reset (%d)\n", reason);
}

void hostTask(void*) {
    nimble_port_run();
    nimble_port_freertos_deinit();
}
}

void bleLink::begin(const pw::Frame& initial) {
    commands = xQueueCreate(8, sizeof(Queued));
    if (!commands || nimble_port_init() != ESP_OK) {
        Serial.println("Unable to initialize NimBLE");
        return;
    }
    publishManifest(initial);
    if (board::pairPin >= 0) pinMode(board::pairPin, INPUT_PULLUP);
    ble_npl_event_init(&forgetEvent, forgetOnHost, nullptr);
    ble_hs_cfg.sync_cb = onSync;
    ble_hs_cfg.reset_cb = onReset;
    ble_hs_cfg.sm_io_cap = BLE_HS_IO_NO_INPUT_OUTPUT;
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = ble_hs_cfg.sm_our_key_dist;
    ble_store_config_init();
    ble_svc_gap_init();
    ble_svc_gatt_init();
    ble_svc_gap_device_name_set(name);

    if (ble_uuid_from_str(&serviceId, pw::service) || ble_uuid_from_str(&manifestId, pw::manifestUuid) ||
        ble_uuid_from_str(&streamId, pw::streamUuid) || ble_uuid_from_str(&controlId, pw::controlUuid)) {
        Serial.println("BLE service UUID is invalid");
        return;
    }
    characteristics[0].uuid = &manifestId.u;
    characteristics[0].access_cb = access;
    characteristics[0].flags = BLE_GATT_CHR_F_READ;
    characteristics[1].uuid = &streamId.u;
    characteristics[1].access_cb = access;
    characteristics[1].flags = BLE_GATT_CHR_F_NOTIFY | BLE_GATT_CHR_F_READ_ENC;
    characteristics[1].val_handle = &streamHandle;
    characteristics[1].min_key_size = 16;
    characteristics[2].uuid = &controlId.u;
    characteristics[2].access_cb = access;
    characteristics[2].flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC;
    characteristics[2].min_key_size = 16;
    services[0].type = BLE_GATT_SVC_TYPE_PRIMARY;
    services[0].uuid = &serviceId.u;
    services[0].characteristics = characteristics;
    if (ble_gatts_count_cfg(services) || ble_gatts_add_svcs(services)) {
        Serial.println("BLE could not register the wearable service");
        return;
    }
    nimble_port_freertos_init(hostTask);
}

void bleLink::publishManifest(const pw::Frame& frame) {
    portENTER_CRITICAL(&manifestLock);
    manifest = frame;
    portEXIT_CRITICAL(&manifestLock);
}

void bleLink::send(const pw::Frame& frame) {
    const uint16_t conn = connection.load();
    const uint32_t session = generation.load();
    if (conn == BLE_HS_CONN_HANDLE_NONE || !(session & 1u) || subscribedSession != session) return;
    if (auto* buffer = ble_hs_mbuf_from_flat(frame.bytes, pw::frameSize)) {
        ble_gatts_notify_custom(conn, streamHandle, buffer);
    }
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
    if (ready && forgetPending && now - forgetAt >= 350) {
        forgetPending = false;
        ble_npl_eventq_put(nimble_port_get_dflt_eventq(), &forgetEvent);
    }
}

void bleLink::scheduleForget() {
    forgetAt = millis();
    forgetPending = true;
}

#endif
