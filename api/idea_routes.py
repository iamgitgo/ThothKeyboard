"""Idea System Phase 1 (A): POST /v1/idea -> raw idea note in MainSync/_New Notes Inbox/ + ideas-registry.json entry.

Rules (SPEC 11-30, MainSync Agent Contract):
- WRITE ONLY. The only files touched in MainSync: new `Idea YYYY-MM-DD HHMM.md` notes in `_New Notes Inbox/` (+ its README
  when missing) and `_Notes System/ideas-registry.json`. No existing note is ever edited, moved or deleted. Nothing read from
  the vault is ever returned to the phone (the answer is only {ok, saved, duplicate}).
- Body = the exact text Amit typed or dictated, byte for byte (no AI text, no tags). Frontmatter: curation_type, created, source.
- Atomic: note is written to a hidden temp file and hard-linked into place (never overwrites); registry via temp + os.replace.
- Idempotent by client id (registry), so an offline retry never makes a second note.
- Never logs text, ids or paths.
"""
from __future__ import annotations

import contextlib
import datetime
import fcntl
import hashlib
import json
import os
import re
import threading

MAINSYNC = os.environ.get("KB_MAINSYNC", os.path.expanduser("~/Obsidian/MainSync"))
INBOX_NAME = "_New Notes Inbox"
REGISTRY_REL = os.path.join("_Notes System", "ideas-registry.json")
README_TEXT = "Create new notes here. Write naturally. AI will organize them.\n"

MAX_BODY = 64_000          # raw request bytes (checked by the HTTP layer too)
MAX_TEXT = 20_000          # characters of idea text
SOURCES = ("lock", "keyboard", "share", "voice", "isha", "app")
ID_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")  # client id is never used as a filename

_lock = threading.Lock()


@contextlib.contextmanager
def registry_lock():
    """Thread lock + cross-process flock: the API server (save) and the Phase 2 jobs (triage, CLI) both rewrite the whole
    registry, so every load-modify-write must hold this. Re-entrant per thread is NOT supported: never nest."""
    with _lock:
        lockfile = os.environ.get("KB_IDEA_LOCK", os.path.expanduser("~/.hermes/locks/ideas-registry.lock"))  # outside the vault
        os.makedirs(os.path.dirname(lockfile), exist_ok=True)
        fd = os.open(lockfile, os.O_RDWR | os.O_CREAT, 0o644)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            yield
        finally:
            try:
                fcntl.flock(fd, fcntl.LOCK_UN)
            finally:
                os.close(fd)


class IdeaError(ValueError):
    """Short user-facing message, never contains the idea text."""


def inbox_dir() -> str:
    return os.path.join(MAINSYNC, INBOX_NAME)


def registry_path() -> str:
    return os.path.join(MAINSYNC, REGISTRY_REL)


def clean(text) -> str:
    if not isinstance(text, str):
        raise IdeaError("text missing")
    if "\x00" in text:
        raise IdeaError("bad text")
    if not text.strip():
        raise IdeaError("empty idea")
    if len(text) > MAX_TEXT:
        raise IdeaError("idea too long")
    return text


def _load_registry() -> dict:
    p = registry_path()
    if not os.path.exists(p):
        return {"version": 1, "ideas": []}
    with open(p, encoding="utf-8") as f:
        reg = json.load(f)
    if not isinstance(reg, dict) or not isinstance(reg.get("ideas"), list):
        raise RuntimeError("registry shape")  # refuse to overwrite something unexpected
    return reg


def _write_registry(reg: dict) -> None:
    p = registry_path()
    os.makedirs(os.path.dirname(p), exist_ok=True)
    tmp = os.path.join(os.path.dirname(p), ".ideas-registry.tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(reg, f, ensure_ascii=False, indent=2)
        f.write("\n")
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, p)


def _ensure_inbox() -> str:
    d = inbox_dir()
    os.makedirs(d, exist_ok=True)
    readme = os.path.join(d, "README.md")
    if not os.path.exists(readme):
        try:
            fd = os.open(readme, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o644)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(README_TEXT)
        except FileExistsError:
            pass
    return d


def render_note(text: str, source: str, created: str) -> bytes:
    head = f"---\ncuration_type: idea\ncreated: {created}\nsource: {source}\n---\n"
    body = text if text.endswith("\n") else text + "\n"
    return (head + body).encode("utf-8")


def _place(directory: str, data: bytes, now: datetime.datetime) -> str:
    """Write data to a hidden temp file then hard-link it to a free `Idea YYYY-MM-DD HHMM[ n].md`. Returns the file name."""
    stamp = now.strftime("%Y-%m-%d %H%M")
    tmp = os.path.join(directory, f".idea-{os.getpid()}-{threading.get_ident()}.tmp")
    with open(tmp, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    try:
        for n in range(1, 200):
            name = f"Idea {stamp}.md" if n == 1 else f"Idea {stamp} {n}.md"
            try:
                os.link(tmp, os.path.join(directory, name))  # fails if the name exists: never overwrites
                return name
            except FileExistsError:
                continue
        raise RuntimeError("no free name")
    finally:
        try:
            os.unlink(tmp)
        except OSError:
            pass


def save(client_id, text, source="app", now: datetime.datetime | None = None) -> dict:
    if not isinstance(client_id, str) or not ID_RE.match(client_id):
        raise IdeaError("bad id")
    if source not in SOURCES:
        raise IdeaError("bad source")
    text = clean(text)
    now = now or datetime.datetime.now()
    with registry_lock():
        reg = _load_registry()
        if any(e.get("client_id") == client_id for e in reg["ideas"]):
            return {"ok": True, "saved": True, "duplicate": True}
        data = render_note(text, source, now.isoformat(timespec="minutes"))
        name = _place(_ensure_inbox(), data, now)
        entry = {
            "client_id": client_id,
            "path": f"{INBOX_NAME}/{name}",
            "sha256": hashlib.sha256(data).hexdigest(),
            "state": "inbox",
            "source": source,
            "created": now.isoformat(timespec="seconds"),
            "history": [{"at": now.isoformat(timespec="seconds"), "event": "captured"}],
        }
        reg["ideas"].append(entry)
        try:
            _write_registry(reg)
        except Exception:
            try:  # keep note and registry consistent: remove only the file we just created
                os.unlink(os.path.join(inbox_dir(), name))
            except OSError:
                pass
            raise
        return {"ok": True, "saved": True, "duplicate": False}
