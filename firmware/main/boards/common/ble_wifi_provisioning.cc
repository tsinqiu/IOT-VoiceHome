/**
 * @file ble_wifi_provisioning.cc
 *
 * NimBLE GATT 配网：RX 收 JSON 命令，TX Notify 回包。实现尽量自成一体，仅通过
 * WifiManager / SsidManager 与现有 WiFi 栈对接。
 */

#include "ble_wifi_provisioning.h"

#include <cJSON.h>
#include <cstring>
#include <mutex>

#include <esp_app_desc.h>
#include <esp_bt.h>
#include <esp_log.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <nimble/nimble_port.h>
#include <nimble/nimble_port_freertos.h>

#include "host/ble_gap.h"
#include "host/ble_gatt.h"
#include "host/ble_hs.h"
#include "host/ble_hs_id.h"
#include "host/ble_uuid.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

#include "ssid_manager.h"
#include "system_info.h"
#include "wifi_manager.h"
#include "settings.h"
#include "ota.h"

static const char* TAG = "BLE_PROV";

/* 128-bit UUIDs（与 BLE_APP_WORKFLOW.md 附录一致；App 端请使用同一套） */
static const ble_uuid128_t k_svc_uuid =
    BLE_UUID128_INIT(0xb4, 0xc5, 0x55, 0x93, 0xaa, 0x52, 0x2f, 0x4d, 0x9d, 0x0e, 0x5f, 0x2a, 0x7e, 0x2e, 0x3d,
                     0x01);
static const ble_uuid128_t k_chr_rx_uuid =
    BLE_UUID128_INIT(0xb4, 0xc5, 0x55, 0x93, 0xaa, 0x52, 0x2f, 0x4d, 0x9d, 0x0e, 0x5f, 0x2a, 0x7e, 0x2e, 0x3d,
                     0x02);
static const ble_uuid128_t k_chr_tx_uuid =
    BLE_UUID128_INIT(0xb4, 0xc5, 0x55, 0x93, 0xaa, 0x52, 0x2f, 0x4d, 0x9d, 0x0e, 0x5f, 0x2a, 0x7e, 0x2e, 0x3d,
                     0x03);
static const ble_uuid128_t k_chr_info_uuid =
    BLE_UUID128_INIT(0xb4, 0xc5, 0x55, 0x93, 0xaa, 0x52, 0x2f, 0x4d, 0x9d, 0x0e, 0x5f, 0x2a, 0x7e, 0x2e, 0x3d,
                     0x04);

extern "C" {
void ble_store_config_init(void);
}

static std::mutex s_state_mu;
static bool s_started = false;
/** true：仅 nimble_port_init（无 esp_bt_controller_*），停机时不走 esp_nimble_deinit */
static bool s_nimble_port_only = false;
static uint16_t s_conn_handle = BLE_HS_CONN_HANDLE_NONE;
static uint16_t s_tx_chr_val_handle = 0;
static uint8_t s_own_addr_type = BLE_OWN_ADDR_PUBLIC;
static char s_adv_name[32] = "Xiaozhi";

static int OnGapEvent(struct ble_gap_event* event, void* arg);
static void OnReset(int reason);
static void OnSync(void);
static void HostTask(void* param);
static void GattRegisterCb(struct ble_gatt_register_ctxt* ctxt, void* arg);
static int GattAccess(uint16_t conn_handle, uint16_t attr_handle, struct ble_gatt_access_ctxt* ctxt, void* arg);

static int SendJsonNotify(const char* json);

static void StartAdvertising(void);
static void HandleRxJson(const char* json);

struct WifiApplyParam {
    int req_id = 0;
    std::string ssid;
    std::string password;
    std::string ota_url;
};

