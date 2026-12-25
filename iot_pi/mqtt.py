"""MQTT bridge for a local or authenticated broker."""

import json
import logging
import os

import paho.mqtt.client as mqtt

PREFIX = "lab/D1/pi5"


class Broker:
    def __init__(self, controller, host, port):
        self.controller = controller
        self.client = mqtt.Client(client_id="iot-design-pi5")
        self.connected = False
        self.since_publish = 0
        user = os.environ.get("IOT_MQTT_USER")
        if user:
            self.client.username_pw_set(user, os.environ.get("IOT_MQTT_PASSWORD"))
        self.client.on_connect = self.on_connect
        self.client.on_disconnect = self.on_disconnect
        self.client.on_message = self.on_message
        self.client.will_set(f"{PREFIX}/availability", "offline", qos=1, retain=True)
        self.client.connect_async(host, port)
        self.client.loop_start()

    def on_connect(self, client, userdata, flags, rc):
        self.connected = rc == 0
        if self.connected:
            client.subscribe(f"{PREFIX}/command", qos=0)
            client.publish(f"{PREFIX}/availability", "online", qos=1, retain=True)

    def on_disconnect(self, client, userdata, rc):
        self.connected = False

    def on_message(self, client, userdata, message):
        if message.retain or len(message.payload) > 2048:
            return
        try:
            body = json.loads(message.payload)
            if not isinstance(body, dict):
                return
            result = self.controller.execute(body.get("action"), "mqtt")
        except (ValueError, UnicodeError) as exc:
            result = {"ok": False, "message": str(exc)}
        except Exception:
            logging.exception("MQTT execution failed")
            result = {"ok": False, "message": "设备执行失败"}
        client.publish(f"{PREFIX}/ack", json.dumps(result, ensure_ascii=False), qos=1)

    def publish_state(self):
        import time

        now = time.monotonic()
        if self.connected and now - self.since_publish >= 2:
            body = json.dumps(self.controller.snapshot(), ensure_ascii=False)
            self.client.publish(f"{PREFIX}/reported", body, qos=1, retain=True)
            self.since_publish = now

    def close(self):
        if self.connected:
            msg = self.client.publish(f"{PREFIX}/availability", "offline", qos=1, retain=True)
            msg.wait_for_publish(timeout=2)
        self.client.disconnect()
        self.client.loop_stop()

