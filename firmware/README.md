# 固件

ESP32-S3 固件 (基于 XiaoZhi AI Chatbot)，ESP-IDF v5.5.3，C++17 + FreeRTOS。

## 环境

- ESP-IDF: 5.5.3
- 芯片: ESP32-S3, 16MB Flash, Octal PSRAM
- 分区表: v2

## 构建

```bash
idf.py set-target esp32s3
idf.py build
idf.py merge-bin
```

## 结构

```
firmware/
├── main/            ← 应用源码
│   ├── audio/       ← 音频子系统
│   ├── boards/      ← 板级支持 (95+ 板型)
│   ├── display/     ← 显示子系统 (LVGL)
│   ├── led/         ← LED 驱动
│   ├── protocols/   ← 通信协议 (WS/MQTT)
│   └── assets/      ← 多语言 + 音频资源
├── partitions/      ← 分区表
├── scripts/         ← 构建脚本
├── sdkconfig        ← 当前配置
└── sdkconfig.defaults.*  ← 各芯片默认配置
```

## 生产版本

编译完成后，烧录包放入 `../release/firmware/`。

命名格式: `rays3prodYYYYMMDDNN`

## 相关项目

- [78/xiaozhi-esp32](https://github.com/78/xiaozhi-esp32) 上游开源项目
- [xiaozhi.me](https://xiaozhi.me) 官方服务器
