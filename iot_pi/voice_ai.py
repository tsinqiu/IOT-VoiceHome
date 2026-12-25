"""Local Raspberry Pi 5 WebSocket AI Voice Gateway for VoiceHome.

Voice pipeline parameters:
- WebRTC VAD (mode=2, 16 kHz, 20 ms subframes)
- Far-field onset peak gate: vad_min_peak_amplitude = 0.08 (~ -22 dBFS)
- Pre-speech trim: 200 ms (4 x 60 ms Opus frames)
- Short-breath guard: only reset if voice_duration < 100 ms && idle >= 300 ms && no ASR text
- Silence endpointing: chat_max_silence_duration = 1200 ms
- Session idle timeout: max_idle_duration = 30000 ms
- Live streaming FunASR (fun-asr-realtime, language_hints=["zh"], semantic punctuation)
  with fresh connection per utterance (no stale pool close 1000: Bye) + 1 retry
- Qwen-Flash LLM + Qwen3-TTS-Flash (Cherry, 24 kHz 60 ms Opus) with retry & offline fallback
"""

from __future__ import annotations

import asyncio
import ctypes
import ctypes.util
from collections import deque
from datetime import datetime
import hmac
import io
import json
import logging
import math
import os
import re
import socket
import struct
import threading
import time
import urllib.error
import urllib.request
import uuid

log = logging.getLogger("iot_pi.voice_ai")

WEEKDAYS_CN = ("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")

# Verified audio VAD and endpointing parameters
VAD_MODE = 2                        # WebRTC VAD aggressiveness mode (0..3)
VAD_MIN_PEAK_AMPLITUDE = 0.08       # ~ -22 dBFS, suppresses far-field ambient noise
CHAT_MAX_SILENCE_MS = 1200          # Trailing silence threshold to finalize utterance (ms)
MAX_IDLE_DURATION_MS = 30000        # Idle timeout before returning to standby (ms)
MAX_SPEECH_DURATION_MS = 12000      # safety cap per utterance
PRE_ROLL_FRAMES = 4                 # ~240 ms pre-speech audio ring buffer
SHORT_VOICE_MIN_MS = 100            # Short-breath minimum voiced duration (ms)
SHORT_VOICE_IDLE_RESET_MS = 300     # Idle reset window for short noise bursts (ms)

INTENT_RULES = [
    ("home", ("回家模式", "我回来了", "我回家了")),
    ("away", ("离家模式", "我出门了", "我要出门", "我走了")),
    ("light_on", ("打开客厅灯", "开客厅灯", "打开灯光", "打开灯", "开灯")),
    ("light_off", ("关闭客厅灯", "关客厅灯", "关闭灯光", "关闭灯", "关灯")),
    ("fan_on", ("打开风扇", "开风扇", "启动风扇")),
    ("fan_off", ("关闭风扇", "关风扇", "停止风扇", "停风扇")),
    ("curtain_open", ("打开窗帘", "开窗帘", "拉开窗帘")),
    ("curtain_closed", ("关闭窗帘", "关窗帘", "拉上窗帘")),
]


def _pcm16_peak_norm(pcm: bytes) -> float:
    n = len(pcm) // 2
    if n <= 0:
        return 0.0
    samples = struct.unpack(f"<{n}h", pcm[: n * 2])
    peak = max(abs(s) for s in samples)
    return peak / 32768.0


def _pcm16_dbfs(peak_norm: float) -> float:
    return 20.0 * math.log10(max(peak_norm, 1e-6))


def _match_smart_home_intent(user_text: str) -> str | None:
    t = re.sub(r"[，。！？、,.!?\s]+", "", user_text or "")
    for action, keywords in INTENT_RULES:
        if any(kw in t for kw in keywords):
            return action
    # Natural-language phrasing fallbacks (e.g. "帮我把客厅的灯打开", "屋里有点热把风扇开一下")
    has_on = any(w in t for w in ("打开", "开启", "启动", "点亮", "拉开", "开一下", "开下", "开了"))
    has_off = any(w in t for w in ("关闭", "关掉", "关上", "熄灭", "拉上", "合上", "停止", "关一下", "关下", "关了"))
    if "灯" in t or "照明" in t:
        if has_off:
            return "light_off"
        if has_on:
            return "light_on"
    if "风扇" in t:
        if has_off:
            return "fan_off"
        if has_on:
            return "fan_on"
    if "窗帘" in t:
        if has_off:
            return "curtain_closed"
        if has_on:
            return "curtain_open"
    return None


