-- ============================================================================
-- 智语家（VoiceHome）智能家居语音多设备联动系统 · MySQL (MariaDB 10.11) 5表建表脚本
-- 数据库名：voicehome | 字符集：utf8mb4 | 存储引擎：InnoDB
-- 配套缓存：Redis 7 (127.0.0.1:6379, db=0)
--   - voicehome:shadow:gateway   (String JSON, 网关最新影子快照)
--   - voicehome:shadow:hash      (Hash, 字段级实时状态与版本号)
--   - voicehome:telemetry:latest (String JSON, TTL=30s 最新环境传感点)
--   - voicehome:telemetry:ring   (List, 保留最近 60 条遥测环形队列)
--   - voicehome:cooldown:{rule}  (String, TTL=60s 手动优先冷却锁)
--   - voicehome:rules            (String JSON, 规则热缓存)
--   - voicehome:events:channel   (Pub/Sub, 状态变更实时广播频道)
-- ============================================================================

CREATE DATABASE IF NOT EXISTS voicehome
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE voicehome;

-- 1. 设备资产与节点注册表 (devices)
CREATE TABLE IF NOT EXISTS devices (
    device_id      VARCHAR(32)  PRIMARY KEY               COMMENT '设备唯一编码',
    name           VARCHAR(64)  NOT NULL                  COMMENT '设备展示名称',
    device_type    VARCHAR(24)  NOT NULL                  COMMENT 'gateway/actuator/sensor/voice',
    node_id        VARCHAR(32)  NOT NULL                  COMMENT '所属物理节点 (pi5/esp32s3)',
    gpio_pin       VARCHAR(48)  NOT NULL DEFAULT ''       COMMENT '硬件引脚或总线地址描述',
    online_status  VARCHAR(16)  NOT NULL DEFAULT 'online' COMMENT 'online / offline',
    last_heartbeat DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近心跳时间 (UTC)',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间 (UTC)'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备资产与拓扑注册表';

-- 2. 设备影子表 (device_shadows) — 期望态/上报态/乐观锁版本号
CREATE TABLE IF NOT EXISTS device_shadows (
    device_id      VARCHAR(32)     PRIMARY KEY                COMMENT '关联设备编码',
    desired_json   LONGTEXT        NOT NULL                   COMMENT '期望状态 JSON',
    reported_json  LONGTEXT        NOT NULL                   COMMENT '实际执行上报状态 JSON',
    sync_status    VARCHAR(16)     NOT NULL DEFAULT 'synced'  COMMENT 'synced / pending / failed',
    version        BIGINT UNSIGNED NOT NULL DEFAULT 1         COMMENT '乐观锁单调递增版本号',
    updated_at     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近同步时间 (UTC)',
    CONSTRAINT fk_shadow_device FOREIGN KEY (device_id)
        REFERENCES devices(device_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='多端一致性设备影子表';

-- 3. 环境传感器时序遥测表 (sensor_telemetry)
CREATE TABLE IF NOT EXISTS sensor_telemetry (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY          COMMENT '遥测自增主键',
    device_id      VARCHAR(32)   NOT NULL DEFAULT 'pi5_sensors' COMMENT '采集节点编码',
    light_v        DECIMAL(6,4)  NOT NULL                     COMMENT '光敏电阻分压 (0~3.3V)',
    thermistor_v   DECIMAL(6,4)  NOT NULL                     COMMENT 'NTC 热敏分压 (0~3.3V)',
    light_pct      DECIMAL(5,2)  DEFAULT NULL                 COMMENT '相对亮度估算 (%)',
    temp_c         DECIMAL(5,2)  DEFAULT NULL                 COMMENT 'Steinhart-Hart B值估算温度 (℃)',
    slot_blocked   TINYINT(1)    NOT NULL DEFAULT 0           COMMENT '槽型红外数字量 (0=CLEAR, 1=BLOCKED)',
    sampled_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '采样时间 (UTC)',
    INDEX idx_telemetry_dev_time (device_id, sampled_at DESC),
    CONSTRAINT fk_telemetry_device FOREIGN KEY (device_id)
        REFERENCES devices(device_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ADS1115 + 槽型红外环境遥测表';

-- 4. 本地自动化规则与互斥配置表 (scene_rules)
CREATE TABLE IF NOT EXISTS scene_rules (
    rule_id        VARCHAR(32)  PRIMARY KEY                   COMMENT '规则主键 (dark / hot)',
    name           VARCHAR(64)  NOT NULL                      COMMENT '规则中文名称',
    rule_type      VARCHAR(16)  NOT NULL DEFAULT 'if_then'    COMMENT '规则类型',
    channel        VARCHAR(32)  NOT NULL                      COMMENT '监控传感通道 (light_v/thermistor_v)',
    comparator     VARCHAR(8)   NOT NULL                      COMMENT '比较方向 (above/below)',
    threshold_v    DECIMAL(5,3) NOT NULL                      COMMENT '触发阈值电压 (0.100~3.200V)',
    hysteresis_v   DECIMAL(5,3) NOT NULL DEFAULT 0.100        COMMENT '防抖迟滞带宽 (V)',
    cooldown_s     INT          NOT NULL DEFAULT 60           COMMENT '手动优先冷却时间 (s)',
    target_action  VARCHAR(32)  NOT NULL                      COMMENT '触发执行动作',
    priority       INT          NOT NULL DEFAULT 20           COMMENT '规则优先级 (值越小越高)',
    mutex_group    VARCHAR(32)  NOT NULL DEFAULT ''           COMMENT '执行器互斥分组',
    enabled        TINYINT(1)   NOT NULL DEFAULT 0            COMMENT '启用开关 (0/1)',
    updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间 (UTC)'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='IF-THEN 自动化规则配置表';

-- 5. 多源控制指令与状态快照审计日志表 (action_logs)
CREATE TABLE IF NOT EXISTS action_logs (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY          COMMENT '日志自增主键',
    cmd_id         VARCHAR(36)  NOT NULL UNIQUE               COMMENT '指令幂等追踪 UUID',
    source         VARCHAR(32)  NOT NULL                      COMMENT '控制来源 (peacego_offline/mobile_app/web/mqtt/rule:*/timeout/system)',
    action         VARCHAR(48)  NOT NULL                      COMMENT '执行动作或异常标记 (<action>:failed)',
    result_ok      TINYINT(1)   NOT NULL DEFAULT 1            COMMENT '执行结果 (1=成功, 0=异常)',
    message        VARCHAR(128) NOT NULL DEFAULT ''           COMMENT '中文回执或错误原因',
    state_json     LONGTEXT     NOT NULL                      COMMENT '执行后完整设备影子快照 JSON',
    latency_ms     DECIMAL(7,2) NOT NULL DEFAULT 0.00         COMMENT '网关内部控制与入库耗时 (ms)',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间 (UTC)',
    INDEX idx_action_logs_source_id (source, id DESC),
    INDEX idx_action_logs_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='全链路多源操作审计日志表';
