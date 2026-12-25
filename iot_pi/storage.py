"""MySQL + Redis 7 persistence and real-time device shadow store for VoiceHome."""

import json
import logging
import os
import threading
import uuid
from collections import deque
from datetime import datetime, timezone

DEFAULT_RULES = {
    "dark": {"enabled": False, "threshold": 2.5, "above": True},
    "hot": {"enabled": False, "threshold": 1.45, "above": False},
}

DEFAULT_DEVICES = [
    ("pi5_gateway", "树莓派 5 边缘网关", "gateway", "pi5", "LAN :8765 / I2C-1"),
    ("pi5_light", "客厅灯 (LED)", "actuator", "pi5", "BCM17 (Pin 11)"),
    ("pi5_fan", "直流风扇 (TB6612)", "actuator", "pi5", "BCM12/23/24/25"),
    ("pi5_curtain", "模拟窗帘 (SG90)", "actuator", "pi5", "BCM18 (Pin 12 PWM)"),
    ("pi5_sensors", "环境采集阵列 (ADS1115+IR)", "sensor", "pi5", "I2C 0x48 / BCM27"),
    ("esp32_voice", "ESP32-S3 离线语音终端", "voice", "esp32s3", "Wi-Fi LAN MultiNet6"),
]

MYSQL_DDL_STATEMENTS = [
    """
    CREATE TABLE IF NOT EXISTS devices (
        device_id      VARCHAR(32)  PRIMARY KEY,
        name           VARCHAR(64)  NOT NULL,
        device_type    VARCHAR(24)  NOT NULL,
        node_id        VARCHAR(32)  NOT NULL,
        gpio_pin       VARCHAR(48)  NOT NULL DEFAULT '',
        online_status  VARCHAR(16)  NOT NULL DEFAULT 'online',
        last_heartbeat DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
        created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
    """,
    """
    CREATE TABLE IF NOT EXISTS device_shadows (
        device_id      VARCHAR(32)     PRIMARY KEY,
        desired_json   LONGTEXT        NOT NULL,
        reported_json  LONGTEXT        NOT NULL,
        sync_status    VARCHAR(16)     NOT NULL DEFAULT 'synced',
        version        BIGINT UNSIGNED NOT NULL DEFAULT 1,
        updated_at     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
        CONSTRAINT fk_shadow_device FOREIGN KEY (device_id)
            REFERENCES devices(device_id) ON DELETE CASCADE
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
    """,
    """
    CREATE TABLE IF NOT EXISTS sensor_telemetry (
        id             BIGINT AUTO_INCREMENT PRIMARY KEY,
        device_id      VARCHAR(32)   NOT NULL DEFAULT 'pi5_sensors',
        light_v        DECIMAL(6,4)  NOT NULL,
        thermistor_v   DECIMAL(6,4)  NOT NULL,
        light_pct      DECIMAL(5,2)  DEFAULT NULL,
        temp_c         DECIMAL(5,2)  DEFAULT NULL,
        slot_blocked   TINYINT(1)    NOT NULL DEFAULT 0,
        sampled_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
        INDEX idx_telemetry_dev_time (device_id, sampled_at DESC),
        CONSTRAINT fk_telemetry_device FOREIGN KEY (device_id)
            REFERENCES devices(device_id) ON DELETE CASCADE
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
    """,
    """
    CREATE TABLE IF NOT EXISTS scene_rules (
        rule_id        VARCHAR(32)  PRIMARY KEY,
        name           VARCHAR(64)  NOT NULL,
        rule_type      VARCHAR(16)  NOT NULL DEFAULT 'if_then',
        channel        VARCHAR(32)  NOT NULL,
        comparator     VARCHAR(8)   NOT NULL,
        threshold_v    DECIMAL(5,3) NOT NULL,
        hysteresis_v   DECIMAL(5,3) NOT NULL DEFAULT 0.100,
        cooldown_s     INT          NOT NULL DEFAULT 60,
        target_action  VARCHAR(32)  NOT NULL,
        priority       INT          NOT NULL DEFAULT 10,
        mutex_group    VARCHAR(32)  NOT NULL DEFAULT '',
        enabled        TINYINT(1)   NOT NULL DEFAULT 0,
        updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
    """,
    """
    CREATE TABLE IF NOT EXISTS action_logs (
        id             BIGINT AUTO_INCREMENT PRIMARY KEY,
        cmd_id         VARCHAR(36)  NOT NULL UNIQUE,
        source         VARCHAR(32)  NOT NULL,
        action         VARCHAR(48)  NOT NULL,
        result_ok      TINYINT(1)   NOT NULL DEFAULT 1,
        message        VARCHAR(128) NOT NULL DEFAULT '',
        state_json     LONGTEXT     NOT NULL,
        latency_ms     DECIMAL(7,2) NOT NULL DEFAULT 0.00,
        created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
        INDEX idx_action_logs_source_id (source, id DESC),
        INDEX idx_action_logs_created (created_at DESC)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
    """,
]


