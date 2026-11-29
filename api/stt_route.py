"""POST /v1/stt support for keyboard_api.py (Hinglish dictation, Mac Whisper).

Imported by keyboard_api.py (system python, stdlib only). The heavy part (faster-whisper) lives in stt_worker.py, a child
process started on demand with the Isha bridge's venv python (reused, the bridge itself is never touched).

Rules: same Bearer token + Tailscale-only bind as every other route (checked by the handler BEFORE anything here runs);
audio is held in memory only (pipe to the worker, never written to disk) and is gone when the request ends; no audio or
text is ever logged; the result is roman letters only (stt_roman.guard: Devanagari is transliterated or dropped).
"""
from __future__ import annotations

import json
import os
import struct
import subprocess
import threading
import time

import stt_roman

HERE = os.path.dirname(os.path.abspath(__file__))
MAX_BODY = 1_000_000          # bytes of request body; over this = 413 (a 12 s chunk is ~385 KB)
MAX_SECONDS = 15.0            # app cuts chunks at 12 s
MIN_SECONDS = 0.2
RATE = 16000
WORKER_PY = os.environ.get("KB_STT_PYTHON", os.path.expanduser("~/isha-app/bridge/.venv/bin/python"))
WORKER = os.path.join(HERE, "stt_worker.py")
READY_TIMEOUT = 120           # first start loads the model
REQUEST_TIMEOUT = 40


class BadAudio(ValueError):
    """Request body is not usable audio (HTTP 400)."""


def parse_wav(data: bytes) -> bytes:
    """Validate a RIFF/WAVE body: PCM16, mono, 16 kHz, 0.2 to 15 s. Returns the raw PCM bytes. Raises BadAudio."""
    if len(data) < 44 or data[0:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise BadAudio("not a WAV file")
    pos, fmt, pcm = 12, None, None
    while pos + 8 <= len(data):
        cid, size = data[pos:pos + 4], struct.unpack("<I", data[pos + 4:pos + 8])[0]
        body = data[pos + 8:pos + 8 + size]
        if cid == b"fmt ":
            if len(body) < 16:
                raise BadAudio("bad fmt chunk")
            fmt = struct.unpack("<HHIIHH", body[:16])
        elif cid == b"data":
            pcm = body  # a truncated data chunk (streamed WAV) just takes what is there
            break
        pos += 8 + size + (size & 1)
    if fmt is None or pcm is None:
        raise BadAudio("missing fmt/data")
    tag, channels, rate, _br, _ba, bits = fmt
    if tag != 1 or channels != 1 or bits != 16 or rate != RATE:
        raise BadAudio("need 16 kHz mono 16-bit PCM")
    pcm = pcm[: len(pcm) - (len(pcm) % 2)]
    secs = len(pcm) / 2 / RATE
    if secs < MIN_SECONDS:
        raise BadAudio("too short")
    if secs > MAX_SECONDS:
        raise BadAudio("too long")
    return pcm


class WorkerBackend:
    """One persistent child process; requests are serialised (one speaker, short chunks)."""

    def __init__(self):
        self._lock = threading.Lock()
        self._proc: subprocess.Popen | None = None

    def _start(self):
        model = os.environ.get("KB_STT_MODEL", "") or default_model()
        env = dict(os.environ, KB_STT_MODEL=model, PYTHONDONTWRITEBYTECODE="1")
        self._proc = subprocess.Popen([WORKER_PY, WORKER], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                      stderr=subprocess.DEVNULL, env=env)
        self._readline(READY_TIMEOUT)  # {"ready": true}

    def _readline(self, timeout: float) -> dict:
        import select
        p = self._proc
        end = time.time() + timeout
        buf = b""
        while time.time() < end:
            r, _, _ = select.select([p.stdout], [], [], 0.5)
            if r:
                ch = os.read(p.stdout.fileno(), 65536)
                if not ch:
                    raise RuntimeError("worker closed")
                buf += ch
                if b"\n" in buf:
                    return json.loads(buf.split(b"\n", 1)[0])
            elif p.poll() is not None:
                raise RuntimeError("worker exited")
        raise TimeoutError("worker timeout")

    def transcribe(self, pcm: bytes) -> str:
        with self._lock:
            for attempt in (1, 2):
                try:
                    if self._proc is None or self._proc.poll() is not None:
                        self._start()
                    self._proc.stdin.write(struct.pack(">I", len(pcm)) + pcm)
                    self._proc.stdin.flush()
                    res = self._readline(REQUEST_TIMEOUT)
                    if "error" in res:
                        raise RuntimeError("worker error")
                    return str(res.get("text", ""))
                except Exception:
                    self.close()
                    if attempt == 2:
                        raise
            return ""

    def close(self):
        p, self._proc = self._proc, None
        if p is not None:
            try:
                p.kill()
                p.wait(timeout=3)
            except Exception:
                pass


def default_model() -> str:
    """Model folder chosen by the evaluation (see README); override with KB_STT_MODEL."""
    f = os.path.join(HERE, "stt_model.txt")
    try:
        v = open(f).read().strip()
        if v:
            return os.path.expanduser(v)
    except OSError:
        pass
    return "medium"


def transcribe(pcm: bytes, backend) -> str:
    """Audio in, roman-only text out. The last line of defence runs here even if the backend misbehaves."""
    text = backend.transcribe(pcm)
    return stt_roman.strip_non_roman(stt_roman.guard(text))
