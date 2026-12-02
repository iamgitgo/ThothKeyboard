"""Generated views and the needs-decision-only messages.

- Ideas Dashboard.md (_Notes System/): regenerated atomically, no timestamps in the output so the same registry always gives
  the same bytes (idempotent); written only when the content changed.
- Idea Reviews/<Topic>.md: one note per topic, overwritten each time (7 best + '+N more').
- messages: SPEC 'digests are off by default'. digest_mode = needs-decision-only. A message exists ONLY for: an idea
  untriaged 48 h, a park-until date due, a topic review ready (+ one ask when a project has no topic mapping), at most one
  weekly line (Sunday evening, only if a decision is needed) and one monthly 'worth a second look' (max 3 ideas, parked,
  topics with no recent activity). The parked pile is never counted as stuck and never announced.
"""
from __future__ import annotations

import datetime
import os
import re

from . import plain as P
from . import signals as SG
from . import store as S
from . import threads as TH

REVIEW_TOP = 7
MONTHLY_MAX = 3
WEEKLY_HOUR = 18   # Sunday 18:00 America/Chicago (the Mac runs on Chicago local time)
MONTHLY_HOUR = 9
RECENT_DAYS = 30


# ----------------------------------------------------------------------------- helpers
def write_if_changed(path: str, text: str) -> bool:
    """Atomic (temp + replace); returns False without touching the file when nothing changed."""
    data = text.encode("utf-8")
    try:
        if open(path, "rb").read() == data:
            return False
    except OSError:
        pass
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = os.path.join(os.path.dirname(path), "." + os.path.basename(path) + ".tmp")
    with open(tmp, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)
    return True


def sid(e: dict) -> str:
    return str(e.get("client_id", ""))[:12]


def link(e: dict) -> str:
    return "[%s](%s)" % (S.title_of(e), S.note_url(e))


def score_total(e: dict) -> int:
    return int((e.get("score") or {}).get("total", 0))


def prim_topic(e: dict) -> str:
    t = e.get("topics") or []
    return t[0] if t else "Untriaged"


def age_days(e: dict, now) -> int:
    c = S.parse_iso(e.get("created"))
    return max(0, (now - c).days) if c else 0


def wake_text(e: dict) -> str:
    bits = []
    if e.get("parked_until"):
        bits.append("wakes on " + e["parked_until"])
    if e.get("wake_condition"):
        bits.append("wakes when: " + e["wake_condition"])
    return ", ".join(bits) if bits else "no wake-up day set"


def nxt(e: dict) -> str:
    """'👉 plain next step' for an idea (plain_next_step when stored, else the rules fallback)."""
    p = P.get(e, "next_step", "next_step")
    return ("👉 " + p) if p else ""


def line(e: dict, now, extra: str = "") -> str:
    sc = e.get("score") or {}
    bits = []
    if e.get("area"):
        bits.append("🏷️ " + e["area"])
    if sc:
        bits.append("⭐ score %s out of 15" % sc.get("total"))
    if extra:
        bits.append(extra)
    return "- %s%s `%s`" % (link(e), (" · " + " · ".join(bits)) if bits else "", sid(e))


def live(reg: dict):
    return [e for e in S.visible(reg) if e.get("state") in ("inbox", "triaged", "active", "parked")]