def utc_now_str():
    return datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S")


class MySQLRedisStore:
    """Production storage backed by MySQL/MariaDB (5-table schema) + Redis 7 shadow cache."""

    def __init__(self, mysql_cfg, redis_cfg=None):
        import pymysql
        import pymysql.cursors
        import redis as redis_lib

        self._pymysql = pymysql
        self._mysql_cfg = {
            "host": mysql_cfg.get("host", "127.0.0.1"),
            "port": int(mysql_cfg.get("port", 3306)),
            "user": mysql_cfg.get("user", "voicehome"),
            "password": mysql_cfg.get("password", ""),
            "database": mysql_cfg.get("database", "voicehome"),
            "charset": "utf8mb4",
            "autocommit": False,
            "cursorclass": pymysql.cursors.DictCursor,
            "connect_timeout": 5,
        }
        self._lock = threading.RLock()
        self._conn = self._pymysql.connect(**self._mysql_cfg)

        rcfg = redis_cfg or {}
        self._redis = redis_lib.Redis(
            host=rcfg.get("host", "127.0.0.1"),
            port=int(rcfg.get("port", 6379)),
            db=int(rcfg.get("db", 0)),
            password=rcfg.get("password") or None,
            decode_responses=True,
            socket_connect_timeout=2,
            socket_timeout=2,
        )
        self.backend_name = "mysql+redis"
        self._init_schema()

    def _ensure_conn(self):
        try:
            self._conn.ping(reconnect=True)
        except Exception:
            self._conn = self._pymysql.connect(**self._mysql_cfg)
        return self._conn

    def _init_schema(self):
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                for ddl in MYSQL_DDL_STATEMENTS:
                    cur.execute(ddl)
                now = utc_now_str()
                for dev_id, name, dtype, node_id, pin in DEFAULT_DEVICES:
                    cur.execute(
                        """
                        INSERT IGNORE INTO devices
                            (device_id, name, device_type, node_id, gpio_pin, online_status, last_heartbeat, created_at)
                        VALUES (%s, %s, %s, %s, %s, 'online', %s, %s)
                        """,
                        (dev_id, name, dtype, node_id, pin, now, now),
                    )
                init_state = json.dumps({"light": False, "fan": False, "curtain": "unknown", "scene": "idle"})
                cur.execute(
                    """
                    INSERT IGNORE INTO device_shadows
                        (device_id, desired_json, reported_json, sync_status, version, updated_at)
                    VALUES ('pi5_gateway', %s, %s, 'synced', 1, %s)
                    """,
                    (init_state, init_state, now),
                )
                for dev_id, init_dev in (
                    ("pi5_light", '{"on": false}'),
                    ("pi5_fan", '{"on": false, "max_seconds": 8}'),
                    ("pi5_curtain", '{"position": "unknown"}'),
                ):
                    cur.execute(
                        """
                        INSERT IGNORE INTO device_shadows
                            (device_id, desired_json, reported_json, sync_status, version, updated_at)
                        VALUES (%s, %s, %s, 'synced', 1, %s)
                        """,
                        (dev_id, init_dev, init_dev, now),
                    )
                rule_seeds = [
                    ("dark", "暗光自动开灯", "light_v", "above", 2.500, "light_on", 20, "light_ctl", 0),
                    ("hot", "高温自动启风扇", "thermistor_v", "below", 1.450, "fan_on", 20, "fan_ctl", 0),
                ]
                for rid, rname, ch, cmp_op, thr, act, prio, mgrp, en in rule_seeds:
                    cur.execute(
                        """
                        INSERT IGNORE INTO scene_rules
                            (rule_id, name, rule_type, channel, comparator, threshold_v, hysteresis_v,
                             cooldown_s, target_action, priority, mutex_group, enabled, updated_at)
                        VALUES (%s, %s, 'if_then', %s, %s, %s, 0.100, 60, %s, %s, %s, %s, %s)
                        """,
                        (rid, rname, ch, cmp_op, thr, act, prio, mgrp, en, now),
                    )
            conn.commit()

    def load_rules(self):
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute("SELECT rule_id, enabled, threshold_v, comparator FROM scene_rules")
                rows = cur.fetchall()
            rules = {k: v.copy() for k, v in DEFAULT_RULES.items()}
            for r in rows:
                rid = r["rule_id"]
                if rid in rules:
                    rules[rid] = {
                        "enabled": bool(r["enabled"]),
                        "threshold": float(r["threshold_v"]),
                        "above": r["comparator"] == "above",
                    }
            return rules

    def save_rules(self, rules):
        now = utc_now_str()
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                for rid, rule in rules.items():
                    cur.execute(
                        """
                        UPDATE scene_rules
                           SET enabled = %s, threshold_v = %s, comparator = %s, updated_at = %s
                         WHERE rule_id = %s
                        """,
                        (1 if rule["enabled"] else 0, float(rule["threshold"]),
                         "above" if rule["above"] else "below", now, rid),
                    )
            conn.commit()
        try:
            self._redis.set("voicehome:rules", json.dumps(rules, ensure_ascii=False))
        except Exception:
            logging.debug("Redis rule cache write skipped")

    def load_shadow_meta(self):
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute("SELECT version, updated_at FROM device_shadows WHERE device_id = 'pi5_gateway'")
                row = cur.fetchone()
            if not row:
                return 0, ""
            ts = row["updated_at"].strftime("%Y-%m-%d %H:%M:%S") if hasattr(row["updated_at"], "strftime") else str(row["updated_at"])
            return int(row["version"]), ts

    def record_action(self, source, action, state, ok=True, message="", latency_ms=0.0):
        now = utc_now_str()
        cmd_id = str(uuid.uuid4())
        state_json = json.dumps(state, ensure_ascii=False)
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO action_logs (cmd_id, source, action, result_ok, message, state_json, latency_ms, created_at)
                    VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                    """,
                    (cmd_id, source, action, 1 if ok else 0, message[:128], state_json, round(float(latency_ms), 2), now),
                )
                cur.execute(
                    """
                    UPDATE device_shadows
                       SET desired_json = %s, reported_json = %s, sync_status = %s,
                           version = version + 1, updated_at = %s
                     WHERE device_id = 'pi5_gateway'
                    """,
                    (state_json, state_json, "synced" if ok else "failed", now),
                )
                # Update individual device shadow rows as well
                dev_updates = [
                    ("pi5_light", json.dumps({"on": bool(state.get("light"))})),
                    ("pi5_fan", json.dumps({"on": bool(state.get("fan"))})),
                    ("pi5_curtain", json.dumps({"position": state.get("curtain", "unknown")})),
                ]
                for did, djson in dev_updates:
                    cur.execute(
                        """
                        UPDATE device_shadows
                           SET desired_json = %s, reported_json = %s, sync_status = %s,
                               version = version + 1, updated_at = %s
                         WHERE device_id = %s
                        """,
                        (djson, djson, "synced" if ok else "failed", now, did),
                    )
                cur.execute("UPDATE devices SET online_status = 'online', last_heartbeat = %s WHERE node_id = 'pi5'", (now,))
                if source in ("peacego_offline", "peacego"):
                    cur.execute("UPDATE devices SET online_status = 'online', last_heartbeat = %s WHERE device_id = 'esp32_voice'", (now,))
                cur.execute("SELECT version FROM device_shadows WHERE device_id = 'pi5_gateway'")
                ver = int(cur.fetchone()["version"])
            conn.commit()

        # Synchronize real-time shadow into Redis 7 + publish event notification
        try:
            pipe = self._redis.pipeline()
            shadow_payload = json.dumps(
                {"version": ver, "state": state, "updated_at": now, "sync_status": "synced" if ok else "failed"},
                ensure_ascii=False,
            )
            pipe.set("voicehome:shadow:gateway", shadow_payload)
            pipe.hset("voicehome:shadow:hash", mapping={
                "light": "1" if state.get("light") else "0",
                "fan": "1" if state.get("fan") else "0",
                "curtain": str(state.get("curtain", "unknown")),
                "scene": str(state.get("scene", "idle")),
                "version": str(ver),
                "updated_at": now,
            })
            pipe.publish("voicehome:events:channel", json.dumps(
                {"cmd_id": cmd_id, "source": source, "action": action, "version": ver, "at": now},
                ensure_ascii=False,
            ))
            pipe.execute()
        except Exception:
            logging.debug("Redis shadow publish skipped")
        return ver, now

    def set_cooldown_key(self, rule_name, seconds):
        try:
            key = f"voicehome:cooldown:{rule_name}"
            if seconds > 0:
                self._redis.setex(key, int(seconds), "manual_priority")
            else:
                self._redis.delete(key)
        except Exception:
            pass

    def record_telemetry(self, sensor, calibration):
        now = utc_now_str()
        lv = sensor.get("light_v")
        tv = sensor.get("thermistor_v")
        if lv is None or tv is None:
            return
        lp = calibration.get("light_pct")
        tc = calibration.get("temp_c")
        sb = 1 if sensor.get("slot_blocked") else 0
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO sensor_telemetry
                        (device_id, light_v, thermistor_v, light_pct, temp_c, slot_blocked, sampled_at)
                    VALUES ('pi5_sensors', %s, %s, %s, %s, %s, %s)
                    """,
                    (lv, tv, lp, tc, sb, now),
                )
                cur.execute("UPDATE devices SET online_status = 'online', last_heartbeat = %s WHERE device_id = 'pi5_sensors'", (now,))
            conn.commit()
        point = {
            "at": now.split(" ")[1],
            "sampled_at": now,
            "light_v": round(float(lv), 4),
            "thermistor_v": round(float(tv), 4),
            "light_pct": lp,
            "temp_c": tc,
            "slot_blocked": bool(sb),
        }
        try:
            pipe = self._redis.pipeline()
            pipe.setex("voicehome:telemetry:latest", 30, json.dumps(point, ensure_ascii=False))
            pipe.lpush("voicehome:telemetry:ring", json.dumps(point, ensure_ascii=False))
            pipe.ltrim("voicehome:telemetry:ring", 0, 59)
            pipe.execute()
        except Exception:
            logging.debug("Redis telemetry cache skipped")

    def get_telemetry(self, limit=30):
        limit = max(1, min(int(limit), 120))
        # Fast path: Redis ring list
        try:
            raw = self._redis.lrange("voicehome:telemetry:ring", 0, limit - 1)
            if raw:
                return [json.loads(x) for x in reversed(raw)]
        except Exception:
            pass
        # Fallback: MySQL sensor_telemetry
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute(
                    """
                    SELECT light_v, thermistor_v, light_pct, temp_c, slot_blocked, sampled_at
                      FROM sensor_telemetry
                     ORDER BY id DESC LIMIT %s
                    """,
                    (limit,),
                )
                rows = cur.fetchall()
        out = []
        for r in reversed(rows):
            ts = r["sampled_at"].strftime("%Y-%m-%d %H:%M:%S") if hasattr(r["sampled_at"], "strftime") else str(r["sampled_at"])
            out.append({
                "at": ts.split(" ")[-1],
                "sampled_at": ts,
                "light_v": float(r["light_v"]),
                "thermistor_v": float(r["thermistor_v"]),
                "light_pct": float(r["light_pct"]) if r["light_pct"] is not None else None,
                "temp_c": float(r["temp_c"]) if r["temp_c"] is not None else None,
                "slot_blocked": bool(r["slot_blocked"]),
            })
        return out

    def get_events(self, source=None, limit=30):
        limit = max(1, min(int(limit), 100))
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                if not source or source == "all":
                    cur.execute(
                        "SELECT id, cmd_id, created_at, source, action, result_ok, message, state_json, latency_ms "
                        "FROM action_logs ORDER BY id DESC LIMIT %s",
                        (limit,),
                    )
                elif source == "rule":
                    cur.execute(
                        "SELECT id, cmd_id, created_at, source, action, result_ok, message, state_json, latency_ms "
                        "FROM action_logs WHERE source LIKE 'rule:%%' ORDER BY id DESC LIMIT %s",
                        (limit,),
                    )
                else:
                    cur.execute(
                        "SELECT id, cmd_id, created_at, source, action, result_ok, message, state_json, latency_ms "
                        "FROM action_logs WHERE source = %s ORDER BY id DESC LIMIT %s",
                        (source, limit),
                    )
                rows = cur.fetchall()
        out = []
        for r in rows:
            ts = r["created_at"].strftime("%Y-%m-%d %H:%M:%S") if hasattr(r["created_at"], "strftime") else str(r["created_at"])
            out.append({
                "id": int(r["id"]),
                "cmd_id": r["cmd_id"],
                "at": ts,
                "source": r["source"],
                "action": r["action"],
                "ok": bool(r["result_ok"]),
                "message": r["message"],
                "latency_ms": float(r["latency_ms"]),
                "state": json.loads(r["state_json"]),
            })
        return out

    def get_devices(self):
        with self._lock:
            conn = self._ensure_conn()
            with conn.cursor() as cur:
                cur.execute(
                    """
                    SELECT d.device_id, d.name, d.device_type, d.node_id, d.gpio_pin,
                           d.online_status, d.last_heartbeat,
                           s.desired_json, s.reported_json, s.sync_status, s.version
                      FROM devices d
                 LEFT JOIN device_shadows s ON d.device_id = s.device_id
                  ORDER BY d.device_id
                    """
                )
                rows = cur.fetchall()
        out = []
        for r in rows:
            hb = r["last_heartbeat"].strftime("%Y-%m-%d %H:%M:%S") if hasattr(r["last_heartbeat"], "strftime") else str(r["last_heartbeat"])
            out.append({
                "device_id": r["device_id"],
                "name": r["name"],
                "type": r["device_type"],
                "node_id": r["node_id"],
                "gpio_pin": r["gpio_pin"],
                "online_status": r["online_status"],
                "last_heartbeat": hb,
                "sync_status": r["sync_status"] or "synced",
                "version": int(r["version"]) if r["version"] is not None else 0,
                "reported": json.loads(r["reported_json"]) if r["reported_json"] else None,
            })
        return out

    def get_storage_stats(self):
        mysql_ok = False
        redis_ok = False
        telemetry_rows = 0
        action_rows = 0
        redis_keys = 0
        try:
            with self._lock:
                conn = self._ensure_conn()
                with conn.cursor() as cur:
                    cur.execute("SELECT COUNT(*) AS c FROM sensor_telemetry")
                    telemetry_rows = int(cur.fetchone()["c"])
                    cur.execute("SELECT COUNT(*) AS c FROM action_logs")
                    action_rows = int(cur.fetchone()["c"])
                mysql_ok = True
        except Exception:
            pass
        try:
            redis_ok = bool(self._redis.ping())
            redis_keys = len(self._redis.keys("voicehome:*"))
        except Exception:
            pass
        return {
            "backend": "mysql+redis",
            "mysql_ok": mysql_ok,
            "redis_ok": redis_ok,
            "tables": 5,
            "telemetry_rows": telemetry_rows,
            "action_rows": action_rows,
            "redis_keys": redis_keys,
        }

    def close(self):
        try:
            self._conn.close()
        except Exception:
            pass
        try:
            self._redis.close()
        except Exception:
            pass


