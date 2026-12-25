# 智语家 VoiceHome · 部署、接线与验收说明

## 1. 系统功能与数据链路

1. **端侧离线直控**：ESP32-S3 本地采集音频，通过 MultiNet6 识别 8 条中文家居指令（回家模式、离家模式、开关客厅灯/风扇/窗帘），经局域网 HTTP 下发树莓派 `/api/action`，并播放本地中文 Opus 语音回执。
2. **本地网关 AI 对话**：唤醒词「你好大耳狗」通过 `/xiaozhi/ota/` 接入树莓派 `:8766/xiaozhi/v1/` WebSocket 语音网关，使用原生 `libopus` 16 kHz 解码 + WebRTC VAD + 流式语音识别 + 大模型与语音合成实现实时交互。
3. **边缘存储与消息总线**：树莓派 5 运行 MariaDB (MySQL) 5 表持久化库与 Redis 7 实时设备影子/遥测环形缓存，同时挂载本地回环 Mosquitto MQTT Broker（`127.0.0.1:1883`）。
4. **双端协同交互**：PC 浏览器访问 `http://<PI_LAN_IP>:8765/`，Android 手机安装 `release/VoiceHome-v2.0-lan.apk` 手动填入局域网地址与 Bearer Token，所有端状态与事件审计实时同步。

## 2. 树莓派 5 硬件接线

| 功能 | 物理针号 | BCM 或设备 |
|---|---|---|
| 3.3 V / GND | 1 / 6 | 传感器、ADS1115、OLED 与 TB6612 逻辑供电 |
| SDA / SCL | 3 / 5 | BCM2 / BCM3，OLED `0x3C`、ADS1115 `0x48` |
| 客厅照明 LED | 11 | BCM17，串联 330 Ω 限流电阻 |
| 窗帘舵机信号 | 12 | BCM18，SG90 独立 5 V 供电并共地 |
| 红外状态输入 | 13 | BCM27 |
| TB6612 AIN1 / AIN2 | 16 / 18 | BCM23 / BCM24 |
| TB6612 STBY | 22 | BCM25 |
| TB6612 PWMA | 32 | BCM12 |
| 光敏 AO / 热敏 AO | ADS1115 A0 / A1 | 3.3 V 分压采样（NTC B=3950 温度换算） |

> 电机驱动板 VM 与 SG90 舵机使用独立外部 5 V 稳压电源供电，并与树莓派严格共地；风扇默认 8 s 超时保护，舵机动作 0.8 s 后自动释放 PWM。

## 3. 树莓派部署步骤

```bash
sudo apt install -y python3-venv python3-gpiozero python3-lgpio python3-smbus2 python3-pil \
    mariadb-server redis-server mosquitto mosquitto-clients libopus0
bash course/deploy-pi.sh
```

脚本会自动创建 `voicehome` 数据库与本地 `0600` 权限的 `service.env`，启用 I²C 并启动 `iot-design.service`。如需启用 AI 语音对话网关，在 `service.env` 中追加：

```env
IOT_AI_HOST=<你的模型服务域名>
IOT_AI_API_KEY=<你的API密钥>
IOT_AI_ASR_MODEL=fun-asr-realtime
IOT_AI_LLM_MODEL=qwen-flash
IOT_AI_TTS_MODEL=qwen3-tts-flash
IOT_AI_TTS_VOICE=Cherry
IOT_AI_WS_PORT=8766
```

## 4. ESP32-S3 固件构建与烧录

在安装有 ESP-IDF 5.5.3 的 Linux 环境中准备独立构建目录并编译：

```bash
bash course/prepare-build.sh ~/build/voicehome-firmware http://192.168.1.4:8765 /path/to/service.env
cd ~/build/voicehome-firmware
idf.py build
```

Windows 下可使用 `scripts/flash_esp32s3.ps1` 指定串口安全刷写应用分区（默认保留 NVS 配网信息与角色资源分区）。

## 5. 单元测试与接口验收

```bash
python3 -m unittest discover -s course -v
```

- 健康检查：`curl http://<PI_LAN_IP>:8765/api/health`
- 鉴权控制：`POST http://<PI_LAN_IP>:8765/api/action`（需带 `Authorization: Bearer <IOT_DESIGN_TOKEN>`）
