"""Hardware for the tested Raspberry Pi 5 wiring."""

import time


class Hardware:
    def __init__(self):
        from contextlib import ExitStack

        from gpiozero import DigitalInputDevice, OutputDevice, Servo
        from gpiozero.pins.lgpio import LGPIOFactory
        from luma.core.interface.serial import i2c
        from luma.oled.device import ssd1306
        from smbus2 import SMBus

        self.stack = ExitStack()
        try:
            factory = LGPIOFactory()
            self.stack.callback(factory.close)
            def output(pin):
                return self.stack.enter_context(OutputDevice(pin, initial_value=False, pin_factory=factory))

            self.standby = output(25)
            self.pwm = output(12)
            self.ain1 = output(23)
            self.ain2 = output(24)
            self.lamp = output(17)
            self.infrared = self.stack.enter_context(DigitalInputDevice(
                27, pull_up=None, active_state=True, pin_factory=factory
            ))
            self.servo = self.stack.enter_context(Servo(
                18, initial_value=None, min_pulse_width=0.001, max_pulse_width=0.002,
                frame_width=0.020, pin_factory=factory
            ))
            self.bus = self.stack.enter_context(SMBus(1))
            self._oled_i2c_cls = i2c
            self._oled_dev_cls = ssd1306
            self._oled_retry_at = 0.0
            self.screen = None
            self._init_oled()
        except Exception:
            self.stack.close()
            raise

    def light(self, enabled):
        self.lamp.value = enabled

    def fan(self, enabled):
        self.standby.off()
        self.ain1.value = enabled
        self.ain2.off()
        self.pwm.value = enabled
        self.standby.value = enabled

    def curtain(self, position):
        self.servo.value = {"open": 0.60, "closed": -0.60}[position]

    def release_curtain(self):
        self.servo.detach()

    def analog(self, channel):
        from smbus2 import i2c_msg

        address = 0x48
        config = 0xc383 | (channel << 12)
        self.bus.i2c_rdwr(i2c_msg.write(address, [1, config >> 8, config & 255]))
        time.sleep(0.015)
        response = i2c_msg.read(address, 2)
        self.bus.i2c_rdwr(i2c_msg.write(address, [0]), response)
        return round(int.from_bytes(bytes(response), "big", signed=True) * 0.000125, 4)

    def sample(self):
        return {"light_v": self.analog(0), "thermistor_v": self.analog(1),
                "slot_blocked": bool(self.infrared.value)}

    def _init_oled(self):
        try:
            # Probe on the existing SMBus handle first and pass bus=self.bus so no extra /dev/i2c-1 FD is ever opened.
            self.bus.read_byte(0x3c)
            serial = self._oled_i2c_cls(bus=self.bus, address=0x3c)
            self.screen = self._oled_dev_cls(serial, width=128, height=64)
            self.screen.contrast(70)
        except Exception:
            self.screen = None
            self._oled_retry_at = time.monotonic() + 5.0

    def display(self, state, sensor):
        from luma.core.render import canvas
        from .controller import calibrate_sensor

        if self.screen is None:
            if time.monotonic() >= self._oled_retry_at:
                self._init_oled()
            if self.screen is None:
                return

        cal = calibrate_sensor(sensor)
        temp_c = cal.get("temp_c")
        light_pct = cal.get("light_pct")
        t_str = f"T:{temp_c:.1f}C" if isinstance(temp_c, (int, float)) else f"T:{sensor.get('thermistor_v', 0):.2f}V"
        l_str = f"L:{light_pct:.0f}%" if isinstance(light_pct, (int, float)) else f"L:{sensor.get('light_v', 0):.2f}V"

        try:
            with canvas(self.screen) as draw:
                lines = [
                    f"Scene: {state['scene']}",
                    f"Light: {'ON' if state['light'] else 'OFF'}   Fan: {'ON' if state['fan'] else 'OFF'}",
                    f"Curtain: {state['curtain']}",
                    f"{t_str}   {l_str}",
                    f"Limit: {'BLOCKED' if sensor.get('slot_blocked') else 'CLEAR'}",
                ]
                for row, line in enumerate(lines):
                    draw.text((2, row * 12 + 2), line, fill="white")
        except Exception:
            self.screen = None
            self._oled_retry_at = time.monotonic() + 5.0

    def close(self):
        try:
            self.fan(False)
            self.release_curtain()
        finally:
            self.stack.close()


class SimulatedHardware:
    def light(self, enabled):
        pass

    def fan(self, enabled):
        pass

    def curtain(self, position):
        pass

    def release_curtain(self):
        pass

    def sample(self):
        return {"light_v": 2.0, "thermistor_v": 1.63, "slot_blocked": False}

    def display(self, state, sensor):
        pass

    def close(self):
        pass