# ----------------------------------------------------------------------------- dashboard
def today_card(reg: dict, now, ideas: list, bf_pend: list) -> list:
    """The 3-line 'What to do today' card on top: waiting for you, constellations, what is due."""
    need = [e for e in ideas if e.get("state") == "triaged" and e.get("proposed_state")]
    changed = [e for e in ideas if e.get("rereview")]
    waits = []
    if bf_pend:
        waits.append("%s (one yes)" % P.plural(len(bf_pend), "old idea"))
    if need:
        waits.append(P.plural(len(need), "new idea"))
    if changed:
        waits.append(P.plural(len(changed), "changed note"))
    l1 = "👋 Waiting for you: %s." % ", ".join(waits) if waits else "👋 Nothing is waiting for you."
    maybe = [t for t in TH.live_threads(reg) if t["status"] == "proposed"]
    l2 = ("✨ %s for your yes or no. Open **Constellations**." % P.plural(len(maybe), "constellation waits", "constellations wait")) if maybe else "✨ No new constellations to look at."
    horizon = S.today(now + datetime.timedelta(days=7))
    due = [e for e in ideas if e.get("state") in ("triaged", "active") and not e.get("proposed_state") and (e.get("next_review") or "9999") <= horizon]
    inbox = [e for e in ideas if e.get("state") == "inbox"]
    if due:
        l3 = "📅 %s due this week." % P.plural(len(due), "idea is", "ideas are")
    elif inbox:
        l3 = "📥 %s being sorted. Nothing to do." % P.plural(len(inbox), "new idea is", "new ideas are")
    else:
        l3 = "😴 Sleeping ideas are fine. Nothing to do."
    return ["> [!tip] 👉 What to do today", "> 1. " + l1, "> 2. " + l2, "> 3. " + l3, ""]


