#!/usr/bin/env python3
"""Thoth Hinglish speech worker. Runs under the Isha bridge's venv python (it has faster-whisper); NOT part of the bridge.

Spawned and fed by stt_route.py over a pipe: it reads [4-byte big-endian length][PCM16 16 kHz mono] frames from stdin
and answers one JSON line per frame on stdout: {"text": "..."} (roman letters only). The audio only ever exists in this
process's memory (no temp file, no cache, no log); text is never logged. Exits by itself after KB_STT_IDLE seconds
without a request (the parent starts it again on demand), so the model is not held in RAM all day.

Decoding recipe is the winner of the 11-29 evaluation (see README "Hinglish dictation"): multilingual model, roman
Hinglish initial prompt, final guard that transliterates or drops any non-roman script.
"""
import json
import os
import struct
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import stt_roman  # noqa: E402

MODEL = os.environ.get("KB_STT_MODEL", "")
LANGUAGE = os.environ.get("KB_STT_LANG", "en") or None       # "en" (winner: roman Hinglish prompt) | "hi" | "" (auto)
PROMPT = os.environ.get(
    "KB_STT_PROMPT",
    "Haan bhai, main theek hoon. Aap batao, kya haal hai? Order kal tak aa jayega, tension mat lo.")
IDLE_EXIT_S = int(os.environ.get("KB_STT_IDLE", "1800"))
BEAM = int(os.environ.get("KB_STT_BEAM", "5"))
MIN_RMS = 120.0          # quieter than this = silence, do not even run the model
MIN_LOGPROB = -1.15      # Isha rule: average segment log-probability below this is rubbish
MAX_NO_SPEECH = 0.6

# Phrases Whisper invents on silence / noise (Isha bridge learnings). Dropped when they are the WHOLE output.
HALLUCINATIONS = {
    "thank you", "thanks", "thanks for watching", "thank you for watching", "thank you very much",
    "i hope you enjoyed it", "please subscribe", "subscribe", "bye", "bye bye", "you", "so", "okay", "ok",
    "subtitles by the amara.org community", "cough cough cough", "shukriya", "dhanyavaad", "thank you so much",
}


def is_hallucination(text: str) -> bool:
    t = "".join(ch for ch in text.lower() if ch.isalnum() or ch == " ").strip()
    t = " ".join(t.split())
    if not t:
        return True
    if t in HALLUCINATIONS:
        return True
    words = t.split()
    # the same word / short phrase looped (Whisper repetition failure)
    if len(words) >= 6 and len(set(words)) <= 2:
        return True
    return False


def pcm_to_float(pcm: bytes):
    import numpy as np
    a = np.frombuffer(pcm, dtype="<i2").astype("float32")
    return a / 32768.0, float(np.sqrt(np.mean(a * a))) if len(a) else 0.0


def transcribe(model, pcm: bytes) -> str:
    audio, rms = pcm_to_float(pcm)
    if rms < MIN_RMS:
        return ""
    segs, _info = model.transcribe(
        audio, language=LANGUAGE, initial_prompt=PROMPT or None, beam_size=BEAM, temperature=0.0,
        condition_on_previous_text=False, vad_filter=False)
    parts = []
    for s in segs:
        if s.avg_logprob < MIN_LOGPROB or s.no_speech_prob > MAX_NO_SPEECH:
            continue
        parts.append(s.text.strip())
    text = stt_roman.guard(" ".join(parts))          # HARD GUARD: no Devanagari (or any non-roman script) leaves here
    text = stt_roman.strip_non_roman(text)
    return "" if is_hallucination(text) else text


def read_exact(f, n):
    buf = b""
    while len(buf) < n:
        part = f.read(n - len(buf))
        if not part:
            return None
        buf += part
    return buf


def main():
    from faster_whisper import WhisperModel
    if not MODEL:
        sys.exit("KB_STT_MODEL not set")
    model = WhisperModel(MODEL, device="cpu", compute_type="int8", cpu_threads=int(os.environ.get("KB_STT_THREADS", "8")))
    # warm-up on one second of silence so the first real chunk is not slow
    import numpy as np
    list(model.transcribe(np.zeros(16000, dtype="float32"), language=LANGUAGE)[0])
    out = sys.stdout
    out.write(json.dumps({"ready": True}) + "\n")
    out.flush()
    import select
    stdin = sys.stdin.buffer
    last = time.time()
    while True:
        r, _, _ = select.select([stdin], [], [], 5)
        if not r:
            if time.time() - last > IDLE_EXIT_S:
                return
            continue
        head = read_exact(stdin, 4)
        if head is None:
            return
        n = struct.unpack(">I", head)[0]
        pcm = read_exact(stdin, n)
        if pcm is None:
            return
        last = time.time()
        try:
            text = transcribe(model, pcm)
            out.write(json.dumps({"text": text}, ensure_ascii=True) + "\n")
        except Exception as e:  # never include audio or text
            out.write(json.dumps({"error": type(e).__name__}) + "\n")
        out.flush()
        last = time.time()


if __name__ == "__main__":
    main()
