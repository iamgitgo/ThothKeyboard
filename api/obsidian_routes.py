"""Thoth F: Hermes + Obsidian routes (capture with tags, remind me, project note, vault search, photo to text).

Imported by keyboard_api.py. Every route sits behind the same Bearer token + Tailscale-only bind (checked by the handler
BEFORE anything here runs). Rules:
- Vault writes: ONLY new files in Keyboard Inbox/ or one dated line APPENDED to a Projects page that is listed in
  Projects/_Projects.md. Nothing is edited, moved or deleted. MainSync is never read or written.
- Everything written into the vault is plain text: no angle brackets, no %% (see _plain), no tokens.
- Search is read-only and returns title + path + one short snippet, never note contents.
- Reminders are created only on an explicit second call (confirm=true) after the parse step showed what and when.
- No text, image or audio is ever logged; the OCR image goes to a child process through a pipe (never a file).
Paths are overridable by env so tests use a temp dir.
"""
from __future__ import annotations

import datetime
import os
import re
import shlex
import shutil
import subprocess
import threading

import mac_routes as M

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPTS_DIR = os.environ.get("KB_SCRIPTS_DIR", os.path.expanduser("~/.hermes/scripts"))
HERMES_BIN = os.environ.get("KB_HERMES") or "/Users/krisai/.hermes/hermes-agent/.hermes/bin/hermes"
HERMES_PROFILE = os.environ.get("KB_HERMES_PROFILE", "default")
RG = os.environ.get("KB_RG") or shutil.which("rg") or "/opt/homebrew/bin/rg"
OCR_BIN = os.environ.get("KB_OCR_BIN", os.path.join(HERE, "ocr_vision"))
OCR_SRC = os.path.join(HERE, "ocr_vision.swift")
OCR_MAX_BODY = 4_000_000
OCR_MAX_TEXT = 6000
_lock = threading.Lock()


def vault() -> str:
    return M.VAULT


def capture_dir() -> str:
    return M.CAPTURE_DIR


# ---------------------------------------------------------------- 12 / 18: capture with tags
TAG_RE = re.compile(r"(?<![\w#])#([A-Za-z][A-Za-z0-9_-]{0,23})")
MAX_TAGS = 6


def clean_tags(tags, text: str = "") -> list:
    """Lower-case tag words (no #), from the chips plus #hashtags typed in the text. Order kept, unique, max MAX_TAGS."""
    out = []
    raw = list(tags or []) if isinstance(tags, (list, tuple)) else []
    raw += TAG_RE.findall(text or "")
    for t in raw:
        t = re.sub(r"[^a-z0-9_-]", "", str(t).lstrip("#").lower())[:24]
        if t and t[0].isalpha() and t not in out:
            out.append(t)
    return out[:MAX_TAGS]


def capture(text: str, tags=None, now: datetime.datetime | None = None) -> dict:
    """New note in Keyboard Inbox (never overwrites). Returns {"result", "file", "tags"}."""
    now = now or datetime.datetime.now()
    text = (text or "").strip()
    if not text:
        raise ValueError("empty text")
    if len(text) > M.MAX_TEXT:
        raise ValueError("too long")
    tg = clean_tags(tags, text)
    d = capture_dir()
    os.makedirs(d, exist_ok=True)
    first = M._oneline(re.sub(r"#\w+", "", text), 40) or "note"
    slug = re.sub(r"[^A-Za-z0-9]+", "-", first).strip("-")[:30] or "note"
    base = f"{now.strftime('%Y-%m-%d %H%M%S')} {slug}"
    fm = ["---", "type: capture", "source: thoth-keyboard", f"created: {now.isoformat(timespec='seconds')}", "status: inbox"]
    if tg:
        fm.append("tags: [" + ", ".join(tg) + "]")
    body = "\n".join(fm) + "\n---\n\n" + M._plain(text) + "\n"
    with _lock:
        n = 0
        while True:
            name = base + (f" {n}" if n else "") + ".md"
            path = os.path.join(d, name)
            try:
                with open(path, "x", encoding="utf-8") as f:  # 'x' = never overwrite an existing note
                    f.write(body)
                break
            except FileExistsError:
                n += 1
                if n > 50:
                    raise
    return {"result": "Saved to Obsidian inbox" + (" (" + " ".join("#" + t for t in tg) + ")" if tg else ""), "file": name, "tags": tg}