def render_dashboard(reg: dict, now: datetime.datetime) -> str:
    all_ideas = S.visible(reg)
    ideas = [e for e in all_ideas if not e.get("bf_pending")]   # Phase 5: unconfirmed backfill lives in its own section
    bf_pend = [e for e in all_ideas if e.get("bf_pending")]
    m = S.meta(reg)
    horizon = S.today(now + datetime.timedelta(days=7))
    L = ["---", "title: Ideas Dashboard", "type: dashboard", "generated: true", "---", "", "# 💡 Ideas Dashboard", ""]
    L += today_card(reg, now, ideas, bf_pend)
    counts = {s: sum(1 for e in ideas if e.get("state") == s) for s in S.STATES}
    L.append(" · ".join("%s **%d**" % (P.state_tag(s), counts[s]) for s in S.STATES) + ((" · 👋 Old notes waiting for one yes **%d**" % len(bf_pend)) if bf_pend else ""))
    L.append("")
    L += TH.dashboard_section(reg)   # Phase 6: galaxies + constellations first, loose stars in the lists below

    inbox = sorted([e for e in ideas if e.get("state") == "inbox"], key=lambda e: e.get("created") or "")
    L += ["## 📥 New ideas (oldest first)", ""]
    if not inbox:
        L.append("_Nothing waiting._")
    for e in inbox:
        st = "waiting to be sorted"
        if e.get("missing"):
            st = "note not found (moved?)"
        elif e.get("triage_error"):
            st = "trying again (%s tries)" % e.get("triage_attempts", 0)
        created = S.parse_iso(e.get("created"))
        if created and (now - created) >= datetime.timedelta(hours=S.STUCK_HOURS) and not e.get("missing"):
            st += ", more than 2 days"
        L.append("- %s · %s · %s `%s`" % (link(e), (e.get("created") or "")[:16].replace("T", " "), st, sid(e)))
    L.append("")

    need = [e for e in ideas if e.get("state") == "triaged" and e.get("proposed_state")]
    changed = [e for e in ideas if e.get("rereview")]
    L += ["## 👋 Waiting for you", ""]
    if not (need or changed or bf_pend or m.get("conflicts") or [n for n in m.get("asked_mapping", []) if n not in m["project_topics"]]):
        L += ["_Nothing needs a yes or no._", ""]
    if bf_pend:
        L += ["**📦 Old notes:** %s found in your idea folders. They are quiet and set to sleep." % P.plural(len(bf_pend), "note"),
              "One yes is enough. Details are under 'Old notes' below.",
              "_(Hermes: ideas-cli confirm-backfill, or per topic: ideas-cli confirm-backfill --topic \"<topic>\")_", ""]
    prop = [e for e in need if e["proposed_state"] == "parked"]
    act = [e for e in need if e["proposed_state"] == "active"]
    if act:
        L += ["**▶️ Start these?** (they belong to a project that is running)", ""]
        L += [line(e, now, nxt(e)) for e in sorted(act, key=lambda e: -score_total(e))]
        L.append("")
    if prop:
        L += ["**😴 Put these to sleep?** (they belong to nothing active yet)", "_(Hermes: one tap for all: ideas-cli confirm --all)_", ""]
        L += [line(e, now, nxt(e)) for e in sorted(prop, key=lambda e: -score_total(e))]
        L.append("")
    if changed:
        L += ["**✏️ You changed these notes after we looked.** We need to look again. Nothing was edited.", "_(Hermes: ideas-cli accept-change <id>)_", ""]
        L += [line(e, now) for e in changed]
        L.append("")
    if m.get("conflicts"):
        L += ["**⚠️ Copies made by syncing** (listed for you, not sorted):", ""]
        L += ["- `%s`" % S.one_line(n, 100) for n in m["conflicts"]]
        L.append("")
    unm = [n for n in m.get("asked_mapping", []) if n not in m["project_topics"]]
    if unm:
        L += ["**🛰️ Missions with no topic yet**: " + ", ".join("`%s`" % S.one_line(n, 60) for n in unm), "_(Hermes: ideas-cli map <project> <topic>)_", ""]

    wk = sorted([e for e in ideas if e.get("state") in ("triaged", "active") and not e.get("proposed_state")
                 and (e.get("next_review") or "9999") <= horizon], key=lambda e: -score_total(e))
    L += ["## 📅 This week", ""]
    L += [line(e, now, nxt(e)) for e in wk] or ["_Nothing due this week._"]
    L.append("")

    act_l = sorted([e for e in ideas if e.get("state") == "active"], key=lambda e: -score_total(e))
    L += ["## ▶️ Doing now", ""]
    L += [line(e, now, nxt(e)) for e in act_l] or ["_Nothing is being done right now._"]
    L.append("")

    parked = [e for e in ideas if e.get("state") == "parked"]
    L += ["## 😴 Sleeping (by topic)", "", "Sleeping is fine. These ideas wait for the right time. Nothing is wrong.", ""]
    if not parked:
        L += ["_Nothing is sleeping._", ""]
    by = {}
    for e in parked:
        by.setdefault(prim_topic(e), []).append(e)
    for t in sorted(by, key=lambda t: (-len(by[t]), t)):
        dated = sorted([e.get("parked_until") for e in by[t] if e.get("parked_until")])
        cond = sum(1 for e in by[t] if e.get("wake_condition"))
        head = "### %s (%d sleeping)" % (S.one_line(t, 40), len(by[t]))
        extra = []
        if dated:
            extra.append("next wake-up %s" % dated[0])
        if cond:
            extra.append("%d wait for something to happen" % cond)
        L.append(head + (" · " + ", ".join(extra) if extra else ""))
        L += [line(e, now, "⏰ " + wake_text(e)) for e in sorted(by[t], key=lambda e: (e.get("parked_until") or "9999", -score_total(e)))]
        L.append("")

    L += ["## 🏷️ By topic", ""]
    topics = {}
    for e in ideas:
        if e.get("state") in ("triaged", "active", "parked"):
            topics.setdefault(prim_topic(e), []).append(e)
    for t in sorted(topics):
        c = {s: sum(1 for e in topics[t] if e.get("state") == s) for s in ("triaged", "active", "parked")}
        L.append("- **%s**: %d doing now · %d sorted · %d sleeping" % (S.one_line(t, 40), c["active"], c["triaged"], c["parked"]))
    if not topics:
        L.append("_No sorted ideas yet._")
    L.append("")
    L += backfill_section(reg, now)
    L += sources_section(reg, now)
    L += ["---", "", P.footer("Made by the idea system. Please do not edit: changes are overwritten. Your own notes stay where they are, for example in the inbox folder."), ""]
    return "\n".join(L).rstrip("\n") + "\n"


