"""Idea System StarLink stage 2: the galaxy data file (read-only, machine lane) + star icons.

`ideas-cli galaxy build` writes `MainSync/_Notes System/Idea Threads/galaxy.json` from the registry: every idea note is a STAR,
every live thread a CONSTELLATION, constellations are grouped into GALAXIES (proposal from plain.galaxies), links between notes
and between constellations are STARLINES. A viewer (the future StarLink PWA) only reads this one file; it never opens the
registry, the notes, or the model.

Rules (same as every idea-system phase):
- INDEX-ONLY: no note is read or written here. Only the registry (read) and galaxy.json (written) are touched.
- The file is a pure function of the registry: same registry = byte-identical file (generated_at only moves when something else did).
- Icons live in the registry field `icon` of a star (never in a note). Default by role, `ideas-cli stars icon <id> <emoji>` overrides.
- Privacy: registry meta.galaxy.hide_titles (default false) strips every title and sentence from the file (ids, counts, shapes stay).
- No model, no messages, never confirms or rejects a thread. AI starline suggestions are NOT generated here.
Schema: docs/GALAXY.md. `validate(doc)` is the machine check (stdlib only).
"""
from __future__ import annotations

import datetime
import hashlib
import json
import os
import re

from . import chains as CH
from . import plain as P
from . import store as S
from . import threads as TH

SCHEMA_VERSION = 1
GENERATOR = "ideas-cli galaxy build v1"
PALETTE_SIZE = 8                 # colour index 0..7; the viewer owns the actual colours
LOOSE_ICON = "\u2b50"            # star
LOOSE_ID = "loose"
FILE = "galaxy.json"
PAIR_STRENGTH = {0: 1, 1: 1, 2: 2, 3: 3}


def path() -> str:
    return os.path.join(TH.threads_dir(), FILE)


# ----------------------------------------------------------------------------- emoji validation (stdlib, no tables to maintain)
_BASE = ("[\u00a9\u00ae\u203c\u2049\u2122\u2139\u2194-\u21aa\u231a-\u23ff\u24c2\u25aa-\u25fe\u2600-\u27bf\u2934\u2935\u2b05-\u2b55"
         "\u3030\u303d\u3297\u3299\U0001F000-\U0001F1E5\U0001F200-\U0001FAFF]")
_ELEM = "%s\ufe0f?[\U0001F3FB-\U0001F3FF]?" % _BASE
_EMOJI_RE = re.compile(
    r"^(?:[\U0001F1E6-\U0001F1FF]{2}"                                   # flag: two regional indicators
    r"|[0-9#*]\ufe0f?\u20e3"                                             # keycap
    r"|\U0001F3F4[\U000E0020-\U000E007E]+\U000E007F"                     # tag sequence (England flag ...)
    r"|%s(?:\u200d%s)*)$" % (_ELEM, _ELEM))


def valid_emoji(s) -> bool:
    """True for exactly ONE emoji (one grapheme: single symbol, skin tone, ZWJ family, flag, keycap). Letters, text, two emoji = False."""
    return isinstance(s, str) and bool(_EMOJI_RE.match(s))


def default_icon(role) -> str:
    return P.ROLE[role][0] if role in P.ROLE else LOOSE_ICON


