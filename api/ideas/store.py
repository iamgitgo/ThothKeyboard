"""Registry I/O, lifecycle states and the organizer-property writer.

Hard rules (SPEC 11-30, MainSync Agent Contract):
- the registry (`_Notes System/ideas-registry.json`) is the only place AI output is stored; note bodies are never touched
- the only edit ever made to a note is ADDING curation_* frontmatter lines to a note in `_New Notes Inbox/`, only when its
  sha256 still equals the registry hash, and only if the body bytes are identical before and after (checked before replace)
- promoted / dropped are set only by an explicit call (CLI or POST /v1/idea/{id}/state), never by a job
- curation-registry.json is never opened here
"""
from __future__ import annotations

import datetime
import difflib
import hashlib
import json
import os
import re
import sys

_API = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if _API not in sys.path:
    sys.path.insert(0, _API)
import idea_routes as IR  # noqa: E402  (Phase 1: registry format, lock, inbox paths)

IdeaError = IR.IdeaError

AREAS = ("Business", "Personal", "Health", "Learning", "Spirituality", "Creative", "Technology", "General")
TOPICS_STARTER = ("Mon Fragrance", "Packaging", "Brands and Websites", "AI and Apps", "Content and Film", "Sourcing",
                  "Money and Tax", "Family", "Beauty Influencers", "Other")
STATES = ("inbox", "triaged", "active", "parked", "promoted", "dropped")
MANUAL_ONLY = ("promoted", "dropped")   # only an explicit tap/command may set these
PARK_AFTER_DAYS = 30
STUCK_HOURS = 48
MAX_WHEN = 120
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


# ----------------------------------------------------------------------------- paths
def mainsync() -> str:
    return IR.MAINSYNC


def agentlog() -> str:
    return os.environ.get("KB_AGENTLOG", os.path.expanduser("~/Obsidian/Agent Log/Agent Log"))


def system_dir() -> str:
    return os.path.join(mainsync(), "_Notes System")


def dashboard_path() -> str:
    return os.path.join(system_dir(), "Ideas Dashboard.md")


def reviews_dir() -> str:
    return os.path.join(system_dir(), "Idea Reviews")


def vault_name() -> str:
    return os.environ.get("KB_VAULT_NAME", "MainSync")


# ----------------------------------------------------------------------------- time
def iso(dt: datetime.datetime) -> str:
    return dt.isoformat(timespec="seconds")


def parse_iso(s):
    try:
        return datetime.datetime.fromisoformat(s)
    except Exception:
        return None


def today(now: datetime.datetime) -> str:
    return now.strftime("%Y-%m-%d")


# ----------------------------------------------------------------------------- text hygiene (model output is untrusted)
_CTRL = re.compile(r"[\x00-\x1f\x7f\u2028\u2029]")


