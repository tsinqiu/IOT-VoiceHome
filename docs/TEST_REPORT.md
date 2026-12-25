# 智语家（VoiceHome）自动化与系统集成测试报告（v2.0）

## 1. 树莓派后端单元与接口测试（`course/test_controller.py`）

运行命令：`python3 -m unittest discover -s course -v`

| 编号 | 测试用例 | 覆盖能力与异常路径 | 结果 |
|---|---|---|---|
| UT-01 | `test_01_scene_and_fan_timeout` | 「回家模式」一键多设备联动、执行耗时统计、风扇定时超时自动停机、SG90 脉宽释放与 `timeout` 审计 | PASS |
| UT-02 | `test_02_rules_persist_and_trigger_only_on_crossing` | `hot` 规则跨越阈值触发、0.10 V 迟滞防抖防震荡、重启后规则持久化与执行器安全复位 | PASS |
| UT-03 | `test_03_invalid_command_and_rule_rejected` | 非法指令及越界阈值（12 V）抛出 `ValueError`，硬件输出零误触发 | PASS |
| UT-04 | `test_04_manual_and_mobile_override_prevents_rule_fighting` | 手机 App 手动关灯后 60 s 冷却期内 `dark` 自动规则不反向抢控（手动/App > 自动优先级仲裁） | PASS |
| UT-05 | `test_05_event_source_filtering` | 按 `peacego_offline` / `mobile_app` / `rule` 来源精准筛选审计日志 | PASS |
| UT-06 | `test_06_sensor_calibration_estimates` | NTC B=3950 分压方程（2.04 V→14.5 ℃，1.65 V→25.0 ℃）与光敏相对亮度估算校验 | PASS |
| UT-07 | `test_07_actuator_failure_isolated_and_logged` | 风扇驱动抛出 `OSError` 时保留先前已生效动作并记录 `home:failed` (`result_ok=0`) 审计日志 | PASS |
| UT-08 | `test_08_telemetry_ring_and_device_registry` | 2 s 遥测环形写入、6 节点注册清单与 MySQL 5 表 DDL 完整性校验 | PASS |
| UT-09 | `test_09_http_api_auth_health_devices_and_mobile_app` | `/api/health` 公开健康探测、`401` 鉴权拦截、`mobile_app` 控制下发、`/api/devices` 与 `400` 校验 | PASS |
| UT-10 | `test_10_telemetry_http_endpoint_and_limit_validation` | `/api/telemetry?limit=15` 时序返回与非法参数 `limit=abc` 返回 `400` 校验 | PASS |

## 2. 树莓派 5 生产环境 MySQL + Redis 联调验收

- **数据库引擎**：MariaDB 10.11 (InnoDB, utf8mb4) 5 张规范化表（`devices`、`device_shadows`、`sensor_telemetry`、`scene_rules`、`action_logs`）+ Redis 7 实时设备影子与 60 点遥测环。
- **原生 Android 手机端联调**：Kotlin + Jetpack Compose Material 3 应用支持手动配置树莓派局域网地址（`IP:Port`）与 Bearer Token，覆盖场景联动、单设备控制、实时双通道电压曲线、规则配置、多源审计日志与连接诊断。
