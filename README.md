# 智语家 VoiceHome（IOT-VoiceHome）

江南大学物联网工程综合设计项目——**智能家居语音多设备联动系统**。系统以 **ESP32-S3 端侧语音终端** 与 **树莓派 5 边缘控制网关** 为核心，在局域网内实现“离线语音直控 + 本地网关 AI 语音对话 + Android 手机 App + Web 实时看板 + 传感器自动联动”的完整闭环。

## 系统架构

1. **端侧语音终端（`firmware/`）**
   - 基于 ESP32-S3（适配立创实战派 `lichuang-dev` 2.8 寸彩屏四麦硬件 AEC 终端及 `bread-compact-wifi` 面包板节点），ESP-IDF 5.5.3 构建。
   - 集成 ESP-SR MultiNet6 端侧命令词识别：无需外网即可直接识别「回家模式 / 离家模式 / 打开客厅灯 / 关闭客厅灯 / 打开风扇 / 关闭风扇 / 打开窗帘 / 关闭窗帘」8 条中文离线控制指令，并播放本地中文语音回执。
   - 保留唤醒词「你好大耳狗」，接入树莓派本地 AI 语音网关实现实时语音问答、自然语言家居控制与屏幕表情联动。

2. **树莓派 5 边缘网关与存储后端（`iot_pi/`、`course/`）**
   - GPIO / I²C 驱动客厅照明 LED、TB6612 直流风扇（8 s 安全定时保护）、SG90 窗帘舵机、ADS1115 双通道传感（光敏 + NTC 热敏 B=3950 标定）与 0.96 寸 SSD1306 OLED（实时显示温湿度/光照及热插拔自恢复）。
   - **MySQL (MariaDB) 5 表持久化 + Redis 7 实时设备影子**：`devices`、`device_shadows`、`sensor_telemetry`、`scene_rules`、`action_logs` 配合 Redis 影子哈希、60 点遥测环形队列与 60 s 手动优先防冲突冷却锁。
   - 内置本地回环 Mosquitto MQTT Broker（`127.0.0.1:1883`）、HTTP REST 控制与零外部依赖 Web 看板（`:8765`），以及基于原生 `libopus` 16 kHz 解码与 WebRTC VAD 的本地 AI 语音 WebSocket 网关（`:8766`）。

3. **原生 Android 局域网客户端（`app-android/`、`release/`）**
   - 采用 Kotlin + Jetpack Compose + Material 3 构建，支持手动填写树莓派局域网 `IP:Port` 与 Bearer Token，覆盖一键场景、单设备控制、双通道传感器实时曲线、自动规则阈值编辑、多源审计日志与连接诊断。
   - 已编译安装包位于 [`release/VoiceHome-v2.0-lan.apk`](release/VoiceHome-v2.0-lan.apk)。

## 目录结构

```text
IOT-VoiceHome/
├── iot_pi/            # 树莓派 5 边缘控制网关、MySQL+Redis 存储、Web 看板与本地 AI 语音网关
├── firmware/          # ESP32-S3 双模语音固件工程（ESP-IDF 5.5.3）
├── app-android/       # Android 原生局域网客户端源码（Kotlin + Jetpack Compose）
├── release/           # 预编译 Android 安装包（VoiceHome-v2.0-lan.apk）
├── course/            # 树莓派部署脚本、systemd 服务、固件配置脚本与单元测试
├── docs/              # 数据库建表 DDL、通信协议规范、测试报告与硬件排障记录
└── scripts/           # Windows 端 ESP32-S3 串口安全烧录脚本
```

## 快速运行与测试

### 1. 运行树莓派后端单元测试（无需真实硬件）

```bash
python3 -m unittest discover -s course -v
```

### 2. 树莓派 5 一键部署

在树莓派上安装系统依赖（`python3-venv`、`python3-gpiozero`、`python3-lgpio`、`python3-smbus2`、`python3-pil`、`mariadb-server`、`redis-server`、`mosquitto`、`libopus0`）后：

```bash
bash course/deploy-pi.sh
```

服务启动后访问 `http://<树莓派局域网IP>:8765/`，输入本机 `service.env` 中的 `IOT_DESIGN_TOKEN` 即可进入 Web 看板；如需启用 AI 语音对话网关，在 `service.env` 中配置 `IOT_AI_HOST` 与 `IOT_AI_API_KEY` 后重启服务即可。

### 3. 更多文档

- [树莓派接线、固件构建与验收说明](course/README.md)
- [通信协议与 Redis/MQTT 规范](docs/PROTOCOL.md)
- [MySQL 5 表建表脚本](docs/DATABASE_DDL.sql)
- [单元与集成测试报告](docs/TEST_REPORT.md)
- [直流电机驱动支路排障记录](docs/hardware-troubleshooting.md)
