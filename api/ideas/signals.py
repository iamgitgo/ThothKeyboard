"""Topic start signals (SPEC Phase 2 OVERRIDE): a topic 'starts' when
 (a) Projects/_Projects.md gets a new row, or an existing row's Status moves from planned to an active state,
 (b) Open Loops.md gets a new row in its OPEN table,
 (c) Amit says 'starting X' / 'review X' (CLI review-topic), (d) a park-until date arrives, (e) Phase 3 button.
Only the NAME and STATUS CLASS of a row count, so editing a project's other columns, its page body, 'Last touch' or
'Next thing' text never fires. Each signal fires once (signature kept in registry meta.seen). The first run only records
a baseline (it must not announce the 15 existing projects). Read-only on the Agent Log vault."""
from __future__ import annotations

import datetime
import os
import re

from . import store as S

COOLDOWN_DAYS = 14
PLANNED_RE = re.compile(r"📋|💡|⚪|🔵|⏸|🟣|planned|idea\b|someday|paused|parked", re.I)
DONE_RE = re.compile(r"✅|🏁|🔴|done|shipped|retired|archived", re.I)

SEEDS = (  # needle (lowercase) -> topics: seeded from the starter vocabulary, stored in meta.project_topics on baseline
    ("mon fragrance", ["Mon Fragrance"]), ("packaging", ["Packaging"]), ("brands", ["Brands and Websites"]),
    ("website", ["Brands and Websites"]), ("sourcing", ["Sourcing"]), ("supply", ["Sourcing"]),
    ("finance", ["Money and Tax"]), ("tax", ["Money and Tax"]), ("influencer", ["Beauty Influencers"]),
    ("lajiiiwibe", ["Beauty Influencers"]), ("film", ["Content and Film"]), ("idea system", ["AI and Apps"]),
    ("keyboard", ["AI and Apps"]), ("astral", ["AI and Apps"]), ("hermes", ["AI and Apps"]), ("agent", ["AI and Apps"]),
    ("isha", ["AI and Apps"]), ("name engine", ["Brands and Websites"]),
)


def projects_path() -> str:
    return os.path.join(S.agentlog(), "Projects", "_Projects.md")


def loops_path() -> str:
    return os.path.join(S.agentlog(), "Open Loops.md")


def _clean_name(cell: str) -> str:
    n = re.sub(r"\*\*|\[\[|\]\]", "", cell)
    n = re.sub(r"\(.*?\)", "", n)
    return re.sub(r"\s+", " ", n).strip()


def _rows(lines):
    for ln in lines:
        s = ln.strip()
        if not s.startswith("|"):
            continue
        cells = [c.strip() for c in s.strip("|").split("|")]
        if not cells or set(cells[0]) <= set(":- ") or cells[0].lower() in ("project", "loop"):
            continue
        yield cells


def status_class(cell: str) -> str:
    if PLANNED_RE.search(cell):
        return "planned"
    if DONE_RE.search(cell):
        return "done"
    return "active"


def read_projects() -> dict:
    """name -> status class. Missing file => {} (signals simply do not fire)."""
    try:
        lines = open(projects_path(), encoding="utf-8").read().splitlines()
    except OSError:
        return {}
    out = {}
    for c in _rows(lines):
        if len(c) >= 2 and _clean_name(c[0]):
            out[_clean_name(c[0])] = status_class(c[1])
    return out


def read_loops() -> list:
    """Names of rows in the OPEN table of Open Loops.md."""
    try:
        lines = open(loops_path(), encoding="utf-8").read().splitlines()
    except OSError:
        return []
    start = None
    for i, ln in enumerate(lines):
        if ln.startswith("## ") and "OPEN" in ln:
            start = i + 1
            break
    if start is None:
        return []
    block = []
    for ln in lines[start:]:
        if ln.startswith("## "):
            break
        block.append(ln)
    return [_clean_name(c[0]) for c in _rows(block) if _clean_name(c[0])]


def seed_topics(name: str) -> list:
    low = name.lower()
    for needle, topics in SEEDS:
        if needle in low:
            return list(topics)
    return []


def topics_for(reg: dict, name: str) -> list:
    m = S.meta(reg)["project_topics"]
    for k, v in m.items():
        if k.lower() == name.lower():
            return list(v)
    return []


def active_topics(reg: dict) -> set:
    """Topics that belong to a currently active project (used to propose 'active' vs 'parked' at triage)."""
    out = set()
    for name, cls in read_projects().items():
        if cls == "active":
            out.update(topics_for(reg, name) or seed_topics(name))
    return out


def collect(reg: dict, now: datetime.datetime) -> list:
    """Return new start events [{kind, name, topics, sig}] and update meta.seen. Caller holds the registry lock.
    unmapped projects yield kind 'ask-mapping' once."""
    m = S.meta(reg)
    seen = m["seen"]
    projects, loops = read_projects(), read_loops()
    events = []
    baseline = not seen.get("baselined")
    old_p = seen.setdefault("projects", {})
    old_l = seen.setdefault("loops", [])
    for name, cls in projects.items():
        if name not in old_p or (old_p[name] == "planned" and cls == "active"):
            if not baseline:
                events.append({"kind": "project-new" if name not in old_p else "project-active", "name": name})
        old_p[name] = cls
        if baseline and not topics_for(reg, name) and seed_topics(name):
            m["project_topics"][name] = seed_topics(name)
    for name in loops:
        if name not in old_l:
            if not baseline:
                events.append({"kind": "loop-new", "name": name})
            old_l.append(name)
    seen["baselined"] = True
    for ev in events:
        t = topics_for(reg, ev["name"]) or seed_topics(ev["name"])
        if t:
            ev["topics"] = t
        else:
            ev["topics"] = []
            if ev["name"] not in m["asked_mapping"]:
                ev["ask"] = True
                m["asked_mapping"].append(ev["name"])
    return events


def cooldown_ok(reg: dict, topic: str, now: datetime.datetime) -> bool:
    last = S.parse_iso(S.meta(reg)["topic_cooldown"].get(topic))
    return last is None or (now - last) >= datetime.timedelta(days=COOLDOWN_DAYS)


def mark_fired(reg: dict, topic: str, now: datetime.datetime) -> None:
    S.meta(reg)["topic_cooldown"][topic] = S.iso(now)
