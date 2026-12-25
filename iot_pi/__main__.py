import argparse
import hmac
import json
import logging
import os
from pathlib import Path
import signal
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from .controller import Controller
from .hardware import Hardware, SimulatedHardware
from .storage import build_store_from_env
from .voice_ai import VoiceAIGateway

ALLOWED_SOURCES = {"peacego", "peacego_offline", "mobile_app", "web"}


def handler_for(controller, token, ws_port=8766):
    html = Path(__file__).with_name("dashboard.html").read_bytes()

    class Handler(BaseHTTPRequestHandler):
        def send_result(self, code, data, content_type="application/json; charset=utf-8"):
            body = data if isinstance(data, bytes) else json.dumps(data, ensure_ascii=False).encode()
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def send_xiaozhi_ota(self):
            host_hdr = self.headers.get("Host", "").split(":", 1)[0].strip() or "192.168.1.4"
            now_ms = int(time.time() * 1000)
            self.send_result(200, {
                "server_time": {"timestamp": now_ms, "timezone_offset": 480},
                "websocket": {
                    "url": f"ws://{host_hdr}:{ws_port}/xiaozhi/v1/",
                    "token": token,
                    "version": 1,
                },
            })

        def do_OPTIONS(self):
            self.send_result(200, {"ok": True})

        def authorized(self):
            supplied = self.headers.get("Authorization", "").encode()
            if hmac.compare_digest(supplied, b"Bearer " + token.encode()):
                return True
            self.send_result(401, {"ok": False, "message": "访问令牌无效"})
            return False

        def setup(self):
            super().setup()
            self.connection.settimeout(5)

        def do_GET(self):
            parsed = urlsplit(self.path)
            route = parsed.path
            if route == "/":
                self.send_result(200, html, "text/html; charset=utf-8")
                return
            if route in ("/xiaozhi/ota", "/xiaozhi/ota/"):
                self.send_xiaozhi_ota()
                return
            if route == "/api/health":
                stats = controller.store.get_storage_stats()
                self.send_result(200, {
                    "ok": True,
                    "service": "voicehome-pi5",
                    "version": "2.0",
                    "storage": stats["backend"],
                    "mysql_ok": stats["mysql_ok"],
                    "redis_ok": stats["redis_ok"],
                })
                return
            if route not in ("/api/status", "/api/events", "/api/devices", "/api/telemetry"):
                self.send_result(404, {"ok": False})
                return
            if not self.authorized():
                return
            if route == "/api/status":
                self.send_result(200, controller.snapshot())
                return
            if route == "/api/devices":
                self.send_result(200, controller.device_list())
                return
            query = parse_qs(parsed.query)
            raw_limit = query.get("limit", ["30" if route == "/api/events" else "60"])[0]
            try:
                limit = int(raw_limit)
            except ValueError:
                self.send_result(400, {"ok": False, "message": "limit 必须为整数"})
                return
            if route == "/api/telemetry":
                self.send_result(200, controller.telemetry_series(limit=limit))
                return
            source = query.get("source", [None])[0]
            self.send_result(200, controller.history(source=source, limit=limit))

        def do_POST(self):
            route = urlsplit(self.path).path
            if route in ("/xiaozhi/ota", "/xiaozhi/ota/"):
                size = int(self.headers.get("Content-Length", "0") or "0")
                if 0 < size <= 16384:
                    self.rfile.read(size)
                self.send_xiaozhi_ota()
                return
            if route not in ("/api/action", "/api/rules"):
                self.send_result(404, {"ok": False})
                return
            if not self.authorized():
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 1 <= size <= 2048:
                    raise ValueError("无效的请求长度")
                data = json.loads(self.rfile.read(size))
                if not isinstance(data, dict):
                    raise ValueError("需要 JSON 对象")
                if route == "/api/rules":
                    result = {"ok": True, "rules": controller.configure(data)}
                else:
                    if data.keys() - {"action", "source"} or "action" not in data:
                        raise ValueError("需要 action")
                    source = data.get("source")
                    if source not in ALLOWED_SOURCES:
                        source = "web"
                    result = controller.execute(data["action"], source)
                self.send_result(200, result)
            except (ValueError, UnicodeError) as exc:
                self.send_result(400, {"ok": False, "message": str(exc)})
            except Exception:
                logging.exception("Request failed")
                self.send_result(503, {"ok": False, "message": "设备执行失败，请检查树莓派"})

    return Handler


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--db", default="smart-home-mock.json")
    parser.add_argument("--mock", action="store_true")
    parser.add_argument("--mqtt-host")
    parser.add_argument("--mqtt-port", type=int, default=1883)
    args = parser.parse_args()
    token = os.environ.get("IOT_DESIGN_TOKEN", "")
    if len(token) < 16:
        parser.error("Set IOT_DESIGN_TOKEN to at least 16 characters")
    logging.basicConfig(level=logging.INFO)
    done = threading.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: done.set())

    store = build_store_from_env(fallback_file=args.db)
    logging.info("Storage backend initialized: %s", store.backend_name)
    controller = Controller(SimulatedHardware() if args.mock else Hardware(), store)
    ws_port = int(os.environ.get("IOT_AI_WS_PORT", "8766"))
    voice_ai = VoiceAIGateway(controller, token, bind=args.bind, port=ws_port)
    try:
        class VoiceHomeHTTPServer(ThreadingHTTPServer):
            daemon_threads = True
            request_queue_size = 64

        with VoiceHomeHTTPServer((args.bind, args.port), handler_for(controller, token, ws_port=ws_port)) as server:
            mqtt = None
            if args.mqtt_host:
                from .mqtt import Broker
                mqtt = Broker(controller, args.mqtt_host, args.mqtt_port)
            voice_ai.start()
            thread = threading.Thread(target=server.serve_forever)
            thread.start()
            try:
                while not done.is_set():
                    try:
                        controller.mqtt_connected = bool(mqtt and mqtt.connected)
                        controller.tick()
                        controller.refresh_display()
                        if mqtt:
                            mqtt.publish_state()
                    except Exception:
                        logging.exception("Local update failed")
                    done.wait(0.25)
            finally:
                server.shutdown()
                thread.join()
                voice_ai.close()
                if mqtt:
                    mqtt.close()
    finally:
        controller.close()


if __name__ == "__main__":
    main()
