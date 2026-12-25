import json
import tempfile
import threading
import unittest
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from iot_pi.__main__ import handler_for
from iot_pi.controller import Controller, calibrate_sensor
from iot_pi.hardware import SimulatedHardware
from iot_pi.storage import DEFAULT_DEVICES, MYSQL_DDL_STATEMENTS


class FakeHardware(SimulatedHardware):
    def __init__(self):
        self.output = {}
        self.input = super().sample()
        self.fail_on = None

    def light(self, enabled):
        if self.fail_on == "light":
            raise OSError("simulated GPIO error")
        self.output["light"] = enabled

    def fan(self, enabled):
        if self.fail_on == "fan":
            raise OSError("simulated TB6612 error")
        self.output["fan"] = enabled

    def curtain(self, position):
        self.output["curtain"] = position

    def release_curtain(self):
        self.output["released"] = True

    def sample(self):
        return self.input.copy()


class ControllerTests(unittest.TestCase):
    def setUp(self):
        self.now = 0
        self.hardware = FakeHardware()
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.database = Path(self.temp.name) / "state-mock.json"
        self.controller = self.create()
        self.addCleanup(self.controller.close)

    def create(self):
        return Controller(self.hardware, self.database, fan_seconds=4, clock=lambda: self.now)

    def test_01_scene_and_fan_timeout(self):
        result = self.controller.execute("home", "test")
        self.assertEqual(result["state"], {"light": True, "fan": True, "curtain": "open", "scene": "home"})
        self.assertEqual(self.hardware.output, {"light": True, "fan": True, "curtain": "open"})
        self.assertGreaterEqual(result["latency_ms"], 0.0)
        self.now = 5
        self.controller.tick()
        self.assertFalse(self.hardware.output["fan"])
        self.assertTrue(self.hardware.output["released"])
        self.assertEqual(self.controller.history()[0]["source"], "timeout")

    def test_02_rules_persist_and_trigger_only_on_crossing(self):
        self.controller.configure({"hot": {"enabled": True, "above": False, "threshold": 1.5}})
        self.controller.tick()
        self.assertNotIn("fan", self.hardware.output)
        self.hardware.input["thermistor_v"] = 1.4
        self.controller.tick()
        self.assertTrue(self.hardware.output["fan"])
        self.now = 5
        self.controller.tick()
        self.controller.tick()
        self.assertFalse(self.hardware.output["fan"])
        self.hardware.input["thermistor_v"] = 1.65
        self.controller.tick()
        self.hardware.input["thermistor_v"] = 1.4
        self.controller.tick()
        self.assertTrue(self.hardware.output["fan"])
        reopened = self.create()
        try:
            self.assertFalse(reopened.snapshot()["state"]["fan"])
            self.assertTrue(reopened.snapshot()["rules"]["hot"]["enabled"])
        finally:
            reopened.close()

    def test_03_invalid_command_and_rule_rejected(self):
        with self.assertRaises(ValueError):
            self.controller.execute([], "test")
        with self.assertRaises(ValueError):
            self.controller.configure({"dark": {"threshold": 12, "enabled": True, "above": True}})
        self.assertEqual(self.hardware.output, {})

    def test_04_manual_and_mobile_override_prevents_rule_fighting(self):
        self.controller.configure({"dark": {"enabled": True, "above": True, "threshold": 2.4}})
        self.hardware.input["light_v"] = 2.8
        self.controller.tick()
        self.assertTrue(self.hardware.output["light"])
        # Mobile app manually turns off light -> suppresses dark rule for 60s
        self.controller.execute("light_off", "mobile_app")
        self.assertFalse(self.hardware.output["light"])
        self.now = 10
        self.controller.tick()
        self.assertFalse(self.hardware.output["light"])
        # After cooldown expires and light returns from bright -> dark, rule triggers again
        self.now = 70
        self.hardware.input["light_v"] = 1.5
        self.controller.tick()
        self.hardware.input["light_v"] = 2.8
        self.controller.tick()
        self.assertTrue(self.hardware.output["light"])

    def test_05_event_source_filtering(self):
        self.controller.execute("light_on", "peacego_offline")
        self.controller.execute("fan_on", "mobile_app")
        self.controller.execute("light_off", "mqtt")
        self.controller.configure({"dark": {"enabled": True, "above": True, "threshold": 2.4}})
        self.now = 70
        self.hardware.input["light_v"] = 2.7
        self.controller.tick()
        offline_ev = self.controller.history(source="peacego_offline")
        self.assertEqual(len(offline_ev), 1)
        self.assertEqual(offline_ev[0]["action"], "light_on")
        app_ev = self.controller.history(source="mobile_app")
        self.assertEqual(len(app_ev), 1)
        self.assertEqual(app_ev[0]["action"], "fan_on")
        rule_ev = self.controller.history(source="rule")
        self.assertEqual(len(rule_ev), 1)
        self.assertEqual(rule_ev[0]["source"], "rule:dark")

    def test_06_sensor_calibration_estimates(self):
        cal = calibrate_sensor({"light_v": 1.58, "thermistor_v": 2.04})
        self.assertAlmostEqual(cal["light_pct"], 52.1, delta=0.2)
        self.assertTrue(13.0 <= cal["temp_c"] <= 16.0)
        mid = calibrate_sensor({"light_v": 0.0, "thermistor_v": 1.65})
        self.assertEqual(mid["light_pct"], 100.0)
        self.assertAlmostEqual(mid["temp_c"], 25.0, delta=0.2)

    def test_07_actuator_failure_isolated_and_logged(self):
        self.hardware.fail_on = "fan"
        with self.assertRaises(OSError):
            self.controller.execute("home", "web")
        self.assertTrue(self.controller.snapshot()["state"]["light"])
        latest = self.controller.history()[0]
        self.assertEqual(latest["action"], "home:failed")
        self.assertFalse(latest["ok"])

    def test_08_telemetry_ring_and_device_registry(self):
        self.now = 0
        self.controller.tick()
        self.now = 3
        self.hardware.input["light_v"] = 1.62
        self.controller.tick()
        series = self.controller.telemetry_series(limit=10)
        self.assertGreaterEqual(len(series), 2)
        self.assertAlmostEqual(series[-1]["light_v"], 1.62, places=2)
        devices = self.controller.device_list()
        self.assertEqual(len(devices), len(DEFAULT_DEVICES))
        self.assertEqual(len(MYSQL_DDL_STATEMENTS), 5)

    def test_09_http_api_auth_health_devices_and_mobile_app(self):
        token = "0123456789abcdef0123456789abcdef"
        server = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(self.controller, token))
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.shutdown)
        self.addCleanup(server.server_close)

        base = f"http://127.0.0.1:{port}"
        # 1) Public /api/health returns 200 without auth
        with urlopen(f"{base}/api/health") as resp:
            health = json.loads(resp.read())
            self.assertTrue(health["ok"])
            self.assertEqual(health["service"], "voicehome-pi5")

        # 2) Unauthorized /api/status -> 401
        with self.assertRaises(HTTPError) as ctx:
            urlopen(f"{base}/api/status")
        self.assertEqual(ctx.exception.code, 401)

        headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
        # 3) Valid mobile_app action -> 200
        req = Request(f"{base}/api/action", data=json.dumps({"action": "home", "source": "mobile_app"}).encode(), headers=headers)
        with urlopen(req) as resp:
            body = json.loads(resp.read())
            self.assertTrue(body["ok"])
            self.assertEqual(body["state"]["scene"], "home")

        # 4) /api/devices returns all 6 registered nodes
        req_dev = Request(f"{base}/api/devices", headers={"Authorization": f"Bearer {token}"})
        with urlopen(req_dev) as resp:
            devs = json.loads(resp.read())
            self.assertEqual(len(devs), 6)

        # 5) Filtered events query -> only mobile_app returned
        req_ev = Request(f"{base}/api/events?source=mobile_app&limit=10", headers={"Authorization": f"Bearer {token}"})
        with urlopen(req_ev) as resp:
            events = json.loads(resp.read())
            self.assertEqual(len(events), 1)
            self.assertEqual(events[0]["action"], "home")

        # 6) Invalid payload -> 400
        req_bad = Request(f"{base}/api/action", data=json.dumps({"action": "invalid_cmd"}).encode(), headers=headers)
        with self.assertRaises(HTTPError) as ctx_bad:
            urlopen(req_bad)
        self.assertEqual(ctx_bad.exception.code, 400)

    def test_10_telemetry_http_endpoint_and_limit_validation(self):
        token = "0123456789abcdef0123456789abcdef"
        self.controller.tick()
        server = ThreadingHTTPServer(("127.0.0.1", 0), handler_for(self.controller, token))
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.shutdown)
        self.addCleanup(server.server_close)

        base = f"http://127.0.0.1:{port}"
        req_t = Request(f"{base}/api/telemetry?limit=15", headers={"Authorization": f"Bearer {token}"})
        with urlopen(req_t) as resp:
            pts = json.loads(resp.read())
            self.assertGreaterEqual(len(pts), 1)
        req_bad = Request(f"{base}/api/telemetry?limit=abc", headers={"Authorization": f"Bearer {token}"})
        with self.assertRaises(HTTPError) as ctx:
            urlopen(req_bad)
        self.assertEqual(ctx.exception.code, 400)


if __name__ == "__main__":
    unittest.main()