def _clean_reply_text(text: str) -> str:
    text = re.sub(r"\[[^\]]*\]", "", text or "")
    text = re.sub(r"[*#`_~>]+", "", text)
    text = re.sub(r"\s+", " ", text).strip()
    return text[:120]



class _Opus16kMonoDecoder:
    """Decode raw Opus frames directly to 16 kHz mono s16le PCM.

    PyAV's libopus decoder ignores sample_rate=16000 and always outputs 48 kHz PCM
    (which would slow down audio by 3x into 16 kHz VAD and FunASR!). Calling
    libopus.so.0 directly via ctypes matches native 16 kHz mono libopus decoding
    with zero resampling delay (exact 960 samples = 1920 bytes per 60 ms frame).
    Falls back to PyAV + AudioResampler(16000) if libopus shared lib is unavailable.
    """

    def __init__(self) -> None:
        self._lib = None
        self._dec = None
        self._out_buf = None
        self._av_dec = None
        self._av_resampler = None
        self._pcm_rem = bytearray()

        lib_path = ctypes.util.find_library("opus") or "libopus.so.0"
        try:
            lib = ctypes.CDLL(lib_path)
            lib.opus_decoder_create.argtypes = [
                ctypes.c_int32, ctypes.c_int, ctypes.POINTER(ctypes.c_int),
            ]
            lib.opus_decoder_create.restype = ctypes.c_void_p
            lib.opus_decode.argtypes = [
                ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int32,
                ctypes.POINTER(ctypes.c_int16), ctypes.c_int, ctypes.c_int,
            ]
            lib.opus_decode.restype = ctypes.c_int
            lib.opus_decoder_destroy.argtypes = [ctypes.c_void_p]
            err = ctypes.c_int(0)
            dec = lib.opus_decoder_create(16000, 1, ctypes.byref(err))
            if err.value == 0 and dec:
                self._lib = lib
                self._dec = dec
                self._out_buf = (ctypes.c_int16 * 2880)()
                return
        except Exception as exc:
            log.warning("Native libopus unavailable (%s), falling back to PyAV resampler", exc)

        import av
        self._av_dec = av.CodecContext.create("libopus", "r")
        self._av_dec.open()
        self._av_resampler = av.AudioResampler(format="s16", layout="mono", rate=16000)

    @property
    def backend(self) -> str:
        return "libopus-16k" if self._dec else "pyav-resample-16k"

    def decode(self, packet: bytes) -> bytes:
        if self._dec is not None:
            ns = self._lib.opus_decode(self._dec, packet, len(packet), self._out_buf, 2880, 0)
            if ns <= 0:
                return b""
            return ctypes.string_at(self._out_buf, ns * 2)

        import av
        pkt = av.Packet(packet)
        out = bytearray()
        for fr in self._av_dec.decode(pkt):
            for rfr in self._av_resampler.resample(fr):
                out.extend(rfr.to_ndarray().tobytes())
        return bytes(out)

    def close(self) -> None:
        if self._dec is not None and self._lib is not None:
            try:
                self._lib.opus_decoder_destroy(self._dec)
            except Exception:
                pass
            self._dec = None