def backfill_section(reg: dict, now) -> list:
    """'Old notes': counts + the pending batch by topic (never a message, never 'stuck')."""
    bf = [e for e in S.visible(reg) if S.is_backfill(e)]
    L = ["## 📦 Old notes", ""]
    if not bf:
        return L + ["_No old notes found yet._", ""]
    wait = [e for e in bf if e.get("state") == "inbox"]
    pend = [e for e in bf if e.get("bf_pending") and e.get("state") == "triaged"]
    done = [e for e in bf if not e.get("bf_pending")]
    dup = [e for e in bf if e.get("possible_duplicate") or e.get("duplicate_candidates")]
    miss = [e for e in bf if e.get("missing")]
    L.append("%s found. We only read them. We never change them." % P.plural(len(bf), "old note"))
    L.append("⏳ %d wait for the local model · 😴 %d set to sleep, waiting for your yes · ✅ %d decided · 👀 %d may be copies%s." % (
        len(wait), len(pend), len(done), len(dup), (" · ❓ %d not found where they were" % len(miss)) if miss else ""))
    L.append("")
    if pend:
        by = {}
        for e in pend:
            by.setdefault(prim_topic(e), []).append(e)
        L += ["**😴 Set to sleep, by topic** (never counted as stuck, never in a message):", ""]
        for t in sorted(by, key=lambda t: (-len(by[t]), t)):
            top = sorted(by[t], key=lambda e: -score_total(e))[:3]
            L.append("- **%s** (%d): %s%s" % (S.one_line(t, 40), len(by[t]), "; ".join(link(e) for e in top),
                                              (" +%d more" % (len(by[t]) - 3)) if len(by[t]) > 3 else ""))
        L.append("")
    if dup:
        L += ["**👀 May be copies** (never joined or deleted; you decide):", ""]
        byid = {e["client_id"]: e for e in bf}
        seen = set()
        for e in sorted(dup, key=lambda e: e["path"]):
            for oid in e.get("possible_duplicate") or []:
                k = tuple(sorted((e["client_id"], oid)))
                if k not in seen and oid in byid:
                    seen.add(k)
                    L.append("- %s = %s (same words)" % (link(e), link(byid[oid])))
            for d in e.get("duplicate_candidates") or []:
                k = tuple(sorted((e["client_id"], d["id"])))
                if k not in seen and d["id"] in byid:
                    seen.add(k)
                    L.append("- %s ~ %s (%s)" % (link(e), link(byid[d["id"]]), S.one_line(d.get("reason"), 80)))
        L.append("")
    return L


def sources_section(reg: dict, now) -> list:
    from . import sources as SRC
    L = ["## 📚 Where ideas come from", ""]
    if not SRC.exists():
        return L + ["_Not set up yet._", ""]
    doc = SRC.load(now)
    for r in SRC.source_stats(reg, doc, now):
        L.append("- `%s` (%s%s%s): %d files · %d indexed · %d skipped · %d copies" % (
            r["path"], r["kind"], ", we only read it" if r["index_only"] else ", we may add labels", "" if r["active"] else ", removed",
            r["found"], r["indexed"], sum(r["skipped"].values()), r["duplicates"]))
    cands = [c for c in SRC.list_candidates(doc) if not c.get("approved")]
    L += ["", "Last look: %s.%s" % (doc.get("last_scan") or "never",
                                    (" %d notes that look like ideas wait for your OK. _(Hermes: ideas-cli candidates)_" % len(cands)) if cands else ""), ""]
    return L


def write_dashboard(reg: dict, now) -> bool:
    return write_if_changed(S.dashboard_path(), render_dashboard(reg, now))


# ----------------------------------------------------------------------------- topic review
def _sim_tokens(e: dict) -> set:
    from .triage import tokens
    return tokens(" ".join([str(e.get("title") or ""), str(e.get("next_step") or "")]))