# ---------------------------------------------------------------- 13: remind me
WEEKDAYS = {"monday": 0, "mon": 0, "tuesday": 1, "tue": 1, "tues": 1, "wednesday": 2, "wed": 2, "thursday": 3, "thu": 3,
            "thur": 3, "thurs": 3, "friday": 4, "fri": 4, "saturday": 5, "sat": 5, "sunday": 6, "sun": 6}
MONTHS = {"jan": 1, "january": 1, "feb": 2, "february": 2, "mar": 3, "march": 3, "apr": 4, "april": 4, "may": 5, "jun": 6,
          "june": 6, "jul": 7, "july": 7, "aug": 8, "august": 8, "sep": 9, "sept": 9, "september": 9, "oct": 10, "october": 10,
          "nov": 11, "november": 11, "dec": 12, "december": 12}
PARTS = {"morning": 9, "subah": 9, "afternoon": 14, "dopahar": 14, "evening": 18, "shaam": 18, "night": 20, "raat": 20, "tonight": 20}
DEFAULT_HOUR = 9
MAX_DAYS = 366


class RemindError(ValueError):
    """User-facing parse problem (HTTP 400 with a short message)."""


def _human(when: datetime.datetime, now: datetime.datetime) -> str:
    t = when.strftime("%I:%M %p").lstrip("0")
    days = (when.date() - now.date()).days
    if days == 0:
        return f"Today {t}"
    if days == 1:
        return f"Tomorrow {t}"
    if 1 < days < 7:
        return f"{when.strftime('%A')} {t}"
    return f"{when.strftime('%a %b')} {when.day}, {when.year}, {t}"