def one_line(s, cap: int = 120) -> str:
    """Single line, no control chars, no markup that could break a dashboard row, hard length cap."""
    s = _CTRL.sub(" ", str(s or ""))
    s = re.sub(r"[\[\]<>|`]", "", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s[:cap]


# ----------------------------------------------------------------------------- registry
def read() -> dict:
    """Lock-free read (writers replace the file atomically)."""
    return IR._load_registry()


def mutate(fn):
    """Load -> fn(reg) -> atomic write, under the shared (thread + flock) registry lock. Never nest."""
    with IR.registry_lock():
        reg = IR._load_registry()
        out = fn(reg)
        IR._write_registry(reg)
        return out


def meta(reg: dict) -> dict:
    m = reg.setdefault("meta", {})
    m.setdefault("digest_mode", "needs-decision-only")
    m.setdefault("project_topics", {})
    m.setdefault("seen", {})
    m.setdefault("topic_cooldown", {})
    m.setdefault("reviews", {})
    m.setdefault("asked_mapping", [])
    return m


def find(reg: dict, ref: str) -> dict:
    """Resolve an idea by exact client id, unique client-id prefix, or the note's `Idea YYYY-MM-DD HHMM` name."""
    ref = (ref or "").strip()
    if not ref:
        raise IdeaError("idea id missing")
    ideas = reg["ideas"]
    exact = [e for e in ideas if e.get("client_id") == ref]
    if exact:
        return exact[0]
    hits = [e for e in ideas if str(e.get("client_id", "")).startswith(ref)]
    if not hits:
        hits = [e for e in ideas if os.path.basename(str(e.get("path", ""))) in (ref, ref + ".md")]
    if len(hits) == 1:
        return hits[0]
    raise IdeaError("no such idea" if not hits else "id is ambiguous")


def log(entry: dict, now: datetime.datetime, event: str, **kw) -> None:
    h = {"at": iso(now), "event": event}
    h.update({k: v for k, v in kw.items() if v is not None})
    entry.setdefault("history", []).append(h)
    del entry["history"][:-60]  # bounded


def title_of(e: dict) -> str:
    return one_line(e.get("title") or os.path.basename(str(e.get("path", ""))).replace(".md", "") or "idea", 90)


def is_container(e: dict) -> bool:
    return bool(e.get("split_into"))


def visible(reg: dict):
    """Ideas the user sees: every entry except a split parent (its parts stand in for it)."""
    return [e for e in reg["ideas"] if not is_container(e)]


def note_url(e: dict) -> str:
    from urllib.parse import quote
    p = str(e.get("path", ""))
    if p.endswith(".md"):
        p = p[:-3]
    return "obsidian://open?vault=%s&file=%s" % (quote(vault_name(), safe=""), quote(p, safe=""))


# ----------------------------------------------------------------------------- validation
def validate_area(area) -> str:
    if area not in AREAS:
        raise IdeaError("area outside enum")
    return area


def _norm_topic(s: str) -> str:
    return re.sub(r"[^a-z0-9 ]", "", s.lower()).replace(" and ", " ").strip()


def validate_topics(topics, known=()) -> list:
    """1-3 topics. Reuse the vocabulary (exact, case-insensitive or a near-duplicate); a new topic is allowed."""
    if not isinstance(topics, (list, tuple)) or not topics:
        raise IdeaError("topics missing")
    vocab = list(dict.fromkeys(list(TOPICS_STARTER) + [str(k) for k in known]))
    out = []
    for t in topics:
        t = one_line(t, 40)
        if not t:
            continue
        pick = None
        for v in vocab:
            if _norm_topic(v) == _norm_topic(t):
                pick = v
                break
        if pick is None:
            close = difflib.get_close_matches(_norm_topic(t), [_norm_topic(v) for v in vocab], n=1, cutoff=0.86)
            if close:
                pick = [v for v in vocab if _norm_topic(v) == close[0]][0]
        pick = pick or t
        if pick not in out:
            out.append(pick)
    if not out:
        raise IdeaError("topics missing")
    return out[:3]


def known_topics(reg: dict) -> list:
    seen = []
    for e in reg["ideas"]:
        for t in e.get("topics") or []:
            if t not in seen:
                seen.append(t)
    return seen


def valid_date(s) -> str:
    if not isinstance(s, str) or not DATE_RE.match(s):
        raise IdeaError("date must be YYYY-MM-DD")
    try:
        datetime.date.fromisoformat(s)
    except ValueError:
        raise IdeaError("bad date")
    return s


# ----------------------------------------------------------------------------- state changes (explicit taps)
def apply_state(reg: dict, e: dict, state, now, until=None, when=None, promoted_to=None, actor="amit") -> dict:
    """Pure mutation of one entry. Caller holds the lock. Records history. Returns the entry."""
    if state not in STATES:
        raise IdeaError("bad state")
    if (until or when) and state != "parked":
        raise IdeaError("until/when only with parked")
    if promoted_to and state != "promoted":
        raise IdeaError("promoted_to only with promoted")
    if actor not in ("amit", "cli", "route"):
        if state in MANUAL_ONLY:
            raise IdeaError("promoted/dropped need an explicit tap")
    old = e.get("state")
    u = valid_date(until) if until else None
    w = one_line(when, MAX_WHEN) if when else None
    if state == "parked":
        e["parked_at"] = iso(now)
        e["parked_until"] = u
        e["wake_condition"] = w
        e.pop("wake_fired", None)
        e.pop("condition_asked", None)
        if u:
            e["next_review"] = u
    else:
        for k in ("parked_until", "wake_condition", "wake_fired", "condition_asked", "parked_at"):
            e.pop(k, None)
    if state == "promoted":
        e["promoted_to"] = one_line(promoted_to, 80) if promoted_to else e.get("promoted_to")
    elif old == "promoted" and e.get("promoted_to") == "done":
        e.pop("promoted_to", None)  # Phase 3: 'Done' was undone on the keyboard (a real promotion keeps its promoted_to record)
    e.pop("proposed_state", None)
    e.pop("bf_pending", None)   # Phase 5: a decision (batch confirm or a single tap) ends the silent 'backfill batch' status
    e["state"] = state
    e["last_moved"] = iso(now)
    log(e, now, "state", **{"from": old, "to": state, "until": u, "when": w, "promoted_to": e.get("promoted_to") if state == "promoted" else None, "by": actor})
    return e


def set_state(ref: str, state: str, now=None, until=None, when=None, promoted_to=None, actor="route") -> dict:
    """Single atomic registry update. Used by the CLI and by POST /v1/idea/{id}/state."""
    now = now or datetime.datetime.now()

    def fn(reg):
        e = find(reg, ref)
        apply_state(reg, e, state, now, until, when, promoted_to, actor)
        return {"ok": True, "state": e["state"], "parked_until": e.get("parked_until"), "wake_condition": e.get("wake_condition")}
    return mutate(fn)


# ----------------------------------------------------------------------------- notes: read-only access + property writer
def sha_hex(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def split_note(data: bytes):
    """-> (frontmatter_bytes_including_closing_fence, body_bytes) or None when there is no well-formed frontmatter."""
    if not data.startswith(b"---\n"):
        return None
    end = data.find(b"\n---\n", 3)
    if end < 0:
        return None
    cut = end + len(b"\n---\n")
    return data[:cut], data[cut:]


def note_abs(e: dict) -> str:
    rel = str(e.get("path", ""))
    full = os.path.realpath(os.path.join(mainsync(), rel))
    if not full.startswith(os.path.realpath(mainsync()) + os.sep):
        raise IdeaError("path outside vault")
    return full


def read_note(e: dict):
    """-> bytes or None (missing)."""
    try:
        with open(note_abs(e), "rb") as f:
            return f.read()
    except (OSError, IdeaError):
        return None


def note_text(e: dict):
    """Body text of the note (no frontmatter) or None."""
    data = read_note(e)
    if data is None:
        return None
    sp = split_note(data)
    body = sp[1] if sp else data
    return body.decode("utf-8", "replace")


def note_changed(e: dict):
    """True if the note on disk no longer matches the registry hash; None if the file is missing."""
    data = read_note(e)
    if data is None:
        return None
    return sha_hex(data) != e.get("sha256")


def norm_body(body: bytes) -> str:
    """Normalised body text: NFC, unified newlines, whitespace collapsed. Frontmatter is not part of identity."""
    import unicodedata
    t = unicodedata.normalize("NFC", body.decode("utf-8", "replace")).replace("\r\n", "\n").replace("\r", "\n")
    return re.sub(r"\s+", " ", t).strip()


def norm_hash(data: bytes) -> str:
    """Identity hash of a note = sha256 of the normalised body (SPEC 'duplicate rules')."""
    sp = split_note(data)
    return sha_hex(norm_body(sp[1] if sp else data).encode("utf-8"))


def is_backfill(e: dict) -> bool:
    return bool(e.get("index_only"))


def in_inbox(e: dict) -> bool:
    return str(e.get("path", "")).startswith(IR.INBOX_NAME + "/")


def build_props(area: str, topics, today_s: str, have: set) -> list:
    validate_area(area)
    topics = validate_topics(topics)
    lines = []
    if "curation_status" not in have:
        lines.append("curation_status: organized")
    if "curation_area" not in have:
        lines.append("curation_area: " + area)
    if "curation_type" not in have:
        lines.append("curation_type: idea")
    if "curation_topics" not in have:
        lines.append("curation_topics:")
        lines += ["  - " + json.dumps(t, ensure_ascii=False) for t in topics]
    if "curation_reviewed_on" not in have:
        lines.append("curation_reviewed_on: " + today_s)
    return lines


def apply_props(e: dict, area: str, topics, now: datetime.datetime) -> str:
    """Add organizer properties to an inbox note. Returns 'applied' or 'skipped:<reason>'.
    Never edits a changed note (the registry flags needs-rereview instead). Body is verified byte-identical before replace."""
    if e.get("index_only") or not in_inbox(e):
        return "skipped:not-inbox"   # Phase 5: index-only sources never get a single byte written
    data = read_note(e)
    if data is None:
        return "skipped:missing"
    if sha_hex(data) != e.get("sha256"):
        e["rereview"] = True
        return "skipped:changed"
    sp = split_note(data)
    if sp is None and data.startswith(b"---"):
        return "skipped:malformed-frontmatter"  # never risk damaging unusual YAML
    if sp is None:
        # Obsidian-created note without frontmatter: the whole file is the body; a new block is added on top
        front, body = b"---\n---\n", data
    else:
        front, body = sp
    have = set(re.findall(r"(?m)^([A-Za-z_][\w-]*):", front.decode("utf-8", "replace")))
    if "curation_status" in have:
        return "skipped:already-has-status"
    add = build_props(area, topics, today(now), have)
    if not add:
        return "skipped:nothing-to-add"
    new_front = front[:-len(b"---\n")] + ("\n".join(add) + "\n").encode("utf-8") + b"---\n"
    new = new_front + body
    if not new.endswith(body) or new[:len(new) - len(body)] != new_front:  # body must stay byte-identical
        return "skipped:body-check-failed"
    sp2 = split_note(new)
    if sp2 is None or sp2[1] != body:
        return "skipped:body-check-failed"
    full = note_abs(e)
    tmp = os.path.join(os.path.dirname(full), ".idea-props.tmp")
    with open(tmp, "wb") as f:
        f.write(new)
        f.flush()
        os.fsync(f.fileno())
    if read_note(e) != data:  # last-moment race check: somebody edited the note while we prepared
        os.unlink(tmp)
        return "skipped:changed"
    os.replace(tmp, full)
    e["sha256"] = sha_hex(new)
    e["body_sha256"] = sha_hex(body)
    return "applied"


# ----------------------------------------------------------------------------- discovery (Obsidian writes the notes; Phase 2 finds them)
CONFLICT_RE = re.compile(r"conflict", re.I)       # 'conflicted copy', 'sync-conflict-...'
NAME_TIME_RE = re.compile(r"^Idea (\d{4}-\d{2}-\d{2}) (\d{2})(\d{2})")
DEFAULT_QUIET_MIN = 10


def quiet_minutes(reg: dict) -> int:
    try:
        return max(0, int(meta(reg).get("quiet_minutes", DEFAULT_QUIET_MIN)))
    except Exception:
        return DEFAULT_QUIET_MIN


def is_quiet(e: dict, now: datetime.datetime, quiet_min: int) -> bool:
    lc = parse_iso(e.get("last_change") or e.get("created"))
    return lc is not None and (now - lc) >= datetime.timedelta(minutes=quiet_min)


def _created_for(name: str, data: bytes, mtime: float) -> str:
    m = NAME_TIME_RE.match(name)
    if m:
        return "%sT%s:%s:00" % (m.group(1), m.group(2), m.group(3))
    fm = split_note(data)
    if fm:
        mm = re.search(r"(?m)^created:\s*(\S+)", fm[0].decode("utf-8", "replace"))
        if mm and parse_iso(mm.group(1)):
            return iso(parse_iso(mm.group(1)))
    return iso(datetime.datetime.fromtimestamp(mtime))


def scan_inbox(reg: dict, now: datetime.datetime) -> dict:
    """Discover notes in _New Notes Inbox/ (read-only on notes). Registers new ones by path + sha256, follows edits that
    happen BEFORE triage (typing / sync in pieces), flags edits AFTER triage as needs-rereview. Caller holds the lock."""
    d = IR.inbox_dir()
    out = {"new": [], "changed": [], "rereview": [], "conflicts": [], "ignored": 0}
    m = meta(reg)
    conflicts = []
    if not os.path.isdir(d):
        m["conflicts"] = []
        return out
    by_path = {e.get("path"): e for e in reg["ideas"]}
    for name in sorted(os.listdir(d)):
        if name.startswith(".") or not name.endswith(".md") or name == "README.md":
            continue
        if CONFLICT_RE.search(name):
            conflicts.append(name)
            continue
        full = os.path.join(d, name)
        try:
            if os.path.islink(full) or not os.path.isfile(full) or os.path.getsize(full) > IR.MAX_TEXT * 8:
                out["ignored"] += 1
                continue
            with open(full, "rb") as f:
                data = f.read()
            mtime = os.path.getmtime(full)
        except OSError:
            continue
        sp = split_note(data)
        body = sp[1] if sp else data
        rel = IR.INBOX_NAME + "/" + name
        e = by_path.get(rel)
        h = sha_hex(data)
        if not body.strip():
            out["ignored"] += 1  # empty / whitespace-only: nothing to triage (an existing entry keeps waiting)
            if e is None:
                continue
        if e is None:
            lc = datetime.datetime.fromtimestamp(mtime)
            e = {"client_id": "scan-" + hashlib.sha1(rel.encode()).hexdigest()[:20], "path": rel, "sha256": h,
                 "state": "inbox", "source": "obsidian", "created": _created_for(name, data, mtime),
                 "last_change": iso(min(lc, now)), "history": [{"at": iso(now), "event": "discovered"}]}
            reg["ideas"].append(e)
            by_path[rel] = e
            out["new"].append(e["client_id"])
            continue
        e.pop("missing", None)
        if e.get("sha256") == h:
            continue
        if e.get("triage_at") or e.get("state") != "inbox":
            if not e.get("rereview"):
                e["rereview"] = True
                log(e, now, "needs-rereview", reason="note changed after triage")
                out["rereview"].append(e["client_id"])
        else:  # still being written / synced: follow it, restart the quiet timer
            e["sha256"] = h
            e["last_change"] = iso(now)
            out["changed"].append(e["client_id"])
    for e in reg["ideas"]:
        if str(e.get("path", "")).startswith(IR.INBOX_NAME + "/") and not os.path.exists(os.path.join(mainsync(), e["path"])):
            e["missing"] = True
    m["conflicts"] = conflicts
    out["conflicts"] = conflicts
    return out