static void WifiApplyTask(void* arg) {
    auto* p = static_cast<WifiApplyParam*>(arg);
    ESP_LOGI(TAG, "[BLE_PROV] WiFi task: ssid_len=%u pwd_len=%u req_id=%d", (unsigned)p->ssid.size(),
             (unsigned)p->password.size(), p->req_id);

    auto& wm = WifiManager::GetInstance();
    if (!wm.IsInitialized()) {
        ESP_LOGE(TAG, "[BLE_PROV] WifiManager not initialized");
        char buf[160];
        snprintf(buf, sizeof(buf),
                 "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"NOT_READY\","
                 "\"message\":\"wifi not initialized\"}}",
                 p->req_id);
        SendJsonNotify(buf);
        delete p;
        vTaskDelete(nullptr);
        return;
    }

    SsidManager::GetInstance().AddSsid(p->ssid, p->password);
    ESP_LOGI(TAG, "[BLE_PROV] credentials saved to NVS (SsidManager)");
    if (!p->ota_url.empty()) {
        Settings wifi_settings("wifi", true);
        wifi_settings.SetString("ota_url", p->ota_url);
        ESP_LOGI(TAG, "[BLE_PROV] ota_url saved: %s", p->ota_url.c_str());
    }

    /**
     * 策略：
     * 1) 先停止 BLE 释放 PSRAM，避免 BLE+WiFi STA 并发导致内存不足 auth 超时；
     * 2) 尝试 WiFi STA 连接；
     * 3) 若成功，BLE 已关，App 端通过设备消失判定配网完成；
     * 4) 若超时，重新启动 BLE 并推送错误，方便 App 改密重试（不再开 AP 兜底导致 OOM 崩溃）。
     */
    // 先关 BLE 释放内存，否则 BLE + WiFi STA 同时运行 PSRAM 不够，导致 auth 超时
    BleWifiProvisioningStop();
    ESP_LOGI(TAG, "[BLE_PROV] BLE stopped to free memory for WiFi connection");

    const bool was_config_mode = wm.IsConfigMode();
    if (was_config_mode) {
        /**
         * 处于 AP 配网模式时，StopConfigAp() 会触发 WifiBoard::WifiConfigModeExit，
         * 后者会统一执行 TryWifiConnect()->StartStation()。
         * 这里不能再 Stop/Start Station，否则会把刚启动的连接流程打断。
         */
        ESP_LOGI(TAG, "[BLE_PROV] AP config mode active, stop AP and let WifiBoard start STA");
        wm.StopConfigAp();
    } else {
        wm.StopStation();
        vTaskDelay(pdMS_TO_TICKS(400));
        ESP_LOGI(TAG, "[BLE_PROV] StartStation() after BLE provisioning write");
        wm.StartStation();
    }

    const int step_ms = 250;
#if defined(CONFIG_SOC_WIFI_SUPPORT_5G) && CONFIG_SOC_WIFI_SUPPORT_5G
    const int max_wait_ms = 25000;
#else
    const int max_wait_ms = 15000;
#endif
    int waited = 0;
    while (waited < max_wait_ms) {
        if (wm.IsConnected() && !wm.GetIpAddress().empty()) {
            std::string ip = wm.GetIpAddress();
            ESP_LOGI(TAG, "[BLE_PROV] connected, ip=%s (BLE already stopped, WiFi OK)", ip.c_str());
            // BLE 已在 WiFi 连接前关闭，App 端通过 BLE 设备消失判断配网成功
            delete p;
            vTaskDelete(nullptr);
            return;
        }
        vTaskDelay(pdMS_TO_TICKS(step_ms));
        waited += step_ms;
    }

    ESP_LOGW(TAG, "[BLE_PROV] connection timeout after %d ms", max_wait_ms);
    // 重新启动 BLE，让 App 可以重试（修改密码后再次发送）
    BleWifiProvisioningStart();
    char buf[192];
    snprintf(buf, sizeof(buf),
             "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"WIFI_TIMEOUT\","
             "\"message\":\"connect or DHCP timeout\"}}",
             p->req_id);
    SendJsonNotify(buf);
    /* 失败（含密码错误/超时）不关 BLE，便于 App 改密重试；仅在上方成功分支 BleWifiProvisioningStop()。
     * 注意：不能在此处开 AP 兜底，BLE+WiFi STA+WiFi AP 三者同时运行会 OOM 导致芯片崩溃。 */
    delete p;
    vTaskDelete(nullptr);
}

static int SendJsonNotify(const char* json) {
    if (s_conn_handle == BLE_HS_CONN_HANDLE_NONE || s_tx_chr_val_handle == 0) {
        ESP_LOGW(TAG, "[BLE_PROV] skip notify (no connection or handle)");
        return -1;
    }
    size_t len = strlen(json);
    ESP_LOGI(TAG, "[BLE_PROV] TX notify len=%u: %s", (unsigned)len, json);
    struct os_mbuf* om = ble_hs_mbuf_from_flat(json, len);
    if (!om) {
        return BLE_ATT_ERR_INSUFFICIENT_RES;
    }
    int rc = ble_gatts_notify_custom(s_conn_handle, s_tx_chr_val_handle, om);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] ble_gatts_notify_custom failed rc=%d", rc);
    }
    return rc;
}