def _wav_to_opus_24k_60ms(audio_bytes: bytes) -> list[bytes]:
    import av

    container = av.open(io.BytesIO(audio_bytes))
    resampler = av.AudioResampler(format="s16", layout="mono", rate=24000)
    pcm24 = bytearray()
    for frame in container.decode(audio=0):
        for resampled in resampler.resample(frame):
            pcm24.extend(resampled.to_ndarray().tobytes())
    container.close()

    if not pcm24:
        return []

    enc = av.CodecContext.create("libopus", "w")
    enc.sample_rate = 24000
    enc.layout = "mono"
    enc.format = "s16"
    enc.bit_rate = 24000
    enc.options = {"application": "voip", "frame_duration": "60"}
    enc.open()

    packets: list[bytes] = []
    frame_samples = 1440  # 60ms @ 24kHz
    frame_bytes = frame_samples * 2
    pts = 0
    for off in range(0, len(pcm24), frame_bytes):
        chunk = bytes(pcm24[off : off + frame_bytes])
        if len(chunk) < frame_bytes:
            chunk += b"\x00" * (frame_bytes - len(chunk))
        af = av.AudioFrame(format="s16", layout="mono", samples=frame_samples)
        af.sample_rate = 24000
        af.pts = pts
        pts += frame_samples
        af.planes[0].update(chunk)
        for pkt in enc.encode(af):
            packets.append(bytes(pkt))
    for pkt in enc.encode(None):
        packets.append(bytes(pkt))
    return packets


class _LiveFunASRStream:
    """True live streaming FunASR client (fresh WS per utterance, zero stale pool reuse)."""

    def __init__(self, api_host: str, api_key: str, model: str, session_id: str):
        self.api_host = api_host
        self.api_key = api_key
        self.model = model
        self.session_id = session_id
        self.queue: asyncio.Queue[bytes | None] = asyncio.Queue()
        self.has_text = False
        self.final_text = ""
        self.error: Exception | None = None
        self._buffered: list[bytes] = []
        self._task: asyncio.Task | None = None

    def start(self) -> None:
        self._task = asyncio.create_task(self._run())

    def feed(self, pcm16: bytes) -> None:
        self._buffered.append(pcm16)
        self.queue.put_nowait(pcm16)

    async def finish(self) -> str:
        self.queue.put_nowait(None)
        if self._task is not None:
            await self._task
        if self.error is not None:
            # 1 clean retry with full buffered audio if live WS hit transient handshake/close blip
            if self._buffered and not isinstance(self.error, (urllib.error.URLError,)):
                log.warning("[%s] Live ASR transient error (%s), retrying once", self.session_id, self.error)
                self.error = None
                self.final_text = ""
                await self._run_batch(b"".join(self._buffered))
                if self.error is not None:
                    raise self.error
            else:
                raise self.error
        return self.final_text.strip()

    async def cancel(self) -> None:
        if self._task and not self._task.done():
            self._task.cancel()
            try:
                await self._task
            except BaseException:
                pass

    async def _run(self) -> None:
        import websockets

        ws_url = f"wss://{self.api_host}/api-ws/v1/inference/"
        task_id = str(uuid.uuid4())
        try:
            async with websockets.connect(
                ws_url,
                additional_headers={"Authorization": f"Bearer {self.api_key}"},
                family=socket.AF_INET,
                open_timeout=10,
                ping_interval=None,
            ) as ws:
                await ws.send(json.dumps({
                    "header": {"action": "run-task", "task_id": task_id, "streaming": "duplex"},
                    "payload": {
                        "task_group": "audio",
                        "task": "asr",
                        "function": "recognition",
                        "model": self.model,
                        "parameters": {
                            "format": "pcm",
                            "sample_rate": 16000,
                            "language_hints": ["zh"],
                            "disfluency_removal_enabled": False,
                            "semantic_punctuation_enabled": True,
                        },
                        "input": {},
                    },
                }))
                while True:
                    ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=6))
                    etype = ev.get("header", {}).get("event")
                    if etype == "task-started":
                        break
                    if etype == "task-failed":
                        raise RuntimeError(f"ASR failed: {ev}")

                done_ev = asyncio.Event()

                async def sender():
                    try:
                        while not done_ev.is_set():
                            item = await self.queue.get()
                            if item is None:
                                await ws.send(json.dumps({
                                    "header": {"action": "finish-task", "task_id": task_id, "streaming": "duplex"},
                                    "payload": {"input": {}},
                                }))
                                return
                            for off in range(0, len(item), 3200):
                                await ws.send(item[off : off + 3200])
                    except asyncio.CancelledError:
                        return
                    except Exception:
                        return

                send_task = asyncio.create_task(sender())
                sentences: list[str] = []
                last_partial = ""
                try:
                    while True:
                        ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=15))
                        etype = ev.get("header", {}).get("event")
                        if etype == "result-generated":
                            sent = ev.get("payload", {}).get("output", {}).get("sentence", {})
                            if sent.get("heartbeat"):
                                continue
                            txt = (sent.get("text") or "").strip()
                            if txt:
                                self.has_text = True
                                last_partial = txt
                                if sent.get("sentence_end"):
                                    sentences.append(txt)
                                    last_partial = ""
                        elif etype == "task-finished":
                            if last_partial:
                                sentences.append(last_partial)
                            break
                        elif etype == "task-failed":
                            raise RuntimeError(f"ASR task-failed: {ev}")
                finally:
                    done_ev.set()
                    if not send_task.done():
                        send_task.cancel()
                        try:
                            await send_task
                        except BaseException:
                            pass

                self.final_text = "".join(sentences).strip()
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            self.error = exc

    async def _run_batch(self, pcm16: bytes) -> None:
        self.queue = asyncio.Queue()
        self.queue.put_nowait(pcm16)
        self.queue.put_nowait(None)
        await self._run()