class InMemoryStore:
    """Lightweight 5-table compatible store for unit tests and --mock mode without MySQL."""

    def __init__(self, state_file=None):
        self.backend_name = "memory-mock"
        self._lock = threading.RLock()
        self._state_file = state_file
        self._rules = {k: v.copy() for k, v in DEFAULT_RULES.items()}
        self._version = 0
        self._updated_at = ""
        self._events = []
        self._telemetry = deque(maxlen=60)
        self._next_id = 1
        self._devices = {
            did: {"device_id": did, "name": nm, "type": dt, "node_id": nid, "gpio_pin": pin,
                  "online_status": "online", "last_heartbeat": utc_now_str(), "sync_status": "synced", "version": 1, "reported": {}}
            for did, nm, dt, nid, pin in DEFAULT_DEVICES
        }
        if self._state_file and os.path.exists(self._state_file):
            try:
                with open(self._state_file, encoding="utf-8") as fh:
                    saved = json.load(fh)
                self._rules.update(saved.get("rules", {}))
                self._events = saved.get("events", [])
                self._version = int(saved.get("version", 0))
                self._next_id = max((e["id"] for e in self._events), default=0) + 1
            except Exception:
                pass

    def _flush(self):
        if self._state_file:
            with open(self._state_file, "w", encoding="utf-8") as fh:
                json.dump({"rules": self._rules, "events": self._events[-200:], "version": self._version}, fh, ensure_ascii=False)

    def load_rules(self):
        with self._lock:
            return {k: v.copy() for k, v in self._rules.items()}

    def save_rules(self, rules):
        with self._lock:
            for k, v in rules.items():
                self._rules[k] = v.copy()
            self._flush()

    def load_shadow_meta(self):
        with self._lock:
            return self._version, self._updated_at

    def record_action(self, source, action, state, ok=True, message="", latency_ms=0.0):
        now = utc_now_str()
        with self._lock:
            self._version += 1
            self._updated_at = now
            ev = {
                "id": self._next_id,
                "cmd_id": str(uuid.uuid4()),
                "at": now,
                "source": source,
                "action": action,
                "ok": bool(ok),
                "message": message,
                "latency_ms": round(float(latency_ms), 2),
                "state": state.copy(),
            }
            self._next_id += 1
            self._events.append(ev)
            self._devices["pi5_gateway"]["reported"] = state.copy()
            self._devices["pi5_gateway"]["version"] = self._version
            self._devices["pi5_gateway"]["last_heartbeat"] = now
            self._flush()
            return self._version, now

    def set_cooldown_key(self, rule_name, seconds):
        pass

    def record_telemetry(self, sensor, calibration):
        now = utc_now_str()
        if "light_v" not in sensor or "thermistor_v" not in sensor:
            return
        with self._lock:
            self._telemetry.append({
                "at": now.split(" ")[1],
                "sampled_at": now,
                "light_v": sensor["light_v"],
                "thermistor_v": sensor["thermistor_v"],
                "light_pct": calibration.get("light_pct"),
                "temp_c": calibration.get("temp_c"),
                "slot_blocked": bool(sensor.get("slot_blocked", False)),
            })

    def get_telemetry(self, limit=30):
        with self._lock:
            return list(self._telemetry)[-limit:]

    def get_events(self, source=None, limit=30):
        limit = max(1, min(int(limit), 100))
        with self._lock:
            items = list(reversed(self._events))
            if source and source != "all":
                if source == "rule":
                    items = [e for e in items if e["source"].startswith("rule:")]
                else:
                    items = [e for e in items if e["source"] == source]
            return items[:limit]

    def get_devices(self):
        with self._lock:
            return list(self._devices.values())

    def get_storage_stats(self):
        with self._lock:
            return {
                "backend": "memory-mock",
                "mysql_ok": False,
                "redis_ok": False,
                "tables": 5,
                "telemetry_rows": len(self._telemetry),
                "action_rows": len(self._events),
                "redis_keys": 0,
            }

    def close(self):
        pass


def build_store_from_env(fallback_file=None):
    """Build MySQLRedisStore when IOT_MYSQL_DB is configured, else InMemoryStore."""
    if os.environ.get("IOT_MYSQL_DB"):
        mysql_cfg = {
            "host": os.environ.get("IOT_MYSQL_HOST", "127.0.0.1"),
            "port": int(os.environ.get("IOT_MYSQL_PORT", "3306")),
            "user": os.environ.get("IOT_MYSQL_USER", "voicehome"),
            "password": os.environ.get("IOT_MYSQL_PASSWORD", ""),
            "database": os.environ.get("IOT_MYSQL_DB", "voicehome"),
        }
        redis_cfg = {
            "host": os.environ.get("IOT_REDIS_HOST", "127.0.0.1"),
            "port": int(os.environ.get("IOT_REDIS_PORT", "6379")),
            "db": int(os.environ.get("IOT_REDIS_DB", "0")),
            "password": os.environ.get("IOT_REDIS_PASSWORD", ""),
        }
        return MySQLRedisStore(mysql_cfg, redis_cfg)
    return InMemoryStore(state_file=fallback_file)