static std::string BuildInfoJson(int req_id) {
    const esp_app_desc_t* app = esp_app_get_description();
    std::string mac = SystemInfo::GetMacAddress();
    char buf[384];
    snprintf(buf, sizeof(buf),
             "{\"v\":1,\"req_id\":%d,\"ok\":true,\"type\":\"device_info\",\"payload\":{\"version\":\"%s\","
             "\"mac\":\"%s\",\"board\":\"" BOARD_NAME "\"}}",
             req_id, app ? app->version : "?", mac.c_str());
    return std::string(buf);
}

static void HandleRxJson(const char* json) {
    ESP_LOGI(TAG, "[BLE_PROV] RX json: %s", json);
    cJSON* root = cJSON_Parse(json);
    if (!root) {
        SendJsonNotify(
            "{\"v\":1,\"req_id\":0,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"BAD_JSON\","
            "\"message\":\"parse failed\"}}");
        return;
    }

    cJSON* j_req = cJSON_GetObjectItem(root, "req_id");
    int req_id = j_req && cJSON_IsNumber(j_req) ? j_req->valueint : 0;
    cJSON* j_type = cJSON_GetObjectItem(root, "type");
    const char* type = j_type && cJSON_IsString(j_type) ? j_type->valuestring : "";

    if (strcmp(type, "get_info") == 0) {
        std::string out = BuildInfoJson(req_id);
        SendJsonNotify(out.c_str());
        cJSON_Delete(root);
        return;
    }

    if (strcmp(type, "set_wifi") == 0) {
        cJSON* pl = cJSON_GetObjectItem(root, "payload");
        if (!pl) {
            char buf[180];
            snprintf(buf, sizeof(buf),
                     "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"BAD_REQUEST\","
                     "\"message\":\"missing payload\"}}",
                     req_id);
            SendJsonNotify(buf);
            cJSON_Delete(root);
            return;
        }
        cJSON* js = cJSON_GetObjectItem(pl, "ssid");
        cJSON* jp = cJSON_GetObjectItem(pl, "password");
        cJSON* jo = cJSON_GetObjectItem(pl, "ota_url");
        if (!js || !cJSON_IsString(js) || !jp || !cJSON_IsString(jp)) {
            char buf[180];
            snprintf(buf, sizeof(buf),
                     "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"BAD_REQUEST\","
                     "\"message\":\"ssid/password must be strings\"}}",
                     req_id);
            SendJsonNotify(buf);
            cJSON_Delete(root);
            return;
        }
        const char* ssid = js->valuestring;
        const char* pwd = jp->valuestring;
        size_t ssid_len = strlen(ssid);
        size_t pwd_len = strlen(pwd);
        if (ssid_len == 0 || ssid_len > 32 || pwd_len > 64) {
            char buf[200];
            snprintf(buf, sizeof(buf),
                     "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"BAD_CREDENTIALS\","
                     "\"message\":\"ssid or password length invalid\"}}",
                     req_id);
            SendJsonNotify(buf);
            cJSON_Delete(root);
            return;
        }

        auto* param = new WifiApplyParam;
        param->req_id = req_id;
        param->ssid = ssid;
        param->password = pwd;
        if (jo && cJSON_IsString(jo) && jo->valuestring) {
            std::string ota_url = jo->valuestring;
            if (!ota_url.empty() && ota_url.size() <= 256) {
                param->ota_url = ota_url;
            }
        }
        if (xTaskCreate(WifiApplyTask, "ble_wifi_apply", 4096, param, 5, nullptr) != pdPASS) {
            ESP_LOGE(TAG, "[BLE_PROV] xTaskCreate failed");
            char buf[160];
            snprintf(buf, sizeof(buf),
                     "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"NO_MEM\","
                     "\"message\":\"task create failed\"}}",
                     req_id);
            SendJsonNotify(buf);
            delete param;
        }
        cJSON_Delete(root);
        return;
    }

    char buf[160];
    snprintf(buf, sizeof(buf),
             "{\"v\":1,\"req_id\":%d,\"ok\":false,\"type\":\"error\",\"error\":{\"code\":\"UNKNOWN_CMD\","
             "\"message\":\"unsupported type\"}}",
             req_id);
    SendJsonNotify(buf);
    cJSON_Delete(root);
}

