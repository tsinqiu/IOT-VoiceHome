import logging
import math
import threading
import time

from .storage import DEFAULT_RULES, InMemoryStore

SCENES = {
    "home": {"light": True, "fan": True, "curtain": "open"},
    "away": {"light": False, "fan": False, "curtain": "closed"},
}
MESSAGES = {
    "home": "回家模式已下发",
    "away": "离家模式已下发",
    "light_on": "开灯指令已执行",
    "light_off": "关灯指令已执行",
    "fan_on": "风扇启动指令已执行",
    "fan_off": "风扇停止指令已执行",
    "curtain_open": "开窗帘指令已执行",
    "curtain_closed": "关窗帘指令已执行",
}
ACTIONS = {
    "light_on": {"light": True}, "light_off": {"light": False},
    "fan_on": {"fan": True}, "fan_off": {"fan": False},
    "curtain_open": {"curtain": "open"}, "curtain_closed": {"curtain": "closed"},
    **SCENES,
}
RULES = DEFAULT_RULES
MANUAL_SOURCES = {"web", "mobile_app", "peacego", "peacego_offline", "mqtt"}


def calibrate_sensor(sensor, vcc=3.3, r_pullup=10000.0, r25=10000.0, beta=3950.0):
    """Derive engineering estimates from raw 3.3V divider voltages (raw voltage stays authoritative)."""
    result = {}
    light_v = sensor.get("light_v")
    if isinstance(light_v, (int, float)) and math.isfinite(light_v):
        pct = max(0.0, min(100.0, (vcc - light_v) / vcc * 100.0))
        result["light_pct"] = round(pct, 1)
    therm_v = sensor.get("thermistor_v")
    if isinstance(therm_v, (int, float)) and math.isfinite(therm_v) and 0.15 < therm_v < (vcc - 0.15):
        r_ntc = r_pullup * therm_v / (vcc - therm_v)
        inv_t = (1.0 / 298.15) + math.log(r_ntc / r25) / beta
        result["temp_c"] = round((1.0 / inv_t) - 273.15, 1)
    return result


