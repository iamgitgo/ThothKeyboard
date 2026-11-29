"""Thoth Keyboard Mac-side routes for phases 3-4 (send / capture / actions / clipboard).

Imported by keyboard_api.py. Every route is behind the same Bearer token + Tailscale-only bind.
Rules: nothing here logs text; actions with side effects (casting) run only when the phone taps.
Vault paths are overridable by env so tests can use a temp dir.
"""
from __future__ import annotations

import datetime
import os
import re
import subprocess
import threading
import time

VAULT = os.environ.get("KB_VAULT", os.path.expanduser("~/Obsidian/Agent Log/Agent Log"))
HERMES_QUEUE = os.path.join(VAULT, "Bot Notes", "Hermes", "Queue.md")
OPEN_LOOPS = os.path.join(VAULT, "Open Loops.md")
CAPTURE_DIR = os.path.join(VAULT, "Keyboard Inbox")
MAX_TEXT = 6000
_lock = threading.Lock()


def _atomic_write(path: str, data: str) -> None:
    tmp = f"{path}.tmp.{os.getpid()}"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(data)
    os.replace(tmp, path)


def _plain(text: str) -> str:
    """Vault-safe plain text: angle brackets and %% would break Obsidian rendering / queue parsing."""
    return text.replace("<", "").replace(">", "").replace("%%", "%")


def _oneline(text: str, limit: int = 600) -> str:
    return re.sub(r"\s+", " ", _plain(text)).strip()[:limit]


def send_text(target: str, text: str, now: datetime.datetime | None = None) -> str:
    """Write text to the chosen vault location. Returns a short human result (never the text)."""
    now = now or datetime.datetime.now()
    text = text.strip()
    if not text:
        raise ValueError("empty text")
    if len(text) > MAX_TEXT:
        raise ValueError("too long")
    stamp = now.strftime("%Y-%m-%d %H:%M")
    with _lock:
        if target == "hermes":
            # Bot queue: a Q task for Hermes (watcher executes it). Single line, appended after the header.
            line = f"- [ ] Q From keyboard {stamp}: {_oneline(text)}\n"
            body = open(HERMES_QUEUE, encoding="utf-8").read() if os.path.exists(HERMES_QUEUE) else ""
            if not body.endswith("\n") and body:
                body += "\n"
            _atomic_write(HERMES_QUEUE, body + line)
            return "Added to Hermes queue"
        if target == "loop":
            body = open(OPEN_LOOPS, encoding="utf-8").read()
            head = "## 📥 Keyboard intake (unsorted)"
            row = f"- {stamp} — {_oneline(text)}\n"
            if head in body:
                i = body.index(head)
                j = body.find("\n", i) + 1
                body = body[:j] + row + body[j:]
            else:
                marker = "## ⏳ QUEUED"
                block = f"{head}\n{row}\n"
                body = body.replace(marker, block + marker, 1) if marker in body else body + "\n" + block
            _atomic_write(OPEN_LOOPS, body)
            return "Added to Open Loops"
        if target == "vault":
            os.makedirs(CAPTURE_DIR, exist_ok=True)
            first = _oneline(text, 40) or "note"
            slug = re.sub(r"[^A-Za-z0-9]+", "-", first).strip("-")[:30] or "note"
            path = os.path.join(CAPTURE_DIR, f"{now.strftime('%Y-%m-%d %H%M%S')} {slug}.md")
            _atomic_write(path, f"---\ntype: capture\nsource: thoth-keyboard\ncreated: {now.isoformat(timespec='seconds')}\nstatus: inbox\n---\n\n{_plain(text)}\n")
            return "Saved to Obsidian inbox"
    raise ValueError("unknown target")


# ---------------- clipboard (in memory only; sync happens only when the phone taps) ----------------
_clips: list = []   # newest first, max 20, never written to disk or logs
CLIP_MAX = 20


def clip_push(text: str, set_mac_pasteboard: bool = True) -> None:
    text = text.strip("\n")
    if not text.strip():
        raise ValueError("empty text")
    if len(text) > MAX_TEXT:
        raise ValueError("too long")
    with _lock:
        if text in _clips:
            _clips.remove(text)
        _clips.insert(0, text)
        del _clips[CLIP_MAX:]
    if set_mac_pasteboard:
        subprocess.run(["/usr/bin/pbcopy"], input=text.encode("utf-8"), timeout=5, check=True)