def parse_remind(text: str, now: datetime.datetime | None = None) -> dict:
    """'remind me 5pm call X' -> {"what", "when" (naive local datetime), "human"}. Raises RemindError.
    Understands: in N minutes/hours/days/weeks, today/tonight/tomorrow/kal/parso, weekdays (+next), 'Dec 5' / '5 Dec' / '12/5' / ISO,
    5pm / 5:30 pm / 17:30 / noon / midnight, morning/afternoon/evening/night (and subah/shaam/raat). Date only = 9:00 AM."""
    now = (now or datetime.datetime.now()).replace(second=0, microsecond=0)
    s = " ".join((text or "").split())
    if not s:
        raise RemindError("Type something like: remind me 5pm call Rahul")
    if len(s) > 400:
        raise RemindError("Too long for a reminder")
    spans = []  # (start, end) of everything that is time words, removed from the "what"
    low = s.lower()

    def find(rx, flags=re.I):
        m = re.search(rx, s, flags)
        if m:
            spans.append(m.span())
        return m

    wd_driven = False
    when = None  # relative result (datetime)
    day = None   # date
    hour = minute = None
    ampm = None

    m = find(r"\bin\s+(an?|\d{1,3}|half\s+an?)\s*(minutes?|mins?|hours?|hrs?|days?|weeks?)\b")
    if m:
        q = m.group(1).lower()
        n = 1 if q in ("a", "an") else (0.5 if q.startswith("half") else int(q))
        u = m.group(2).lower()
        delta = (datetime.timedelta(minutes=n) if u.startswith("min") else
                 datetime.timedelta(hours=n) if u.startswith(("hour", "hr")) else
                 datetime.timedelta(days=n) if u.startswith("day") else datetime.timedelta(weeks=n))
        when = now + delta
        if u.startswith(("day", "week")):  # keep the wall clock time unless a time was also said
            day = when.date(); when = None
    if when is None:
        m = find(r"\b(today|tonight|tomorrow|tmrw|tmr|kal|parso|day after tomorrow)\b")
        if m:
            w = m.group(1).lower()
            if w in ("today", "tonight"):
                day = now.date()
                if w == "tonight":
                    hour, ampm = 8, "pm"
            elif w in ("parso", "day after tomorrow"):
                day = now.date() + datetime.timedelta(days=2)
            else:
                day = now.date() + datetime.timedelta(days=1)
        if day is None:
            m = find(r"\b(?:on\s+|next\s+|this\s+)?(" + "|".join(sorted(WEEKDAYS, key=len, reverse=True)) + r")\b")
            if m:
                wd = WEEKDAYS[m.group(1).lower()]
                day = now.date() + datetime.timedelta(days=(wd - now.weekday()) % 7)  # today if it is that weekday
                wd_driven = True
        if day is None:
            m = find(r"\b(\d{4})-(\d{1,2})-(\d{1,2})\b")
            if m:
                try:
                    day = datetime.date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
                except ValueError:
                    raise RemindError("That date does not exist")
        if day is None:
            m = find(r"\b(?:on\s+)?(" + "|".join(sorted(MONTHS, key=len, reverse=True)) + r")\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?!\s*(?:am|pm|:))")
            mon = day_n = None
            if m:
                mon, day_n = MONTHS[m.group(1).lower()], int(m.group(2))
            else:
                m = find(r"\b(?:on\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(" + "|".join(sorted(MONTHS, key=len, reverse=True)) + r")\b")
                if m:
                    mon, day_n = MONTHS[m.group(2).lower()], int(m.group(1))
            if mon:
                try:
                    day = datetime.date(now.year, mon, day_n)
                except ValueError:
                    raise RemindError("That date does not exist")
                if day < now.date():
                    day = day.replace(year=now.year + 1)
        if day is None:
            m = find(r"\b(?:on\s+)?(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b(?!\s*(?:am|pm))")
            if m:
                mo, dd = int(m.group(1)), int(m.group(2))
                yr = int(m.group(3)) if m.group(3) else now.year
                yr += 2000 if yr < 100 else 0
                try:
                    day = datetime.date(yr, mo, dd)
                except ValueError:
                    raise RemindError("That date does not exist")
                if not m.group(3) and day < now.date():
                    day = day.replace(year=now.year + 1)
        # clock time
        if hour is None:
            m = find(r"\b(?:at\s+|by\s+|around\s+)?(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)(?![a-z])")
            if m:
                hour, minute, ampm = int(m.group(1)), int(m.group(2) or 0), m.group(3)[0].lower() + "m"
            else:
                m = find(r"\b(?:at\s+|by\s+)?([01]?\d|2[0-3]):([0-5]\d)\b")
                if m:
                    hour, minute = int(m.group(1)), int(m.group(2))
                else:
                    m = find(r"\bat\s+(\d{1,2})(?![\d:/])\b")
                    if m:
                        hour, minute = int(m.group(1)), 0
                        ampm = "?"  # bare hour: decide below
        if hour is None:
            m = find(r"\b(noon|midday|midnight)\b")
            if m:
                hour, minute, ampm = (12, 0, "24") if m.group(1).lower() != "midnight" else (0, 0, "24")
        if hour is None:
            m = find(r"\b(this\s+)?(" + "|".join(PARTS) + r")\b")
            if m:
                hour, minute, ampm = PARTS[m.group(2).lower()], 0, "24"
        if hour is not None and ampm in ("am", "pm"):
            if not 1 <= hour <= 12:
                raise RemindError("That hour does not look right")
            hour = hour % 12 + (12 if ampm == "pm" else 0)
        elif hour is not None and ampm == "?":
            if not 1 <= hour <= 12 and hour != 0:
                if hour > 23:
                    raise RemindError("That hour does not look right")
            elif hour <= 12:
                # bare hour: nearest future occurrence on the chosen day (1-6 lean pm, 7-11 lean am for another day)
                cands = [h for h in ((hour % 12), (hour % 12) + 12)]
                if day is None or day == now.date():
                    fut = [h for h in cands if datetime.datetime.combine(now.date(), datetime.time(h, minute or 0)) > now]
                    hour = fut[0] if fut else cands[0]
                else:
                    hour = cands[1] if 1 <= hour <= 6 else cands[0] if hour != 12 else 12
        elif hour is not None and ampm == "24":
            pass
        elif hour is not None and not 0 <= hour <= 23:
            raise RemindError("That hour does not look right")

    if when is None:
        if day is None and hour is None:
            raise RemindError("I could not find a time. Try: remind me 5pm call Rahul")
        if day is None:
            day = now.date()
            when = datetime.datetime.combine(day, datetime.time(hour, minute or 0))
            if when <= now:
                when += datetime.timedelta(days=1)
        else:
            h = DEFAULT_HOUR if hour is None else hour
            when = datetime.datetime.combine(day, datetime.time(h, minute or 0))
            if wd_driven and when <= now:  # "friday 5pm" said on a Friday evening = next Friday
                when += datetime.timedelta(days=7)
    if when <= now:
        raise RemindError("That time has already passed")
    if when > now + datetime.timedelta(days=MAX_DAYS):
        raise RemindError("Too far ahead (max one year)")

    # what = text without the time words and the leading 'remind me (to)'
    keep = list(s)
    for a, b in spans:
        for i in range(a, b):
            keep[i] = "\0"
    what = "".join(c for c in keep if c != "\0")
    what = re.sub(r"^\s*(please\s+)?(set\s+(a\s+)?)?remind(er)?(\s+me)?(\s+to|\s+about|\s*:)?\s*", "", what, flags=re.I)
    what = re.sub(r"^\s*(to|that|about|ki|ko)\s+", "", what, flags=re.I)
    what = re.sub(r"\b(at|on|by|in|next|this)\s*$", "", what.strip(), flags=re.I)
    what = re.sub(r"^[\s,.:;-]+|[\s,.:;-]+$", "", " ".join(what.split()))
    what = M._oneline(what, 200)
    if not what:
        raise RemindError("What should I remind you about? Try: remind me 5pm call Rahul")
    return {"what": what, "when": when, "human": _human(when, now)}


