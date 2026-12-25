/**
 * @file ble_wifi_provisioning.h
 *
 * 自定义 BLE GATT 配网模块（与 BLUFI / 热点网页逻辑分离）。
 *
 * 协议与 UUID 约定见仓库根目录 BLE_APP_WORKFLOW.md；日志 TAG 统一为 BLE_PROV。
 *
 * 注意：与 CONFIG_USE_ESP_BLUFI_WIFI_PROVISIONING 互斥（共用 NimBLE 主机，不可同时启用）。
 */

#pragma once

#include <esp_err.h>

/** 启动 BLE 广播 + GATT；重复调用安全（直接返回 ESP_OK）。 */
esp_err_t BleWifiProvisioningStart(void);

/** 停止 NimBLE / 控制器并释放资源；可在 WiFi 连接成功后调用。 */
void BleWifiProvisioningStop(void);

bool BleWifiProvisioningIsActive(void);

/** 当前是否存在 BLE 客户端连接（用于避免过早关闭导致结果回包中断）。 */
bool BleWifiProvisioningHasClient(void);