static int GattSvrWriteRaw(struct os_mbuf* om, char* out, uint16_t out_cap, uint16_t* out_len) {
    uint16_t om_len = OS_MBUF_PKTLEN(om);
    if (om_len == 0 || om_len >= out_cap) {
        return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    }
    int rc = ble_hs_mbuf_to_flat(om, out, out_cap - 1, out_len);
    if (rc != 0) {
        return BLE_ATT_ERR_UNLIKELY;
    }
    out[*out_len] = '\0';
    return 0;
}

static int GattAccess(uint16_t conn_handle, uint16_t attr_handle, struct ble_gatt_access_ctxt* ctxt, void* arg) {
    (void)conn_handle;
    (void)attr_handle;
    (void)arg;

    if (!ctxt->chr) {
        return BLE_ATT_ERR_UNLIKELY;
    }
    const ble_uuid_t* uuid = ctxt->chr->uuid;

    switch (ctxt->op) {
        case BLE_GATT_ACCESS_OP_READ_CHR:
            if (ble_uuid_cmp(uuid, &k_chr_info_uuid.u) == 0) {
                std::string info = BuildInfoJson(0);
                ESP_LOGI(TAG, "[BLE_PROV] INFO read: %s", info.c_str());
                return os_mbuf_append(ctxt->om, info.data(), info.size()) == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
            }
            if (ble_uuid_cmp(uuid, &k_chr_tx_uuid.u) == 0) {
                return 0;
            }
            return BLE_ATT_ERR_UNLIKELY;

        case BLE_GATT_ACCESS_OP_WRITE_CHR:
            if (ble_uuid_cmp(uuid, &k_chr_tx_uuid.u) == 0) {
                return BLE_ATT_ERR_UNLIKELY;
            }
            if (ble_uuid_cmp(uuid, &k_chr_rx_uuid.u) == 0) {
                char buf[512];
                uint16_t len = 0;
                int rc = GattSvrWriteRaw(ctxt->om, buf, sizeof(buf), &len);
                if (rc != 0) {
                    ESP_LOGW(TAG, "[BLE_PROV] RX write decode err=%d", rc);
                    return rc;
                }
                HandleRxJson(buf);
                return 0;
            }
            return BLE_ATT_ERR_UNLIKELY;

        default:
            return BLE_ATT_ERR_UNLIKELY;
    }
}

static const struct ble_gatt_svc_def k_svcs[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &k_svc_uuid.u,
        .characteristics =
            (struct ble_gatt_chr_def[]){
                {
                    .uuid = &k_chr_rx_uuid.u,
                    .access_cb = GattAccess,
                    .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP,
                },
                {
                    .uuid = &k_chr_tx_uuid.u,
                    .access_cb = GattAccess,
                    .flags = BLE_GATT_CHR_F_NOTIFY,
                    .val_handle = &s_tx_chr_val_handle,
                },
                {
                    .uuid = &k_chr_info_uuid.u,
                    .access_cb = GattAccess,
                    .flags = BLE_GATT_CHR_F_READ,
                },
                {
                    0,
                },
            },
    },
    {
        0,
    },
};

static void GattRegisterCb(struct ble_gatt_register_ctxt* ctxt, void* arg) {
    (void)arg;
    char buf[BLE_UUID_STR_LEN];
    switch (ctxt->op) {
        case BLE_GATT_REGISTER_OP_SVC:
            ESP_LOGI(TAG, "[BLE_PROV] registered svc %s handle=%d", ble_uuid_to_str(ctxt->svc.svc_def->uuid, buf),
                     ctxt->svc.handle);
            break;
        case BLE_GATT_REGISTER_OP_CHR:
            ESP_LOGI(TAG, "[BLE_PROV] registered chr %s def=%d val=%d", ble_uuid_to_str(ctxt->chr.chr_def->uuid, buf),
                     ctxt->chr.def_handle, ctxt->chr.val_handle);
            break;
        default:
            break;
    }
}

static int BleProvGattInit(void) {
    ble_svc_gap_init();
    ble_svc_gatt_init();
    int rc = ble_gatts_count_cfg(k_svcs);
    if (rc != 0) {
        return rc;
    }
    return ble_gatts_add_svcs(k_svcs);
}