class VoiceAIGateway:
    def __init__(self, controller, lan_token: str, bind: str = "0.0.0.0", port: int = 8766):
        self.controller = controller
        self.lan_token = lan_token
        self.bind = bind
        self.port = port
        self.api_key = os.environ.get("IOT_AI_API_KEY", "").strip()
        self.api_host = os.environ.get("IOT_AI_HOST", "").strip()
        self.llm_model = os.environ.get("IOT_AI_LLM_MODEL", "qwen-flash").strip()
        self.tts_model = os.environ.get("IOT_AI_TTS_MODEL", "qwen3-tts-flash").strip()
        self.tts_voice = os.environ.get("IOT_AI_TTS_VOICE", "Cherry").strip()
        self.asr_model = os.environ.get("IOT_AI_ASR_MODEL", "fun-asr-realtime").strip()
        self.vad_min_peak = float(os.environ.get("IOT_AI_VAD_MIN_PEAK", str(VAD_MIN_PEAK_AMPLITUDE)))
        self.max_silence_ms = int(os.environ.get("IOT_AI_MAX_SILENCE_MS", str(CHAT_MAX_SILENCE_MS)))
        self.max_idle_ms = int(os.environ.get("IOT_AI_MAX_IDLE_MS", str(MAX_IDLE_DURATION_MS)))
        self._loop: asyncio.AbstractEventLoop | None = None
        self._thread: threading.Thread | None = None
        self._stop_event: asyncio.Event | None = None
        self._offline_opus_cache: list[bytes] | None = None
        self._busy_opus_cache: list[bytes] | None = None

    @property
    def enabled(self) -> bool:
        return bool(self.api_key and self.api_host)

    def start(self) -> bool:
        if not self.enabled:
            log.info("VoiceAIGateway disabled (IOT_AI_API_KEY not set)")
            return False
        self._thread = threading.Thread(target=self._run_thread, name="voice-ai-ws", daemon=True)
        self._thread.start()
        return True

    def close(self) -> None:
        if self._loop and self._stop_event:
            self._loop.call_soon_threadsafe(self._stop_event.set)
        if self._thread:
            self._thread.join(timeout=3)

    def _run_thread(self) -> None:
        self._loop = asyncio.new_event_loop()
        asyncio.set_event_loop(self._loop)
        try:
            self._loop.run_until_complete(self._serve())
        except Exception:
            log.exception("VoiceAIGateway loop crashed")
        finally:
            self._loop.close()

    async def _precache_offline_prompt(self) -> None:
        try:
            self._offline_opus_cache = await asyncio.to_thread(
                self._synthesize_opus, "当前未连接外网，仅支持本地离线语音控制"
            )
            self._busy_opus_cache = await asyncio.to_thread(
                self._synthesize_opus, "刚才网络有点卡顿，请再说一遍"
            )
            log.info(
                "Cached fallback prompts (offline=%d, busy=%d opus frames)",
                len(self._offline_opus_cache),
                len(self._busy_opus_cache),
            )
        except Exception as exc:
            log.warning("Could not pre-cache fallback audio at startup: %s", exc)

    async def _serve(self) -> None:
        import websockets

        self._stop_event = asyncio.Event()
        # ping_interval=None prevents ESP32-S3 audio bursts from triggering spurious 1011 ping timeouts
        async with websockets.serve(
            self._handle_client,
            self.bind,
            self.port,
            ping_interval=None,
            max_size=2 * 1024 * 1024,
        ):
            log.info(
                "VoiceAIGateway listening on ws://%s:%d/xiaozhi/v1/ (WebRTC VAD=%d, min_peak=%.2f, silence=%dms)",
                self.bind, self.port, VAD_MODE, self.vad_min_peak, self.max_silence_ms,
            )
            asyncio.create_task(self._precache_offline_prompt())
            await self._stop_event.wait()

    def _check_auth(self, ws) -> bool:
        req = getattr(ws, "request", None)
        headers = req.headers if req is not None else getattr(ws, "request_headers", {})
        auth = headers.get("Authorization", "")
        if not auth:
            return True
        expected = f"Bearer {self.lan_token}"
        return hmac.compare_digest(auth.encode(), expected.encode())

    def _detect_vad(self, vad, pcm16: bytes) -> bool:
        # 16kHz s16 mono -> 20ms subframe = 320 samples = 640 bytes (60ms frame = 3 subframes)
        sub_bytes = 640
        n_sub = len(pcm16) // sub_bytes
        if n_sub <= 0:
            return False
        hits = 0
        for i in range(n_sub):
            if vad.is_speech(pcm16[i * sub_bytes : (i + 1) * sub_bytes], 16000):
                hits += 1
        return hits >= 1

    async def _handle_client(self, ws) -> None:
        import av
        import webrtcvad

        if not self._check_auth(ws):
            log.warning("Rejected unauthorized WS client")
            await ws.close(code=4001, reason="unauthorized")
            return

        session_id = uuid.uuid4().hex[:12]
        log.info("[%s] ESP32-S3 AI voice session connected", session_id)

        opus_dec = _Opus16kMonoDecoder()
        vad = webrtcvad.Vad(VAD_MODE)
        log.info("[%s] Audio decoder initialized: %s", session_id, opus_dec.backend)

        listening = False
        speech_started = False
        asr_stream: _LiveFunASRStream | None = None
        pre_roll: deque[bytes] = deque(maxlen=PRE_ROLL_FRAMES)
        listen_started_at = 0.0
        listen_guard_until = 0.0
        speech_started_at = 0.0
        last_voice_at = 0.0
        voice_duration_ms = 0
        abort_tts = False
        history: list[dict[str, str]] = []
        processing = False

        async def cancel_asr():
            nonlocal asr_stream
            if asr_stream is not None:
                await asr_stream.cancel()
                asr_stream = None

        def reset_listen(guard_ms: int = 0):
            nonlocal speech_started, listen_started_at, listen_guard_until, speech_started_at, last_voice_at, voice_duration_ms
            speech_started = False
            pre_roll.clear()
            now = time.monotonic()
            listen_started_at = now
            listen_guard_until = now + (guard_ms / 1000.0)
            speech_started_at = 0.0
            last_voice_at = now
            voice_duration_ms = 0

        def _is_truly_offline(exc: BaseException) -> bool:
            # Distinguish real WAN disconnection (DNS / network unreachable) from transient cloud timeout
            cur: BaseException | None = exc
            while cur is not None:
                if isinstance(cur, socket.gaierror):
                    return True
                if isinstance(cur, OSError) and getattr(cur, "errno", None) in (101, 113, 111):
                    return True
                cur = getattr(cur, "reason", None) or cur.__cause__
            try:
                socket.getaddrinfo(self.api_host, 443, socket.AF_INET)
                return False
            except OSError:
                return True

        async def finish_utterance():
            nonlocal listening, processing, abort_tts, asr_stream
            if processing or asr_stream is None:
                return
            stream = asr_stream
            asr_stream = None
            voiced_ms = voice_duration_ms
            listening = False
            reset_listen()
            processing = True
            abort_tts = False
            t_eos = time.monotonic()
            try:
                user_text = await stream.finish()
                t_asr = time.monotonic()
                log.info("[%s] asr_silence_final=%.0fms voiced=%dms text=%r", session_id, (t_asr - t_eos) * 1000, voiced_ms, user_text)
                cleaned_in = re.sub(r"[，。！？、,.!?.\s]+", "", user_text or "")
                if not cleaned_in or (len(cleaned_in) <= 1 and voiced_ms < 300):
                    # Empty / 1-char click artifact -> re-arm listening quietly
                    listening = True
                    reset_listen(guard_ms=120)
                    return
                await ws.send(json.dumps({"type": "stt", "text": user_text}, ensure_ascii=False))
                await ws.send(json.dumps({"type": "llm", "emotion": "thinking"}))

                reply_text = await asyncio.to_thread(self._run_llm_and_intent, user_text, history)
                t_llm = time.monotonic()
                log.info("[%s] llm=%.0fms reply=%r", session_id, (t_llm - t_asr) * 1000, reply_text)

                opus_frames = await asyncio.to_thread(self._synthesize_opus, reply_text)
                t_tts = time.monotonic()
                log.info(
                    "[%s] tts=%.0fms eos_to_tts=%.0fms frames=%d",
                    session_id, (t_tts - t_llm) * 1000, (t_tts - t_eos) * 1000, len(opus_frames),
                )
                emotion = "happy" if any(k in reply_text for k in ("已", "好", "开启", "打开", "关闭", "欢迎", "回家")) else "relaxed"
                await ws.send(json.dumps({"type": "llm", "emotion": emotion}))
                await self._stream_tts(ws, reply_text, opus_frames, lambda: abort_tts)
            except (urllib.error.URLError, OSError, TimeoutError) as exc:
                if _is_truly_offline(exc):
                    log.warning("[%s] WAN offline fallback: %s", session_id, exc)
                    txt, cache = "当前未连接外网，仅支持本地离线语音控制", self._offline_opus_cache
                else:
                    log.warning("[%s] Transient cloud timeout (online): %s", session_id, exc)
                    txt, cache = "刚才网络有点卡顿，请再说一遍", self._busy_opus_cache
                if cache:
                    await self._stream_tts(ws, txt, cache, lambda: abort_tts)
                else:
                    await ws.send(json.dumps({"type": "tts", "state": "start"}))
                    await ws.send(json.dumps({"type": "tts", "state": "sentence_start", "text": txt}, ensure_ascii=False))
                    await asyncio.sleep(0.3)
                    await ws.send(json.dumps({"type": "tts", "state": "stop"}))
            except Exception:
                log.exception("[%s] AI turn failed", session_id)
                try:
                    await ws.send(json.dumps({"type": "tts", "state": "stop"}))
                except Exception:
                    pass
            finally:
                processing = False
                # Stay listening=False until ESP32-S3 finishes speaker playback and sends listen.start!
                # (Eliminates speaker tail echo falsely triggering Speech onset.)

        try:
            while True:
                try:
                    msg = await asyncio.wait_for(ws.recv(), timeout=0.12)
                except asyncio.TimeoutError:
                    if listening and not processing:
                        now = time.monotonic()
                        if speech_started:
                            idle_ms = (now - last_voice_at) * 1000.0
                            total_ms = (now - speech_started_at) * 1000.0
                            # Short-breath / noise-burst guard
                            if (
                                voice_duration_ms < SHORT_VOICE_MIN_MS
                                and idle_ms >= SHORT_VOICE_IDLE_RESET_MS
                                and asr_stream is not None
                                and not asr_stream.has_text
                            ):
                                log.debug("[%s] Short noise burst (%dms < 100ms, no text) -> reset", session_id, voice_duration_ms)
                                await cancel_asr()
                                reset_listen()
                            elif idle_ms >= self.max_silence_ms or total_ms >= MAX_SPEECH_DURATION_MS:
                                await finish_utterance()
                        elif (now - listen_started_at) * 1000.0 >= self.max_idle_ms:
                            log.info("[%s] Idle timeout (%ds) -> back to standby", session_id, self.max_idle_ms // 1000)
                            await ws.close()
                            return
                    continue

                if isinstance(msg, bytes):
                    if not listening or processing:
                        continue
                    if time.monotonic() < listen_guard_until:
                        continue
                    try:
                        pcm = opus_dec.decode(msg)
                        if not pcm:
                            continue
                        frame_ms = int(len(pcm) / (16000 * 2) * 1000)
                        have_voice = self._detect_vad(vad, pcm)
                        peak_norm = _pcm16_peak_norm(pcm)
                        now = time.monotonic()

                        # Far-field onset peak gate (applied only at speech onset)
                        if have_voice and not speech_started:
                            if peak_norm < self.vad_min_peak:
                                have_voice = False

                        if not speech_started:
                            pre_roll.append(pcm)
                            if have_voice:
                                speech_started = True
                                speech_started_at = now
                                last_voice_at = now
                                voice_duration_ms = frame_ms
                                log.info(
                                    "[%s] Speech onset (peak=%.3f / %.1f dBFS)",
                                    session_id, peak_norm, _pcm16_dbfs(peak_norm),
                                )
                                asr_stream = _LiveFunASRStream(self.api_host, self.api_key, self.asr_model, session_id)
                                asr_stream.start()
                                for prev in pre_roll:
                                    asr_stream.feed(prev)
                                pre_roll.clear()
                        else:
                            if asr_stream is not None:
                                asr_stream.feed(pcm)
                            if have_voice:
                                last_voice_at = now
                                voice_duration_ms += frame_ms
                            else:
                                idle_ms = (now - last_voice_at) * 1000.0
                                if (
                                    voice_duration_ms < SHORT_VOICE_MIN_MS
                                    and idle_ms >= SHORT_VOICE_IDLE_RESET_MS
                                    and asr_stream is not None
                                    and not asr_stream.has_text
                                ):
                                    log.debug("[%s] Short noise burst (%dms) -> reset", session_id, voice_duration_ms)
                                    await cancel_asr()
                                    reset_listen()
                                elif idle_ms >= self.max_silence_ms or (now - speech_started_at) * 1000.0 >= MAX_SPEECH_DURATION_MS:
                                    await finish_utterance()
                    except Exception as exc:
                        log.debug("[%s] Opus decode frame skip: %s", session_id, exc)
                else:
                    try:
                        data = json.loads(msg)
                    except json.JSONDecodeError:
                        continue
                    mtype = data.get("type")
                    if mtype == "hello":
                        log.info("[%s] Client hello audio_params=%s", session_id, data.get("audio_params"))
                        await ws.send(json.dumps({
                            "type": "hello",
                            "transport": "websocket",
                            "session_id": session_id,
                            "audio_params": {
                                "format": "opus",
                                "sample_rate": 24000,
                                "channels": 1,
                                "frame_duration": 60,
                            },
                        }))
                        log.info("[%s] Sent server hello (24kHz 60ms opus)", session_id)
                    elif mtype == "listen":
                        st = data.get("state")
                        if st == "start":
                            await cancel_asr()
                            listening = True
                            reset_listen(guard_ms=220)
                            log.info("[%s] Client started listening", session_id)
                        elif st == "stop":
                            if speech_started and asr_stream is not None:
                                await finish_utterance()
                            else:
                                await cancel_asr()
                                listening = False
                        elif st == "detect":
                            log.info("[%s] Wake detect: %s", session_id, data.get("text"))
                    elif mtype == "abort":
                        abort_tts = True
                        log.info("[%s] Client aborted TTS", session_id)
        except Exception as exc:
            log.info("[%s] Session closed: %s", session_id, exc)
        finally:
            await cancel_asr()
            opus_dec.close()

    async def _stream_tts(self, ws, text: str, opus_frames: list[bytes], should_abort) -> None:
        await ws.send(json.dumps({"type": "tts", "state": "start"}))
        await ws.send(json.dumps({"type": "tts", "state": "sentence_start", "text": text}, ensure_ascii=False))
        for idx, frame in enumerate(opus_frames):
            if should_abort():
                break
            await ws.send(frame)
            if idx >= 3:
                await asyncio.sleep(0.056)
        await ws.send(json.dumps({"type": "tts", "state": "sentence_end", "text": text}, ensure_ascii=False))
        await asyncio.sleep(0.15)
        await ws.send(json.dumps({"type": "tts", "state": "stop"}))

    def _run_llm_and_intent(self, user_text: str, history: list[dict[str, str]]) -> str:
        action_note = ""
        matched_action = _match_smart_home_intent(user_text)
        if matched_action:
            try:
                res = self.controller.execute(matched_action, "peacego")
                action_note = f"（系统已实时为你执行设备操作：{res.get('message', matched_action)}）"
                log.info("Voice AI executed smart-home action: %s", matched_action)
            except Exception as exc:
                action_note = f"（设备操作执行失败：{exc}）"

        now = datetime.now()
        weekday = WEEKDAYS_CN[now.weekday()]
        snap = self.controller.snapshot()
        st = snap.get("state", {})
        cal = snap.get("calibration", {})
        sys_prompt = (
            f"你是「智语家 VoiceHome」智能家居语音助手「大耳狗」。"
            f"当前准确北京时间是：{now.strftime('%Y年%m月%d日')} {weekday} {now.strftime('%H点%M分')}。"
            f"当前客厅实时环境：温度约 {cal.get('temp_c', '未知')} 摄氏度，光照约 {cal.get('light_pct', '未知')}%；"
            f"设备状态：客厅灯{'开' if st.get('light') else '关'}，风扇{'开' if st.get('fan') else '关'}，"
            f"窗帘{'开' if st.get('curtain') == 'open' else '关'}。"
            f"{action_note}"
            f"请用简洁自然的中文口语直接回答，不超过45个字，不要输出任何Markdown符号、方括号标签或表情符号。"
        )
        messages = [{"role": "system", "content": sys_prompt}]
        messages.extend(history[-6:])
        messages.append({"role": "user", "content": user_text})

        req = urllib.request.Request(
            f"https://{self.api_host}/compatible-mode/v1/chat/completions",
            data=json.dumps({
                "model": self.llm_model,
                "messages": messages,
                "max_tokens": 90,
                "temperature": 0.4,
            }).encode("utf-8"),
            headers={
                "Authorization": f"Bearer {self.api_key}",
                "Content-Type": "application/json",
            },
        )
        last_err = None
        for attempt in range(2):
            try:
                with urllib.request.urlopen(req, timeout=10) as resp:
                    payload = json.loads(resp.read().decode("utf-8"))
                reply = _clean_reply_text(payload["choices"][0]["message"]["content"])
                if not reply:
                    reply = "好的，我听到了。"
                history.append({"role": "user", "content": user_text})
                history.append({"role": "assistant", "content": reply})
                if len(history) > 8:
                    del history[:-8]
                return reply
            except Exception as exc:
                last_err = exc
                if attempt == 0:
                    time.sleep(0.2)
        raise last_err  # type: ignore[misc]

    def _synthesize_opus(self, text: str) -> list[bytes]:
        req = urllib.request.Request(
            f"https://{self.api_host}/api/v1/services/aigc/multimodal-generation/generation",
            data=json.dumps({
                "model": self.tts_model,
                "input": {"text": text, "voice": self.tts_voice, "language_type": "Chinese"},
            }).encode("utf-8"),
            headers={
                "Authorization": f"Bearer {self.api_key}",
                "Content-Type": "application/json",
            },
        )
        last_err = None
        for attempt in range(2):
            try:
                with urllib.request.urlopen(req, timeout=10) as resp:
                    payload = json.loads(resp.read().decode("utf-8"))
                audio = payload.get("output", {}).get("audio", {})
                audio_url = audio.get("url")
                if not audio_url:
                    raise RuntimeError(f"TTS returned no audio url: {payload}")
                audio_bytes = urllib.request.urlopen(audio_url, timeout=10).read()
                return _wav_to_opus_24k_60ms(audio_bytes)
            except Exception as exc:
                last_err = exc
                if attempt == 0:
                    time.sleep(0.2)
        raise last_err  # type: ignore[misc]