def gather(reg: dict, topic: str) -> list:
    """Every idea on the topic (inbox, triaged, active, parked) + similar ideas from OTHER topics (flagged)."""
    mine = [e for e in live(reg) if topic in (e.get("topics") or [])]
    base = set()
    for e in mine:
        base |= _sim_tokens(e)
    from .triage import tokens
    base |= tokens(topic)
    items = [(e, "") for e in mine]
    for e in live(reg):
        if e in mine or not e.get("topics"):
            continue
        shared = len(_sim_tokens(e) & base)
        if shared >= 2:
            items.append((e, "from another topic (%s)" % e["topics"][0]))
    items.sort(key=lambda x: (-score_total(x[0]), x[0].get("created") or ""))
    return items


def build_review(reg: dict, topic: str, now: datetime.datetime) -> dict:
    items = gather(reg, topic)
    heads = {}
    if TH.live_threads(reg):   # Phase 6: threads first (name, member count, best score), loose notes below
        items, heads = TH.review_order(reg, items)
    top, rest = items[:REVIEW_TOP], items[REVIEW_TOP:]
    return {"topic": topic, "heads": {k: v for k, v in heads.items() if k < len(top)}, "total": len(items), "parked": sum(1 for e, _ in items if e.get("state") == "parked"),
            "top": top, "rest": rest, "ids": [e["client_id"] for e, _ in top]}


def _safe_name(topic: str) -> str:
    return re.sub(r"[\\/:*?\"<>|#^\[\]]", "", topic).strip() or "Topic"


def review_path(topic: str) -> str:
    return os.path.join(S.reviews_dir(), _safe_name(topic) + ".md")


def review_url(topic: str) -> str:
    from urllib.parse import quote
    return "obsidian://open?vault=%s&file=%s" % (quote(S.vault_name(), safe=""), quote("_Notes System/Idea Reviews/" + _safe_name(topic), safe=""))


def render_review(rv: dict, now: datetime.datetime) -> str:
    t = rv["topic"]
    L = ["---", "title: Idea Review - %s" % S.one_line(t, 40), "type: idea-review", "generated: true", "---", "",
         "# 💡 Idea Review: %s" % S.one_line(t, 40), "",
         "> [!tip] 👉 What to do",
         "> Tell Hermes with the numbers below.",
         "> Example: **do now 1 and 3, later 2, drop 4**", "",
         "⭐ %s about this topic (%d sleeping). Here are the best %d." % (P.plural(rv["total"], "idea is", "ideas are"), rv["parked"], len(rv["top"])), ""]
    for i, (e, flag) in enumerate(rv["top"], 1):
        if (i - 1) in rv.get("heads", {}):
            L += ["", rv["heads"][i - 1], ""]
        sc = e.get("score") or {}
        L.append("%d. %s%s `%s`" % (i, "%s " % P.state_tag(e.get("state")), link(e), sid(e)) + ((" · ⏰ " + wake_text(e)) if e.get("state") == "parked" else ""))
        if sc:
            L.append("   ⭐ Score %s out of 15 (payoff %s, effort %s, fit %s). %s" % (sc.get("total"), sc.get("impact"), sc.get("effort"), sc.get("fit"), P.get(sc, "reason", "reason")))
        if nxt(e):
            L.append("   " + nxt(e))
        if flag:
            L.append("   🔀 *%s*" % flag)
        L.append("")
    if not rv["top"]:
        L.append("_No ideas on this topic._")
    if rv["rest"]:
        L += ["**+%d more**" % len(rv["rest"]), ""]
        L += ["- %s `%s` · %s%s" % (link(e), sid(e), P.state_tag(e.get("state")), (" · " + f) if f else "") for e, f in rv["rest"]]
    L += ["", "**Do now** = start it. Nothing starts until you say yes.", "**Later** = let it sleep, maybe until a day you pick.", "**Drop** = stop. Nothing is deleted.", "",
          "---", "", P.footer("Hermes: ideas-cli review-topic \"%s\" --do 1,3 --later 2 --drop 4 · effort: 5 is hard, 1 is easy" % S.one_line(t, 40)), ""]
    return "\n".join(L)