def clip_list() -> list:
    """History = what the phone sent + the Mac's current pasteboard (read only when the phone asks)."""
    cur = ""
    try:
        cur = subprocess.run(["/usr/bin/pbpaste"], capture_output=True, timeout=5).stdout.decode("utf-8", "replace")
    except Exception:
        pass
    with _lock:
        items = list(_clips)
    cur = cur.strip("\n")
    if cur.strip() and len(cur) <= MAX_TEXT:
        items = [cur] + [c for c in items if c != cur]
    return items[:CLIP_MAX]


# ---------------- shortcut actions (explicit tap only) ----------------
TV_ADDR = os.environ.get("KB_TV_ADDR", "192.168.2.15:5555")
ADB = os.environ.get("KB_ADB", "/opt/homebrew/bin/adb")
YOGA_URI = "file:///sdcard/Movies/30%20Min%20Daily%20Yoga%20Routine%20for%20Beginners%20%28Follow%20Along%29.mp4"
HUB_DISPLAY = os.path.expanduser("~/Projects/Apps/Hub Display")
CAST_SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cast_hub.py")


ADB_PORT = os.environ.get("KB_ADB_PORT", "5039")  # dedicated adb server for TV actions (own daemon, own state)


def _adb(*args, timeout=15):
    return subprocess.run([ADB, "-P", ADB_PORT, "-s", TV_ADDR, *args], capture_output=True, text=True, timeout=timeout)


def _tv_connect() -> None:
    p = subprocess.run([ADB, "-P", ADB_PORT, "connect", TV_ADDR], capture_output=True, text=True, timeout=10)
    out = p.stdout
    print("tv connect:", (p.stdout + p.stderr).strip()[:120], flush=True)
    if "connected" not in out:
        raise RuntimeError("TV not reachable")


def action(name: str) -> str:
    if name == "yoga_tv":
        _tv_connect()
        r = _adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", YOGA_URI, "-t", "video/mp4",
                 "-n", "org.videolan.vlc/.gui.video.VideoPlayerActivity")
        if r.returncode != 0 or "Error" in r.stdout:
            raise RuntimeError("TV start failed")
        return "Yoga started on living-room TV"
    if name == "tv_pause":
        _tv_connect()
        _adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PAUSE")
        return "TV paused"
    if name == "nest_hub":
        r = subprocess.run(["/usr/bin/python3", CAST_SCRIPT], capture_output=True, text=True, timeout=60)
        if r.returncode != 0:
            raise RuntimeError("Cast failed")
        return "Cast sent to Nest Hub"
    raise ValueError("unknown action")


# ---------------- read-only status (HermesTiles widget + Ping tile) ----------------
BOT_NOTES = os.path.join(VAULT, "Bot Notes")
TITLE_MAX = 48


def _title(line: str) -> str:
    t = re.sub(r"^- \[ \]\s*", "", line.strip())
    t = re.sub(r"^Q\s+", "", t)
    t = re.sub(r"\s+", " ", _plain(t)).strip()
    return t if len(t) <= TITLE_MAX else t[:TITLE_MAX - 1].rstrip() + "\u2026"


def queue_open() -> dict:
    """Open `- [ ] Q ...` tasks across every Bot Notes/<bot>/Queue.md. Read only; titles truncated."""
    titles = []
    if os.path.isdir(BOT_NOTES):
        for bot in sorted(os.listdir(BOT_NOTES)):
            f = os.path.join(BOT_NOTES, bot, "Queue.md")
            if not os.path.isfile(f):
                continue
            for line in open(f, encoding="utf-8", errors="replace"):
                if line.startswith("- [ ] Q"):
                    titles.append(_title(line))
    return {"count": len(titles), "titles": titles[:3]}


def gateway_up() -> bool:
    """True when the Hermes gateway launchd job has a PID (read only)."""
    try:
        r = subprocess.run(["/bin/launchctl", "list", "ai.hermes.gateway"], capture_output=True, text=True, timeout=5)
        return r.returncode == 0 and '"PID"' in r.stdout
    except Exception:
        return False


def status() -> dict:
    return {"ok": True, "gateway": gateway_up(), "queue": queue_open()}