class Controller:
    def __init__(self, hardware, store=None, fan_seconds=8, clock=time.monotonic, rule_cooldown_seconds=60):
        self.hardware = hardware
        self.clock = clock
        self.fan_seconds = fan_seconds
        self.rule_cooldown_seconds = rule_cooldown_seconds
        self.lock = threading.RLock()
        # Accept either a Store object or a legacy file path string/Path for test compatibility
        if store is None or isinstance(store, (str, bytes)) or hasattr(store, "__fspath__"):
            self.store = InMemoryStore(state_file=str(store) if store is not None else None)
        else:
            self.store = store

        self.state = {"light": False, "fan": False, "curtain": "unknown", "scene": "idle"}
        self.sensor = {}
        self.rules = self.store.load_rules()
        self.shadow_version, self.updated_at = self.store.load_shadow_meta()
        self.rule_active = dict.fromkeys(RULES, False)
        self.rule_cooldown_until = dict.fromkeys(RULES, 0.0)
        self.fan_until = 0
        self.curtain_until = 0
        self.last_telemetry_at = -1e9
        self.mqtt_connected = False
        self.record("system", "boot", ok=True, message="系统启动安全复位")

    def record(self, source, action, ok=True, message="", latency_ms=0.0):
        self.shadow_version, self.updated_at = self.store.record_action(
            source, action, self.state, ok=ok, message=message, latency_ms=latency_ms
        )

    def execute(self, action, source):
        if not isinstance(action, str) or action not in ACTIONS:
            raise ValueError("未知的场景或操作")
        t0 = time.perf_counter()
        with self.lock:
            changes = ACTIONS[action]
            now = self.clock()
            try:
                for device, value in changes.items():
                    getattr(self.hardware, device)(value)
                    self.state[device] = value
                    if device == "fan":
                        self.fan_until = now + self.fan_seconds if value else 0
                    if device == "curtain":
                        self.curtain_until = now + 0.8
            except Exception as exc:
                ms = (time.perf_counter() - t0) * 1000.0
                self.record(source, f"{action}:failed", ok=False, message=str(exc), latency_ms=ms)
                raise
            if action in SCENES:
                self.state["scene"] = action
            # Priority arbitration: manual/voice/app turning a device OFF suppresses auto-rule fighting during cooldown.
            if source in MANUAL_SOURCES and self.rule_cooldown_seconds > 0:
                if changes.get("light") is False:
                    self.rule_cooldown_until["dark"] = now + self.rule_cooldown_seconds
                    self.store.set_cooldown_key("dark", self.rule_cooldown_seconds)
                elif changes.get("light") is True:
                    self.rule_cooldown_until["dark"] = 0.0
                    self.store.set_cooldown_key("dark", 0)
                if changes.get("fan") is False:
                    self.rule_cooldown_until["hot"] = now + self.rule_cooldown_seconds
                    self.store.set_cooldown_key("hot", self.rule_cooldown_seconds)
                elif changes.get("fan") is True:
                    self.rule_cooldown_until["hot"] = 0.0
                    self.store.set_cooldown_key("hot", 0)
            ms = (time.perf_counter() - t0) * 1000.0
            self.record(source, action, ok=True, message=MESSAGES[action], latency_ms=ms)
            return {
                "ok": True,
                "message": MESSAGES[action],
                "state": self.state.copy(),
                "version": self.shadow_version,
                "latency_ms": round(ms, 2),
            }

    def configure(self, rules):
        if not isinstance(rules, dict) or not rules or not rules.keys() <= RULES.keys():
            raise ValueError("规则需要指定 dark 或 hot")
        validated = {}
        for name, rule in rules.items():
            if not isinstance(rule, dict) or rule.keys() != {"enabled", "threshold", "above"}:
                raise ValueError("规则需要 enabled、threshold 和 above")
            threshold = rule["threshold"]
            if (type(rule["enabled"]) is not bool or type(rule["above"]) is not bool
                or type(threshold) not in (int, float) or not 0.1 <= threshold <= 3.2):
                raise ValueError("规则阈值必须为 0.1–3.2 V")
            validated[name] = rule.copy()
        with self.lock:
            self.rules.update(validated)
            self.store.save_rules(self.rules)
            for name in validated:
                self.rule_active[name] = False
                self.rule_cooldown_until[name] = 0.0
                self.store.set_cooldown_key(name, 0)
            return {key: value.copy() for key, value in self.rules.items()}

    def tick(self):
        with self.lock:
            now = self.clock()
            if self.fan_until and now >= self.fan_until:
                self.execute("fan_off", "timeout")
            if self.curtain_until and now >= self.curtain_until:
                self.hardware.release_curtain()
                self.curtain_until = 0
            try:
                self.sensor = self.hardware.sample()
            except OSError:
                self.sensor = {}
                logging.exception("Sensor read failed")
                return
            if now - self.last_telemetry_at >= 2.0:
                cal = calibrate_sensor(self.sensor)
                try:
                    self.store.record_telemetry(self.sensor, cal)
                except Exception:
                    logging.exception("Telemetry persist failed")
                self.last_telemetry_at = now
            for name, channel, action in (("dark", "light_v", "light_on"),
                                          ("hot", "thermistor_v", "fan_on")):
                rule = self.rules[name]
                if not rule["enabled"]:
                    continue
                if now < self.rule_cooldown_until[name]:
                    continue
                delta = (self.sensor[channel] - rule["threshold"]) * (1 if rule["above"] else -1)
                if delta >= 0 and not self.rule_active[name]:
                    self.execute(action, f"rule:{name}")
                    self.rule_active[name] = True
                if delta <= -0.10:
                    self.rule_active[name] = False

    def snapshot(self):
        with self.lock:
            now = self.clock()
            cooldowns = {
                name: max(0, int(math.ceil(until - now)))
                for name, until in self.rule_cooldown_until.items()
            }
            return {
                "state": self.state.copy(),
                "sensor": self.sensor.copy(),
                "calibration": calibrate_sensor(self.sensor),
                "rules": {key: value.copy() for key, value in self.rules.items()},
                "shadow": {
                    "version": self.shadow_version,
                    "updated_at": self.updated_at,
                    "sync_status": "synced",
                    "mqtt_connected": self.mqtt_connected,
                },
                "cooldowns": cooldowns,
                "telemetry": self.store.get_telemetry(limit=30),
                "devices": self.store.get_devices(),
                "storage": self.store.get_storage_stats(),
            }

    def history(self, source=None, limit=30):
        with self.lock:
            return self.store.get_events(source=source, limit=limit)

    def telemetry_series(self, limit=60):
        with self.lock:
            return self.store.get_telemetry(limit=limit)

    def device_list(self):
        with self.lock:
            return self.store.get_devices()

    def refresh_display(self):
        with self.lock:
            self.hardware.display(self.state, self.sensor)

    def close(self):
        try:
            self.hardware.close()
        finally:
            self.store.close()