def _hermes_create(schedule: str, name: str, script_name: str) -> str:
    cmd = [HERMES_BIN, "-p", HERMES_PROFILE, "cron", "create", schedule, "--name", name, "--deliver", "telegram",
           "--no-agent", "--script", script_name]
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=40)
    m = re.search(r"Created job:\s*([0-9a-f]{6,})", p.stdout or "")
    if p.returncode != 0 or not m:
        raise RuntimeError("hermes cron create failed")
    return m.group(1)


def create_reminder(text: str, now: datetime.datetime | None = None) -> dict:
    """Parse again (never trusts an earlier parse) and create ONE Hermes one-shot cron job delivered to Telegram.
    The job is a no-agent script that prints the plain reminder: no LLM, no tools, no free-form prompt."""
    now = now or datetime.datetime.now()
    p = parse_remind(text, now)
    when, what = p["when"], p["what"]
    stamp = now.strftime("%Y%m%d-%H%M%S")
    script_name = f"thoth-remind-{stamp}-{os.getpid() % 1000:03d}-{int(now.microsecond / 1000):03d}.sh"
    os.makedirs(SCRIPTS_DIR, exist_ok=True)
    path = os.path.join(SCRIPTS_DIR, script_name)
    line = "Reminder: " + what
    with _lock:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o700)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write("#!/bin/bash\n# Created by Thoth Keyboard (remind me). Prints one plain reminder line.\n"
                    f"echo {shlex.quote(line)}\n")
    try:
        jid = _hermes_create(when.strftime("%Y-%m-%dT%H:%M:%S"), ("Reminder: " + what)[:60], script_name)
    except Exception:
        try:
            os.remove(path)
        except OSError:
            pass
        raise
    return {"result": f"Reminder set: {p['human']} - {what}", "id": jid, "what": what, "when": when.isoformat(timespec="minutes"), "human": p["human"]}


# ---------------------------------------------------------------- 14: project note (append only)
PROJECTS_DIR = "Projects"
FROM_KEYBOARD = "## From keyboard"
_PAGE_RE = re.compile(r"\[\[Projects/([^\]|#\\]+?)(?:\|[^\]]*)?\]\]")


def _projects_page() -> str:
    return os.path.join(vault(), PROJECTS_DIR, "_Projects.md")


def _safe_stem(stem: str) -> bool:
    return bool(stem) and len(stem) <= 120 and not stem.startswith(".") and not stem.startswith("_") \
        and not re.search(r"[\\/\0:]|\.\.", stem)


def project_list() -> list:
    """Projects named in _Projects.md that have a real page: [{"id": page stem, "name": short name}]. Read only."""
    try:
        body = open(_projects_page(), encoding="utf-8", errors="replace").read()
    except OSError:
        return []
    out, seen = [], set()
    for line in body.splitlines():
        if not line.startswith("|"):
            continue
        m = _PAGE_RE.search(line)
        if not m:
            continue
        stem = m.group(1).strip()
        if stem in seen or not _safe_stem(stem) or not os.path.isfile(os.path.join(vault(), PROJECTS_DIR, stem + ".md")):
            continue
        b = re.search(r"\*\*(.+?)\*\*", line)
        name = re.sub(r"\s*\(.*$", "", b.group(1)) if b else stem
        name = M._oneline(re.sub(r"[*_`\[\]]", "", name), 40) or stem
        seen.add(stem)
        out.append({"id": stem, "name": name})
    return out