# ----------------------------------------------------------------------------- helpers
def _slug(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", str(s).lower()).strip("-") or "x"


def registry_hash(reg: dict) -> str:
    return hashlib.sha256(json.dumps(reg, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).hexdigest()


def hide_titles(reg: dict) -> bool:
    return bool(((reg.get("meta") or {}).get("galaxy") or {}).get("hide_titles", False))


def stars_of(reg: dict) -> list:
    """The ideas that are shown as stars: every visible idea that is not dropped and whose file is not gone."""
    return sorted([e for e in S.visible(reg) if e.get("state") != "dropped" and not e.get("missing")], key=lambda e: e["client_id"])


BRIGHT_CUTS = (0.10, 0.30, 0.70, 0.90)      # share of stars at or below each brightness: 10% dim (1), 20% growing (2), 40% middle (3), 20% bright (4), 10% very bright (5)


def _score_key(e: dict) -> tuple:
    """How good an idea is: the triage total first, then impact, fit, and low effort break ties (one triage total is shared by many notes)."""
    s = e.get("score") or {}
    return (int(s.get("total", 0) or 0), int(s.get("impact", 0) or 0), int(s.get("fit", 0) or 0), -int(s.get("effort", 0) or 0))


def brightness_map(stars: list) -> dict:
    """Phase 10: star brightness is RELATIVE (quantile bands over all stars), because the triage totals bunch up (46 of 75 stars were
    9 to 11 out of 15, so a fixed scale gave them all 4 stars). A star's place = share of stars that score lower + half of the ties;
    below 10% = 1, below 30% = 2, below 70% = 3, below 90% = 4, else 5. Equal scores always get equal brightness. -> {client_id: 1..5}"""
    keys = {e["client_id"]: _score_key(e) for e in stars}
    n = len(keys)
    out = {}
    for cid, k in keys.items():
        below = sum(1 for x in keys.values() if x < k)
        same = sum(1 for x in keys.values() if x == k)
        pct = (below + 0.5 * same) / n
        out[cid] = 1 + sum(1 for c in BRIGHT_CUTS if pct >= c)
    return out


def star_brightness(e: dict, bmap: dict = None) -> int:
    """Brightness of one star (1 to 5). Pass the map from brightness_map(); without it the old fixed scale is used (single-star calls)."""
    if bmap is not None and e["client_id"] in bmap:
        return bmap[e["client_id"]]
    total = int((e.get("score") or {}).get("total", 0))
    return P.stars_n(round(100 * min(total, 15) / 15))


# ----------------------------------------------------------------------------- build
def build(reg: dict, now: datetime.datetime = None) -> dict:
    """Registry -> galaxy document (pure; `now` only stamps meta.generated_at)."""
    now = now or datetime.datetime.now()
    src_hash = registry_hash(reg)      # first: later reads may fill in defaults in memory; the hash is of the registry as stored
    hide = hide_titles(reg)
    stars = stars_of(reg)
    byid = {e["client_id"]: e for e in stars}
    live = [t for t in TH.live_threads(reg)]
    live.sort(key=lambda t: t["id"])
    tid_ok = {t["id"] for t in live}

    # star -> (constellation, member)
    owner = {}
    for t in live:
        for m in t["members"]:
            if m["id"] in byid and m["id"] not in owner:
                owner[m["id"]] = (t, m)

    gals = {}
    gal_of = {}
    for g in P.galaxies(reg):          # Phase 10: grouped by main topic AND by what the notes really share; plain names
        gals[g["id"]] = {"id": g["id"], "name": g["name"], "topic": g["topic"], "gloss": g["gloss"], "constellation_ids": sorted(t["id"] for t in g["threads"])}
        for t in g["threads"]:
            gal_of[t["id"]] = g["id"]
    galaxies = sorted(gals.values(), key=lambda g: (-len(g["constellation_ids"]), g["id"]))
    bmap = brightness_map(stars)

    cons = []
    for rank, t in enumerate(live):
        d = CH.derive(reg, t)
        sc = CH.strength(reg, t)
        member_ids = sorted(m["id"] for m in t["members"] if m["id"] in byid)
        steps = []
        for s in (d["steps"] if d else []):
            steps.append({"id": s["id"], "stage": s.get("stage"), "title": P.get(s, "title", "title") or s.get("title") or "",
                          "why": P.step_why(s), "status": s["status"], "star_ids": sorted(n for n in s["notes"] if n in byid)})
        cons.append({
            "id": t["id"], "name": S.one_line(t["name"], 60), "summary": P.get(t, "summary", "summary"),
            "next_step": P.get(t, "next_step", "next_step"),
            "brightness": P.stars_n(sc["score"]), "strength": sc["score"], "status": t["status"],
            "status_label": P.STATUS[t["status"]][1], "galaxy_id": gal_of[t["id"]], "colour": rank % PALETTE_SIZE,
            "star_ids": member_ids,
            "chain": {"steps": steps, "gaps": list(d["gaps"]) if d else [], "progress": ("%d of %d steps ready" % (d["backed"], d["total"])) if d else None},
        })

    out_stars = []
    for e in stars:
        own = owner.get(e["client_id"])
        t, m = own if own else (None, None)
        role = m["role"] if m else None
        st = e.get("state")
        out_stars.append({
            "id": e["client_id"], "title": S.title_of(e), "one_liner": P.get(e, "summary", "summary"),
            "how_it_connects": P.get(m, "how", "how") if m else "", "next_step": P.get(e, "next_step", "next_step"),
            "role": role or "loose", "icon": e.get("icon") if valid_emoji(e.get("icon")) else default_icon(role),
            "icon_custom": bool(valid_emoji(e.get("icon"))), "brightness": star_brightness(e, bmap),
            "constellation_id": t["id"] if t else None, "area": e.get("area"), "topics": list(e.get("topics") or []),
            "state": st, "state_label": P.STATE.get(st, ("", st))[1],
            "obsidian_url": S.note_url(e), "path": e.get("path"),
        })

    # starlines
    lines = []
    seen = set()

    def add(kind, a, b, typ, reason, strength, by):
        key = (kind, a, b, typ)
        if key in seen:
            return
        seen.add(key)
        lines.append({"id": "sl-" + hashlib.sha1("|".join(key).encode()).hexdigest()[:10], "kind": kind, "a": a, "b": b, "type": typ,
                      "reason": reason, "strength": strength, "by": by})

    pairs = TH.pairs(reg)
    for t in live:
        mem = [m for m in t["members"] if m["id"] in byid]
        if len(mem) < 2:
            continue
        hub = next((m for m in sorted(mem, key=lambda m: m["id"]) if m["role"] == "main"), None) \
            or sorted(mem, key=lambda m: (-int((byid[m["id"]].get("score") or {}).get("total", 0)), m["id"]))[0]
        for m in sorted(mem, key=lambda m: m["id"]):
            if m["id"] == hub["id"]:
                continue
            rec = pairs.get(TH.pkey(hub["id"], m["id"])) or {}
            reason = P.get(m, "how", "how") or P.ROLE_EDGE.get(m["role"], "linked")
            a, b = sorted((hub["id"], m["id"]))
            add("star-star", a, b, m["role"], reason, PAIR_STRENGTH.get(int(rec.get("rel") or 0), 1), "ai")
    for r in sorted(CH.all_links(reg), key=lambda r: (r["a"], r["b"])):
        if r["a"] in tid_ok and r["b"] in tid_ok:
            a, b = sorted((r["a"], r["b"]))
            add("constellation-constellation", a, b, r["type"], P.get(r, "reason", "reason") or P.LINK_PLAIN.get(r["type"], r["type"]),
                max(1, min(3, int(r.get("strength") or 1))), r.get("by") or "ai")
    lines.sort(key=lambda l: (l["kind"], l["a"], l["b"], l["type"]))

    loose = {"id": LOOSE_ID, "name": "Loose stars", "faint": True, "star_ids": sorted(s["id"] for s in out_stars if s["constellation_id"] is None)}

    doc = {
        "schema_version": SCHEMA_VERSION,
        "meta": {"generated_at": S.iso(now), "generator": GENERATOR, "source_registry_sha256": src_hash, "hide_titles": hide,
                 "palette_size": PALETTE_SIZE,
                 "counts": {"stars": len(out_stars), "constellations": len(cons), "galaxies": len(galaxies), "starlines": len(lines),
                            "starlines_star_star": sum(1 for l in lines if l["kind"] == "star-star"),
                            "starlines_constellation_constellation": sum(1 for l in lines if l["kind"] == "constellation-constellation"),
                            "loose_stars": len(loose["star_ids"])}},
        "galaxies": galaxies, "constellations": cons, "loose": loose, "stars": out_stars, "starlines": lines,
    }
    if hide:
        _mask(doc)
    return doc


def _mask(doc: dict) -> None:
    """hide_titles: remove every title and sentence; ids, numbers, colours, icons and the graph shape stay."""
    for i, s in enumerate(doc["stars"], 1):
        s.update(title="Star %d" % i, one_liner="", how_it_connects="", next_step="", topics=[], obsidian_url=None, path=None)
    for i, c in enumerate(doc["constellations"], 1):
        c.update(name="Constellation %d" % i, summary="", next_step="")
        c["chain"]["gaps"] = []
        c["chain"]["progress"] = None
        for j, st in enumerate(c["chain"]["steps"], 1):
            st.update(title="Step %d" % j, why="")
    for i, g in enumerate(doc["galaxies"], 1):
        g.update(name="Galaxy %d" % i, topic="", gloss="")
    for l in doc["starlines"]:
        l["reason"] = ""


def render(doc: dict) -> str:
    return json.dumps(doc, ensure_ascii=False, indent=2) + "\n"


def _same_but_stamp(a: dict, b: dict) -> bool:
    def strip(d):
        d = json.loads(json.dumps(d))
        d["meta"].pop("generated_at", None)
        return d
    return strip(a) == strip(b)


def write(reg: dict, now: datetime.datetime = None) -> dict:
    """Build and write galaxy.json. Same registry = the file is left byte-identical (generated_at only moves with real changes)."""
    from .views import write_if_changed
    doc = build(reg, now)
    p = path()
    old = None
    try:
        old = json.load(open(p, encoding="utf-8"))
    except (OSError, ValueError):
        pass
    if old and _same_but_stamp(old, doc):
        return {"changed": False, "path": p, "counts": doc["meta"]["counts"]}
    problems = validate(doc)
    if problems:
        raise S.IdeaError("galaxy.json would be invalid: %s" % problems[:3])
    write_if_changed(p, render(doc))
    return {"changed": True, "path": p, "counts": doc["meta"]["counts"]}


def maybe_build(reg: dict, now: datetime.datetime = None) -> str:
    """Cron tick: rebuild only when the registry changed since the file was made. -> 'unchanged' | 'written' | 'same'."""
    try:
        old = json.load(open(path(), encoding="utf-8"))
        om = old.get("meta") or {}
        if om.get("source_registry_sha256") == registry_hash(reg) and old.get("schema_version") == SCHEMA_VERSION and om.get("generator") == GENERATOR:
            return "unchanged"
    except (OSError, ValueError):
        pass
    return "written" if write(reg, now)["changed"] else "same"


# ----------------------------------------------------------------------------- icons (registry field `icon`, never a note)
def set_icon(ref: str, emoji: str = None, reset: bool = False, now: datetime.datetime = None) -> dict:
    now = now or datetime.datetime.now()
    if not reset and not valid_emoji(emoji):
        raise S.IdeaError("icon must be exactly one emoji (got %r)" % emoji)
    res = {}

    def fn(reg):
        e = S.find(reg, ref)
        if e.get("state") == "dropped":
            raise S.IdeaError("that star is dropped")
        if reset:
            e.pop("icon", None)
        else:
            e["icon"] = emoji
        S.log(e, now, "icon", to=None if reset else emoji)
        res.update(id=e["client_id"], title=S.title_of(e))
    S.mutate(fn)
    reg = S.read()
    e = S.find(reg, res["id"])
    res["icon"] = next(s["icon"] for s in build(reg, now)["stars"] if s["id"] == e["client_id"])
    write(reg, now)
    return res


def set_privacy(on: bool, now: datetime.datetime = None) -> dict:
    now = now or datetime.datetime.now()
    S.mutate(lambda reg: S.meta(reg).setdefault("galaxy", {}).__setitem__("hide_titles", bool(on)))
    return write(S.read(), now)


# ----------------------------------------------------------------------------- schema check
_STAR = {"id": str, "title": str, "one_liner": str, "how_it_connects": str, "next_step": str, "role": str, "icon": str, "icon_custom": bool,
         "brightness": int, "constellation_id": (str, type(None)), "area": (str, type(None)), "topics": list, "state": (str, type(None)),
         "state_label": str, "obsidian_url": (str, type(None)), "path": (str, type(None))}
_CON = {"id": str, "name": str, "summary": str, "next_step": str, "brightness": int, "strength": int, "status": str, "status_label": str,
        "galaxy_id": str, "colour": int, "star_ids": list, "chain": dict}
_LINE = {"id": str, "kind": str, "a": str, "b": str, "type": str, "reason": str, "strength": int, "by": str}
_GAL = {"id": str, "name": str, "topic": str, "gloss": str, "constellation_ids": list}


def _shape(rec: dict, spec: dict, where: str, probs: list):
    for k, ty in spec.items():
        if k not in rec:
            probs.append("%s: missing %s" % (where, k))
        elif not isinstance(rec[k], ty) or (ty is int and isinstance(rec[k], bool)):
            probs.append("%s: %s has the wrong type" % (where, k))
    for k in rec:
        if k not in spec:
            probs.append("%s: unexpected field %s" % (where, k))


def validate(doc: dict) -> list:
    """-> list of problems (empty = valid): shapes, unique ids, every reference exists, every star exactly once, counts match."""
    probs = []
    if not isinstance(doc, dict):
        return ["not an object"]
    if doc.get("schema_version") != SCHEMA_VERSION:
        probs.append("schema_version must be %d" % SCHEMA_VERSION)
    for k in ("meta", "galaxies", "constellations", "loose", "stars", "starlines"):
        if k not in doc:
            probs.append("missing %s" % k)
    if probs:
        return probs
    m = doc["meta"]
    for k, ty in (("generated_at", str), ("generator", str), ("source_registry_sha256", str), ("hide_titles", bool), ("palette_size", int), ("counts", dict)):
        if not isinstance(m.get(k), ty):
            probs.append("meta.%s missing or wrong type" % k)
    if probs:
        return probs
    for s in doc["stars"]:
        _shape(s, _STAR, "star %s" % s.get("id"), probs)
    for c in doc["constellations"]:
        _shape(c, _CON, "constellation %s" % c.get("id"), probs)
    for l in doc["starlines"]:
        _shape(l, _LINE, "starline %s" % l.get("id"), probs)
    for g in doc["galaxies"]:
        _shape(g, _GAL, "galaxy %s" % g.get("id"), probs)
    if probs:
        return probs
    sid = [s["id"] for s in doc["stars"]]
    cid = [c["id"] for c in doc["constellations"]]
    gid = [g["id"] for g in doc["galaxies"]]
    lid = [l["id"] for l in doc["starlines"]]
    for name, ids in (("star", sid), ("constellation", cid), ("galaxy", gid), ("starline", lid)):
        if len(set(ids)) != len(ids):
            probs.append("duplicate %s ids" % name)
    stars, cons, gals = set(sid), set(cid), set(gid)
    placed = {}
    for c in doc["constellations"]:
        if c["galaxy_id"] not in gals:
            probs.append("constellation %s: unknown galaxy %s" % (c["id"], c["galaxy_id"]))
        if not 0 <= c["colour"] < m["palette_size"]:
            probs.append("constellation %s: colour out of range" % c["id"])
        if not 1 <= c["brightness"] <= 5:
            probs.append("constellation %s: brightness 1-5" % c["id"])
        for x in c["star_ids"]:
            placed.setdefault(x, []).append(c["id"])
            if x not in stars:
                probs.append("constellation %s: unknown star %s" % (c["id"], x))
        for st in c["chain"].get("steps", []):
            if st.get("status") not in CH.STATUS_OK:
                probs.append("constellation %s: bad step status" % c["id"])
            for x in st.get("star_ids", []):
                if x not in stars:
                    probs.append("constellation %s: step has unknown star %s" % (c["id"], x))
    for g in doc["galaxies"]:
        for x in g["constellation_ids"]:
            if x not in cons:
                probs.append("galaxy %s: unknown constellation %s" % (g["id"], x))
    for x in doc["loose"].get("star_ids", []):
        placed.setdefault(x, []).append(LOOSE_ID)
        if x not in stars:
            probs.append("loose: unknown star %s" % x)
    for x in sid:
        n = len(placed.get(x, []))
        if n != 1:
            probs.append("star %s appears in %d groups (must be exactly 1)" % (x, n))
    for s in doc["stars"]:
        if not 1 <= s["brightness"] <= 5:
            probs.append("star %s: brightness 1-5" % s["id"])
        if not valid_emoji(s["icon"]):
            probs.append("star %s: icon is not one emoji" % s["id"])
        if s["constellation_id"] is not None and s["constellation_id"] not in cons:
            probs.append("star %s: unknown constellation" % s["id"])
        if (s["constellation_id"] is None) != (s["id"] in set(doc["loose"].get("star_ids", []))):
            probs.append("star %s: loose list and constellation_id disagree" % s["id"])
    for l in doc["starlines"]:
        ok = stars if l["kind"] == "star-star" else cons if l["kind"] == "constellation-constellation" else None
        if ok is None:
            probs.append("starline %s: bad kind" % l["id"])
        elif l["a"] not in ok or l["b"] not in ok or l["a"] == l["b"]:
            probs.append("starline %s: ends must be two different existing %s ids" % (l["id"], l["kind"].split("-")[0]))
        if not 1 <= l["strength"] <= 3:
            probs.append("starline %s: strength 1-3" % l["id"])
    c = m["counts"]
    want = {"stars": len(sid), "constellations": len(cid), "galaxies": len(gid), "starlines": len(lid), "loose_stars": len(doc["loose"].get("star_ids", []))}
    for k, v in want.items():
        if c.get(k) != v:
            probs.append("meta.counts.%s is %r, expected %d" % (k, c.get(k), v))
    return probs


def summary_lines(doc: dict) -> list:
    c = doc["meta"]["counts"]
    return ["galaxy.json v%d: %d stars (%d loose), %d constellations, %d galaxies, %d starlines (%d star-star, %d constellation-constellation); hide_titles=%s" % (
        doc["schema_version"], c["stars"], c["loose_stars"], c["constellations"], c["galaxies"], c["starlines"], c["starlines_star_star"],
        c["starlines_constellation_constellation"], doc["meta"]["hide_titles"])]