static void StartAdvertising(void) {
    /*
     * 传统广播 AD 最多 31 字节。flags + TX power + 完整 128-bit UUID + 设备名会超限（rc=EINVAL）。
     * 主广播只放一些 flags + Service UUID；设备名放到 Scan Response（ble_gap_adv_rsp_set_fields，≤31 字节）。
     */
    struct ble_hs_adv_fields adv_fields;
    memset(&adv_fields, 0, sizeof(adv_fields));
    adv_fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    adv_fields.uuids128 = &k_svc_uuid;
    adv_fields.num_uuids128 = 1;
    adv_fields.uuids128_is_complete = 1;

    int rc = ble_gap_adv_set_fields(&adv_fields);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] ble_gap_adv_set_fields failed rc=%d", rc);
        return;
    }

    struct ble_hs_adv_fields sr_fields;
    memset(&sr_fields, 0, sizeof(sr_fields));
    sr_fields.name = (uint8_t*)s_adv_name;
    sr_fields.name_len = strlen(s_adv_name);
    sr_fields.name_is_complete = 1;
    rc = ble_gap_adv_rsp_set_fields(&sr_fields);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] ble_gap_adv_rsp_set_fields failed rc=%d", rc);
        return;
    }

    struct ble_gap_adv_params adv_params;
    memset(&adv_params, 0, sizeof(adv_params));
    adv_params.conn_mode = BLE_GAP_CONN_MODE_UND;
    adv_params.disc_mode = BLE_GAP_DISC_MODE_GEN;
    rc = ble_gap_adv_start(s_own_addr_type, nullptr, BLE_HS_FOREVER, &adv_params, OnGapEvent, nullptr);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] ble_gap_adv_start failed rc=%d", rc);
    } else {
        ESP_LOGI(TAG, "[BLE_PROV] advertising started (connectable)");
    }
}

static int OnGapEvent(struct ble_gap_event* event, void* arg) {
    (void)arg;
    switch (event->type) {
        case BLE_GAP_EVENT_CONNECT:
            ESP_LOGI(TAG, "[BLE_PROV] CONNECT status=%d handle=%d", event->connect.status,
                     event->connect.conn_handle);
            if (event->connect.status == 0) {
                s_conn_handle = event->connect.conn_handle;
            } else {
                s_conn_handle = BLE_HS_CONN_HANDLE_NONE;
                StartAdvertising();
            }
            return 0;
        case BLE_GAP_EVENT_DISCONNECT:
            ESP_LOGI(TAG, "[BLE_PROV] disconnect reason=%d", event->disconnect.reason);
            s_conn_handle = BLE_HS_CONN_HANDLE_NONE;
            StartAdvertising();
            return 0;

        case BLE_GAP_EVENT_MTU:
            ESP_LOGI(TAG, "[BLE_PROV] MTU=%d", event->mtu.value);
            return 0;

        default:
            return 0;
    }
}

static void OnReset(int reason) {
    ESP_LOGE(TAG, "[BLE_PROV] NimBLE reset reason=%d", reason);
}

static void OnSync(void) {
    int rc = ble_hs_util_ensure_addr(0);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] ensure_addr failed rc=%d", rc);
        return;
    }
    rc = ble_hs_id_infer_auto(0, &s_own_addr_type);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] infer addr rc=%d", rc);
        return;
    }
    uint8_t addr[6] = {0};
    ble_hs_id_copy_addr(s_own_addr_type, addr, nullptr);
    ESP_LOGI(TAG, "[BLE_PROV] addr_type=%u %02x:%02x:%02x:%02x:%02x:%02x", s_own_addr_type, addr[5], addr[4], addr[3],
             addr[2], addr[1], addr[0]);

    snprintf(s_adv_name, sizeof(s_adv_name), "Xz-%02X%02X", addr[1], addr[0]);
    rc = ble_svc_gap_device_name_set(s_adv_name);
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] device_name_set rc=%d", rc);
    }
    ESP_LOGI(TAG, "[BLE_PROV] GAP / adv name: %s", s_adv_name);

    StartAdvertising();
}

static void HostTask(void* param) {
    (void)param;
    ESP_LOGI(TAG, "[BLE_PROV] NimBLE host task run");
    nimble_port_run();
    nimble_port_freertos_deinit();
}