def _project_file(pid: str) -> str:
    """Resolve a picked id to its file. Only ids that project_list() returns are accepted; must stay inside Projects/."""
    if not isinstance(pid, str) or not _safe_stem(pid) or pid not in {p["id"] for p in project_list()}:
        raise ValueError("unknown project")
    path = os.path.join(vault(), PROJECTS_DIR, pid + ".md")
    root = os.path.realpath(os.path.join(vault(), PROJECTS_DIR))
    real = os.path.realpath(path)
    if os.path.islink(path) or os.path.dirname(real) != root or "MainSync" in real:
        raise ValueError("unknown project")
    return path


def project_note(pid: str, text: str, now: datetime.datetime | None = None) -> dict:
    """Append one dated line under a trailing '## From keyboard' heading (heading added at the end if the page's last
    heading is something else). Pure append: every existing byte stays where it is."""
    now = now or datetime.datetime.now()
    text = M._oneline(text or "", 600)
    if not text:
        raise ValueError("empty text")
    path = _project_file(pid)
    stamp = now.strftime("%Y-%m-%d %H:%M")
    with _lock:
        with open(path, "rb") as f:
            existing = f.read()
        s = existing.decode("utf-8", "replace")
        headings = re.findall(r"^#{1,6}\s+.*$", s, flags=re.M)
        last_is_ours = bool(headings) and headings[-1].strip().lower() == FROM_KEYBOARD.lower()
        add = ""
        if existing and not existing.endswith(b"\n"):
            add += "\n"
        if not last_is_ours:
            add += f"\n{FROM_KEYBOARD}\n"
        add += f"- {stamp} - {text}\n"
        fd = os.open(path, os.O_WRONLY | os.O_APPEND)  # append only: cannot touch earlier bytes
        try:
            os.write(fd, add.encode("utf-8"))
            os.fsync(fd)
        finally:
            os.close(fd)
    return {"result": f"Added to {pid}", "project": pid}


# ---------------------------------------------------------------- 15: vault search (read only)
SKIP_DIRS = {".obsidian", ".git", ".trash", "MainSync", "graphify-out", "Bot Notes", "node_modules", "Templates"}
SKIP_SENS = re.compile(r"^sensitivity:\s*(private|secret|restricted|confidential)\b", re.I | re.M)
SECRET_LINE = re.compile(r"(?i)(password|passwd|passcode|secret|token|api[_ -]?key|bearer|authorization|private key|sk-[A-Za-z0-9]{8,}|ghp_[A-Za-z0-9]{8,})")
MAX_RESULTS = 8
SNIPPET_MAX = 110
Q_MAX = 60


def clean_query(q) -> str:
    q = re.sub(r"[\x00-\x1f\x7f]", " ", str(q or ""))
    q = re.sub(r"[\[\]]", "", q)
    q = " ".join(q.split())[:Q_MAX]
    if len(q) < 2:
        raise ValueError("query too short")
    return q


def _snippet(line: str) -> str:
    line = M._oneline(re.sub(r"^[#>\-\*\s\d.\[\]|]+", "", line), SNIPPET_MAX)
    if SECRET_LINE.search(line):
        return "(hidden)"
    return line


def _first_line(path: str) -> str:
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            head = f.read(4000)
    except OSError:
        return ""
    if head.startswith("---"):
        end = head.find("\n---", 3)
        head = head[end + 4:] if end > 0 else head
    for ln in head.splitlines():
        t = ln.strip()
        if t and not t.startswith("#") and not t.startswith("|--"):
            return _snippet(t)
    return ""


def _private(path: str) -> bool:
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            head = f.read(600)
    except OSError:
        return True
    return head.startswith("---") and bool(SKIP_SENS.search(head))


def _walk_notes():
    root = vault()
    for dp, dn, fn in os.walk(root):  # followlinks=False: symlinks are not entered
        dn[:] = [d for d in dn if d not in SKIP_DIRS and not d.startswith(".")]
        for f in fn:
            if f.endswith(".md") and not f.startswith("."):
                yield os.path.join(dp, f)