def make_review(reg: dict, topic: str, now: datetime.datetime, write: bool = True) -> dict:
    """Builds the review, records the numbering in meta.reviews and writes the note. Caller holds the registry lock."""
    rv = build_review(reg, topic, now)
    S.meta(reg)["reviews"][topic] = {"at": S.iso(now), "ids": rv["ids"], "more": len(rv["rest"])}
    if write:
        write_if_changed(review_path(topic), render_review(rv, now))
    return rv


def review_message(rv: dict) -> str:
    titles = "; ".join(S.title_of(e) for e, _ in rv["top"][:3])
    par = (" (%d parked)" % rv["parked"]) if rv["parked"] else ""
    return "%s is starting: %d idea%s%s.\nTop: %s\nOpen %s - reply e.g. do now 1,3 / later 2 / drop 4" % (
        rv["topic"], rv["total"], "" if rv["total"] == 1 else "s", par, titles, review_url(rv["topic"]))


# ----------------------------------------------------------------------------- lifecycle (registry only, nothing moved)
def auto_park(reg: dict, now: datetime.datetime) -> list:
    """30 days without movement -> parked (triaged or active only). Never promoted/dropped. Returns parked ids."""
    out = []
    for e in S.visible(reg):
        if e.get("state") not in ("triaged", "active") or e.get("bf_pending"):
            continue  # a pending backfill proposal waits for the ONE batch confirm; it is not moved by a timer
        last = S.parse_iso(e.get("last_moved") or e.get("triage_at") or e.get("created"))
        if last and (now - last) >= datetime.timedelta(days=S.PARK_AFTER_DAYS):
            S.apply_state(reg, e, "parked", now, actor="auto")
            S.log(e, now, "auto-parked", reason="30 days without movement")
            out.append(e["client_id"])
    return out


def _topic_recent(reg: dict, topic: str, now) -> bool:
    cut = now - datetime.timedelta(days=RECENT_DAYS)
    last = S.parse_iso(S.meta(reg)["topic_cooldown"].get(topic))
    if last and last >= cut:
        return True
    for e in live(reg):
        if topic in (e.get("topics") or []) and e.get("state") != "parked":
            mv = S.parse_iso(e.get("last_moved") or e.get("created"))
            if mv and mv >= cut:
                return True
    return False


def due_wakeups(reg: dict, now: datetime.datetime) -> dict:
    """topic -> parked ideas whose park-until date has arrived and not yet fired."""
    out = {}
    t0 = S.today(now)
    for e in S.visible(reg):
        if e.get("state") == "parked" and e.get("parked_until") and e["parked_until"] <= t0 and not e.get("wake_fired"):
            out.setdefault(prim_topic(e), []).append(e)
    return out


def monthly_lines(reg: dict, now) -> list:
    pool = []
    t0 = S.today(now)
    for e in S.visible(reg):
        if e.get("state") != "parked":
            continue
        pa = S.parse_iso(e.get("parked_at"))
        if pa and (now - pa) < datetime.timedelta(days=S.PARK_AFTER_DAYS):
            continue  # parked recently: not yet worth a second look
        if e.get("parked_until") and e["parked_until"] > t0:
            continue  # date set and not here yet: leave it alone
        if e.get("parked_until") and not e.get("wake_fired"):
            continue  # a due date is handled by the park-until trigger, not here
        if not e.get("wake_condition") and any(_topic_recent(reg, t, now) for t in (e.get("topics") or [])):
            continue
        pool.append(e)
    pool.sort(key=lambda e: (0 if e.get("wake_condition") else 1, -score_total(e)))
    pool = pool[:MONTHLY_MAX]
    if not pool:
        return []
    out = []
    plain = [e for e in pool if not e.get("wake_condition")]
    cond = [e for e in pool if e.get("wake_condition")]
    if plain:
        out.append("Worth a second look: " + "; ".join(S.title_of(e) for e in plain))
    for e in cond:
        out.append("Still waiting on \"%s\"? Idea: %s. Say 'wake %s' or ignore." % (e["wake_condition"], S.title_of(e), sid(e)))
    return out[:3]


