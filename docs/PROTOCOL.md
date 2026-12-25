# 智语家（VoiceHome）通信协议与存储接口文档（v2.0 · MySQL + Redis + 手机 App）

本文档定义「智语家（VoiceHome）」智能家居语音多设备联动系统中 ESP32-S3 离线语音终端、原生 Android 手机端 App（Kotlin + Jetpack Compose）、PC/移动 Web 看板、树莓派 5 边缘控制网关、MySQL 5表持久化库、Redis 7 实时设备影子以及本地 Mosquitto MQTT Broker 之间的通信协议与数据模型。

---

## 1. 局域网 HTTP REST 控制协议

- **服务端点**：`http://<PI_LAN_IP>:8765`（例如 `192.168.1.4:8765`，手机 App 支持手动输入任意局域网 IP 与端口）
- **鉴权方式**：除 `/` 与 `/api/health` 外，全部 `/api/*` 接口均强制校验 HTTP 请求头 `Authorization: Bearer <IOT_DESIGN_TOKEN>`，采用常量时间比较 `hmac.compare_digest` 防止时序攻击。
- **跨域与安全头**：返回 `Cache-Control: no-store`、`X-Content-Type-Options: nosniff` 及 CORS 头，单次 POST 请求体长度限制 `1 ~ 2048 B`。

### 1.1 接口清单

| 方法 | 路径 | 鉴权 | 说明 | 请求体 / 查询参数 |
|---|---|---|---|---|
| `GET` | `/` | 无 | 返回零外网依赖的 Web 联动看板 HTML | 无 |
| `GET` | `/api/health` | 无 | 网关健康探测，返回存储引擎与 MySQL/Redis 实时连通状态 | 无 |
| `GET` | `/api/status` | Bearer | 返回设备影子、实时传感器电压与估算、规则、冷却、最近 30 点遥测、设备列表及 MySQL/Redis 统计 | 无 |
| `GET` | `/api/devices` | Bearer | 查询 MySQL `devices LEFT JOIN device_shadows` 全量节点注册与影子状态 | 无 |
| `GET` | `/api/telemetry` | Bearer | 查询最近 `N` 点环境传感器时序曲线（优先命中 Redis `voicehome:telemetry:ring`，回退 MySQL） | `?limit=60`（1–120） |
| `GET` | `/api/events` | Bearer | 分页/按控制来源筛选 MySQL `action_logs` 审计事件 | `?source=all\|peacego_offline\|mobile_app\|web\|mqtt\|rule\|timeout\|system&limit=30` |
| `POST` | `/api/action` | Bearer | 执行单设备控制或一键场景联动，更新 MySQL 影子并同步 Redis | `{"action": "home", "source": "mobile_app"}` |
| `POST` | `/api/rules` | Bearer | 更新本地 IF-THEN 自动化规则并持久化至 MySQL `scene_rules` 与 Redis `voicehome:rules` | `{"dark": {"enabled": true, "threshold": 2.45, "above": true}}` |

### 1.2 允许的 `action` 与控制来源 `source`

- **控制动作**：`home`、`away`、`light_on`、`light_off`、`fan_on`、`fan_off`、`curtain_open`、`curtain_closed`
- **控制来源**：`peacego_offline`（ESP32-S3 离线语音）、`mobile_app`（原生 Android App）、`web`（PC Web 看板）、`mqtt`（本地 MQTT Broker）、`rule:dark` / `rule:hot`（本地自动规则）、`timeout`（风扇 8 s 超时保护）、`system`（启动复位）

### 1.3 Redis 7 实时设备影子键空间规范

| Redis Key | 数据类型 | TTL | 用途 |
|---|---|---|---|
| `voicehome:shadow:gateway` | String (JSON) | 持久 | 网关最新整体设备影子、版本号与同步状态 |
| `voicehome:shadow:hash` | Hash | 持久 | 字段级设备状态（`light`、`fan`、`curtain`、`scene`、`version`、`updated_at`） |
| `voicehome:telemetry:latest` | String (JSON) | 30 s | 最新一帧 ADS1115 光敏/热敏电压、B 值温度估算与槽型红外状态 |
| `voicehome:telemetry:ring` | List (`LPUSH/LTRIM`) | 持久 | 最近 60 帧传感器采样环形队列，供 App 与 Web 毫秒级渲染趋势曲线 |
| `voicehome:cooldown:{rule}` | String | 60 s | 手动/语音/App 关设备后写入的冷却锁，直观体现手动优先仲裁状态 |
| `voicehome:rules` | String (JSON) | 持久 | 当前 IF-THEN 规则热缓存 |
| `voicehome:events:channel` | Pub/Sub | 实时 | 状态变更广播频道，发布 `{cmd_id, source, action, version, at}` |

---

## 2. 本地回环 MQTT 协议规范

- **Broker 地址**：`127.0.0.1:1883`（树莓派本机 Mosquitto）
- **Client ID**：`iot-design-pi5`
- **主题前缀**：`lab/D1/pi5`

| 主题 | 方向 | QoS | Retain | 载荷说明与样例 |
|---|---|---|---|---|
| `lab/D1/pi5/command` | 订阅 | 0 | false | 控制指令 JSON：`{"action": "light_on"}`（丢弃 retain 消息与 `>2048 B` 超长载荷） |
| `lab/D1/pi5/ack` | 发布 | 1 | false | 指令执行回执：`{"ok": true, "message": "开灯指令已执行", "state": {...}}` |
| `lab/D1/pi5/reported` | 发布 | 1 | true | 每 2 s 发布一次完整设备影子与传感器快照 JSON |
| `lab/D1/pi5/availability` | 发布 | 1 | true | 在线通告 `"online"`；异常掉线由 LWT 遗嘱自动发布 `"offline"` |

---

## 3. 本地 AI 语音网关协议（ESP32-S3 联网对话）

- **OTA 配置端点**：`GET/POST http://<PI_LAN_IP>:8765/xiaozhi/ota/`
  - 返回当前服务器时间与局域网 WebSocket 地址 `ws://<PI_LAN_IP>:8766/xiaozhi/v1/`（`version: 1`）。
- **语音流 WebSocket**：`ws://<PI_LAN_IP>:8766/xiaozhi/v1/`
  - 上行：ESP32-S3 发送 16 kHz 单声道 60 ms 原始 Opus 帧，树莓派经原生 `libopus` 直解为 16 kHz PCM，执行 WebRTC VAD 端点检测并流式送入语音识别与对话模型。
  - 下行：返回 `stt` 识别文本、`llm` 表情联动事件（`thinking` / `happy` / `relaxed`）以及 24 kHz 60 ms Opus 语音播报帧。