def vault_search(q: str) -> dict:
    """Notes whose title matches, then notes whose text matches. Returns title + relative path + the link to insert + one
    short snippet. Never returns more than MAX_RESULTS rows or any text beyond one line each."""
    q = clean_query(q)
    root = os.path.realpath(vault())
    words = [w for w in re.split(r"\s+", q.lower()) if w]
    notes = []
    for p in _walk_notes():
        notes.append(p)
        if len(notes) > 30000:
            break
    stems = {}
    for p in notes:
        stems[os.path.splitext(os.path.basename(p))[0]] = stems.get(os.path.splitext(os.path.basename(p))[0], 0) + 1
    rows, seen = [], set()

    def add(p, snippet=None):
        real = os.path.realpath(p)
        if not real.startswith(root + os.sep) or p in seen or len(rows) >= MAX_RESULTS:
            return
        if _private(p):
            return
        seen.add(p)
        rel = os.path.relpath(p, vault())
        stem = os.path.splitext(os.path.basename(p))[0]
        link = stem if stems.get(stem, 1) == 1 else os.path.splitext(rel)[0]
        rows.append({"title": stem, "path": rel, "link": "[[" + link + "]]", "snippet": snippet if snippet is not None else _first_line(p)})

    title_hits = [p for p in notes if all(w in os.path.splitext(os.path.basename(p))[0].lower() for w in words)]
    title_hits.sort(key=lambda p: (not os.path.splitext(os.path.basename(p))[0].lower().startswith(words[0]), len(os.path.basename(p)), p))
    for p in title_hits:
        add(p)
    if len(rows) < MAX_RESULTS:
        globs = []
        for d in SKIP_DIRS:
            globs += ["-g", f"!{d}/**"]
        # cwd = vault root and search "." so the !globs are relative to the vault; the query is an -e argument after
        # all options and a "--", so it can never be read as a flag. Results are filtered again below.
        cmd = [RG, "-i", "-F", "-m", "1", "-n", "--null", "--no-heading", "--no-messages", "--max-filesize", "1M", "-g", "*.md", *globs, "-e", q, "--", "."]
        try:
            out = subprocess.run(cmd, capture_output=True, timeout=8, cwd=vault()).stdout.decode("utf-8", "replace")
        except Exception:
            out = ""
        for ln in out.splitlines():
            path, _, rest = ln.partition("\0")
            if not path or not rest:
                continue
            rel = os.path.normpath(path)
            if set(rel.split(os.sep)) & SKIP_DIRS or any(part.startswith(".") for part in rel.split(os.sep)):
                continue
            _, _, line = rest.partition(":")
            add(os.path.join(vault(), rel), _snippet(line))
            if len(rows) >= MAX_RESULTS:
                break
    return {"items": rows, "count": len(rows)}


# ---------------------------------------------------------------- 17: photo / screenshot to text
_MAGIC = ((b"\xff\xd8\xff", "jpeg"), (b"\x89PNG\r\n\x1a\n", "png"))


def image_kind(data: bytes):
    for sig, kind in _MAGIC:
        if data.startswith(sig):
            return kind
    return None


def _ensure_ocr_bin() -> str:
    if os.path.isfile(OCR_BIN) and os.access(OCR_BIN, os.X_OK):
        return OCR_BIN
    if not os.path.isfile(OCR_SRC):
        raise RuntimeError("ocr helper missing")
    subprocess.run(["/usr/bin/swiftc", "-O", OCR_SRC, "-o", OCR_BIN], check=True, capture_output=True, timeout=240)
    return OCR_BIN


def ocr_text(data: bytes) -> str:
    """Apple Vision on the Mac. The image goes to the child on stdin and is never written to disk. Devanagari is
    transliterated to roman (Amit's no-Devanagari rule) or dropped."""
    if not data or len(data) > OCR_MAX_BODY:
        raise ValueError("bad size")
    if image_kind(data) is None:
        raise ValueError("not a JPEG or PNG")
    p = subprocess.run([_ensure_ocr_bin()], input=data, capture_output=True, timeout=45)
    if p.returncode != 0:
        raise RuntimeError("ocr failed")
    text = p.stdout.decode("utf-8", "replace").strip()
    try:
        import stt_roman
        if stt_roman.contains_dev(text):
            text = stt_roman.guard(text)
    except Exception:
        pass
    return text[:OCR_MAX_TEXT]