def decide_messages(reg: dict, now: datetime.datetime, dry_run: bool = False) -> list:
    """The whole 'does Amit need a message' logic. Mutates reg (marks things handled); the caller persists it under the
    lock (or not at all in dry-run). Returns a list of message strings; [] = send NOTHING."""
    msgs = []
    m = S.meta(reg)
    if m.get("digest_mode", "needs-decision-only") == "off":
        return []
    # 0. one-shot lines queued by Hermes (`ideas-cli threads notify-ready`): sent once by the next tick, then cleared
    once = [str(x) for x in (m.get("notify_once") or []) if x]
    if once:
        msgs.extend(once)
        m["notify_once"] = []
    # 1. untriaged for 48 h (not a note we cannot find, not conflicts)
    stuck = []
    for e in S.visible(reg):
        if e.get("state") != "inbox" or e.get("stuck_flagged") or e.get("missing") or e.get("triage_at") or S.is_backfill(e):
            continue  # backfilled old notes are silent: never 'stuck', never in a message
        c = S.parse_iso(e.get("created"))
        if c and (now - c) >= datetime.timedelta(hours=S.STUCK_HOURS):
            stuck.append(e)
    if stuck:
        for e in stuck:
            e["stuck_flagged"] = S.iso(now)
        msgs.append("%d idea%s waiting 48 h+ for triage (model offline?). Oldest: %s" % (
            len(stuck), "" if len(stuck) == 1 else "s", os.path.basename(stuck[0]["path"]).replace(".md", "")))
    # 2. park-until dates due (topic review, cooldown applies; blocked ones retry later)
    handled = set()
    for topic, es in sorted(due_wakeups(reg, now).items()):
        if not SG.cooldown_ok(reg, topic, now):
            continue
        rv = make_review(reg, topic, now, write=not dry_run)
        SG.mark_fired(reg, topic, now)
        for e in es:
            e["wake_fired"] = S.iso(now)
        handled.add(topic)
        msgs.append(review_message(rv))
    # 3. topic start signals (Projects table / Open Loops)
    for ev in SG.collect(reg, now):
        if ev.get("ask"):
            msgs.append("New %s '%s': which idea topic fits it? Reply: map %s = <topic>" % (
                "project" if ev["kind"].startswith("project") else "open loop", S.one_line(ev["name"], 50), S.one_line(ev["name"], 50)))
            continue
        for topic in ev.get("topics") or []:
            if topic in handled or not SG.cooldown_ok(reg, topic, now):
                continue
            rv = build_review(reg, topic, now)
            if rv["total"] == 0:
                continue  # nothing to review: stay silent, do not burn the cooldown
            make_review(reg, topic, now, write=not dry_run)
            SG.mark_fired(reg, topic, now)
            handled.add(topic)
            msgs.append(review_message(rv))
    # 4. weekly: at most one line, only if a decision is needed (Sunday evening)
    wk = "%d-W%02d" % now.isocalendar()[:2]
    if now.weekday() == 6 and now.hour >= WEEKLY_HOUR and m.get("last_weekly") != wk:
        need = [e for e in S.visible(reg) if e.get("state") == "triaged" and e.get("proposed_state") == "active"]
        need += [e for e in S.visible(reg) if e.get("rereview")]
        if need:
            m["last_weekly"] = wk  # marked only when a line is sent: a decision that appears later in the evening still gets its one line
            msgs.append("%d idea%s need%s a yes/no (see Ideas Dashboard > Needs your decision)." % (
                len(need), "" if len(need) == 1 else "s", "s" if len(need) == 1 else ""))
    # 5. monthly worth-a-second-look: first tick of a month from 09:00
    mo = now.strftime("%Y-%m")
    if now.hour >= MONTHLY_HOUR and m.get("last_monthly") != mo:
        ml = monthly_lines(reg, now)
        if ml:
            m["last_monthly"] = mo
            msgs += ml
    return msgs