esp_err_t BleWifiProvisioningStart(void) {
    std::lock_guard<std::mutex> lock(s_state_mu);
    if (s_started) {
        ESP_LOGW(TAG, "[BLE_PROV] already active");
        return ESP_OK;
    }

    ESP_LOGI(TAG, "[BLE_PROV] BleWifiProvisioningStart()");

#if CONFIG_BT_CONTROLLER_ENABLED || !CONFIG_BT_NIMBLE_ENABLED
    esp_bt_controller_config_t bt_cfg = BT_CONTROLLER_INIT_CONFIG_DEFAULT();
    esp_err_t ret = esp_bt_controller_init(&bt_cfg);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "[BLE_PROV] esp_bt_controller_init: %s", esp_err_to_name(ret));
        return ret;
    }
    ret = esp_bt_controller_enable(ESP_BT_MODE_BLE);
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "[BLE_PROV] esp_bt_controller_enable: %s", esp_err_to_name(ret));
        return ret;
    }
    ret = esp_nimble_init();
    if (ret != ESP_OK) {
        ESP_LOGE(TAG, "[BLE_PROV] esp_nimble_init: %s", esp_err_to_name(ret));
        return ret;
    }
#else
    /* 与官方 bleprph 一致：无独立 controller 初始化（部分目标/SDK 组合） */
    esp_err_t np = nimble_port_init();
    if (np != ESP_OK) {
        ESP_LOGE(TAG, "[BLE_PROV] nimble_port_init: %s", esp_err_to_name(np));
        return np;
    }
    s_nimble_port_only = true;
#endif

    ble_hs_cfg.reset_cb = OnReset;
    ble_hs_cfg.sync_cb = OnSync;
    ble_hs_cfg.gatts_register_cb = GattRegisterCb;
    ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
    /* 与 Blufi 一致：无键盘无显示，Just Works */
    ble_hs_cfg.sm_io_cap = 3;

    int rc = BleProvGattInit();
    if (rc != 0) {
        ESP_LOGE(TAG, "[BLE_PROV] GattInit failed rc=%d", rc);
        return ESP_FAIL;
    }

    ble_store_config_init();

#if CONFIG_BT_CONTROLLER_ENABLED || !CONFIG_BT_NIMBLE_ENABLED
    /* 形参名义为 void*，实为任务入口；与 IDF NimBLE C 示例一致使用 (void*) 强转 */
    esp_err_t en = esp_nimble_enable((void*)HostTask);
    if (en != ESP_OK) {
        ESP_LOGE(TAG, "[BLE_PROV] esp_nimble_enable: %s", esp_err_to_name(en));
        return en;
    }
#else
    nimble_port_freertos_init(HostTask);
#endif

    s_started = true;
    ESP_LOGI(TAG, "[BLE_PROV] started OK");
    return ESP_OK;
}

void BleWifiProvisioningStop(void) {
    std::lock_guard<std::mutex> lock(s_state_mu);
    if (!s_started) {
        return;
    }
    ESP_LOGI(TAG, "[BLE_PROV] BleWifiProvisioningStop()");
    s_conn_handle = BLE_HS_CONN_HANDLE_NONE;
    s_tx_chr_val_handle = 0;

    if (s_nimble_port_only) {
        esp_err_t pret = nimble_port_stop();
        if (pret == ESP_OK) {
            nimble_port_deinit();
        }
        s_nimble_port_only = false;
    } else {
        esp_err_t ret = nimble_port_stop();
        if (ret == ESP_OK) {
            esp_nimble_deinit();
        } else {
            ESP_LOGW(TAG, "[BLE_PROV] nimble_port_stop: %s", esp_err_to_name(ret));
        }
#if CONFIG_BT_CONTROLLER_ENABLED || !CONFIG_BT_NIMBLE_ENABLED
        esp_bt_controller_disable();
        esp_bt_controller_deinit();
#endif
    }

    s_started = false;
    ESP_LOGI(TAG, "[BLE_PROV] stopped");
}

bool BleWifiProvisioningIsActive(void) {
    std::lock_guard<std::mutex> lock(s_state_mu);
    return s_started;
}

bool BleWifiProvisioningHasClient(void) {
    std::lock_guard<std::mutex> lock(s_state_mu);
    return s_started && s_conn_handle != BLE_HS_CONN_HANDLE_NONE;
}
