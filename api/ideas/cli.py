"""ideas-cli: the one entry point for the idea system jobs and for Amit's decisions.

  tick [--dry-run]      scan inbox -> triage quiet ideas -> lifecycle -> messages -> dashboard. Prints ONLY the Telegram
                        text (empty output = send nothing). Run every 5 min by a Hermes cron (no-agent) job.
  triage [--dry-run]    scan + triage only
  dashboard             regenerate Ideas Dashboard.md
  list [--state S]      one line per idea
  state ID STATE [--until YYYY-MM-DD] [--when TEXT] [--to TEXT]   explicit tap: any state incl. promoted/dropped
  confirm [ID...|--all] accept the proposed state (parked/active) of triaged ideas (batch confirm)
  wake ID               un-park an idea (answer to a condition check)
  review-topic TOPIC [--do 1,3] [--later 2 [--until D|--when T]] [--drop 4]
                        no flags: build/refresh the review note + print the message text; flags: apply decisions
  map PROJECT TOPIC...  remember which topics a project's ideas belong to [--review]
  accept-change ID      note changed after review: accept the new text and queue it for triage again
"""
from __future__ import annotations

import argparse
import copy
import datetime
import fcntl
import os
import sys

if __package__ in (None, ""):
    sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    __package__ = "ideas"

from . import signals as SG  # noqa: E402
from . import store as S  # noqa: E402
from . import triage as T  # noqa: E402
from . import views as V  # noqa: E402


def tick(now=None, llm=None, dry_run=False, limit=3) -> dict:
    now = now or datetime.datetime.now()
    out = {"triage": [], "parked": [], "messages": [], "dashboard": None}
    if dry_run:
        reg = copy.deepcopy(S.read())
        out["triage"] = T.run(now, llm, dry_run=True, limit=limit)
        S.scan_inbox(reg, now)
        out["parked"] = V.auto_park(reg, now)
        out["messages"] = V.decide_messages(reg, now, dry_run=True)
        out["dashboard"] = "would change" if V.render_dashboard(reg, now) != _cur(S.dashboard_path()) else "unchanged"
        return out
    out["triage"] = T.run(now, llm, dry_run=False, limit=limit)

    def life(reg):
        out["parked"] = V.auto_park(reg, now)
        out["messages"] = V.decide_messages(reg, now)
    S.mutate(life)
    out["dashboard"] = "written" if V.write_dashboard(S.read(), now) else "unchanged"
    return out


def _cur(path):
    try:
        return open(path, encoding="utf-8").read()
    except OSError:
        return None


def _ids(spec):
    try:
        return [int(x) for x in str(spec).replace(" ", "").split(",") if x]
    except ValueError:
        raise S.IdeaError("numbers like 1,3")


def review_topic(topic, now, do=None, later=None, drop=None, until=None, when=None) -> dict:
    """No decisions: refresh the note and return the message. With decisions: apply all of them in ONE atomic update."""
    res = {"lines": [], "message": None}

    def fn(reg):
        m = S.meta(reg)
        if not (do or later or drop):
            rv = V.make_review(reg, topic, now)
            SG.mark_fired(reg, topic, now)
            res["message"] = V.review_message(rv)
            return
        rec = m["reviews"].get(topic)
        if not rec:
            raise S.IdeaError("no review yet for this topic: run review-topic first")
        picks = [(n, "active") for n in (do or [])] + [(n, "parked") for n in (later or [])] + [(n, "dropped") for n in (drop or [])]
        nums = [n for n, _ in picks]
        if len(set(nums)) != len(nums):
            raise S.IdeaError("a number is in two lists")
        plan = []
        for n, st in picks:
            if not 1 <= n <= len(rec["ids"]):
                raise S.IdeaError("number %d is not in the review" % n)
            plan.append((S.find(reg, rec["ids"][n - 1]), st, n))
        for e, st, n in plan:  # validate everything first (until/when), then apply: all or nothing
            S.apply_state(copy.deepcopy(reg), copy.deepcopy(e), st, now, until if st == "parked" else None,
                          when if st == "parked" else None, actor="cli")
        for e, st, n in plan:
            S.apply_state(reg, e, st, now, until if st == "parked" else None, when if st == "parked" else None, actor="cli")
            if st == "active":
                e["action_pending"] = True  # an Open Loops row / task is created only after a confirm tap (Phase 3)
            res["lines"].append("%d %s -> %s" % (n, S.title_of(e), st))
        V.make_review(reg, topic, now)
    S.mutate(fn)
    S.mutate(lambda reg: None)
    V.write_dashboard(S.read(), now)
    return res


def main(argv=None, now=None, llm=None, out=print) -> int:
    ap = argparse.ArgumentParser(prog="ideas-cli", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("tick", "triage"):
        p = sub.add_parser(name)
        p.add_argument("--dry-run", action="store_true")
        p.add_argument("--limit", type=int, default=3)
    sub.add_parser("dashboard")
    p = sub.add_parser("list")
    p.add_argument("--state")
    p = sub.add_parser("state")
    p.add_argument("id")
    p.add_argument("state")
    p.add_argument("--until")
    p.add_argument("--when")
    p.add_argument("--to")
    p = sub.add_parser("confirm")
    p.add_argument("ids", nargs="*")
    p.add_argument("--all", action="store_true")
    p = sub.add_parser("wake")
    p.add_argument("id")
    p = sub.add_parser("review-topic")
    p.add_argument("topic")
    p.add_argument("--do")
    p.add_argument("--later")
    p.add_argument("--drop")
    p.add_argument("--until")
    p.add_argument("--when")
    p = sub.add_parser("map")
    p.add_argument("project")
    p.add_argument("topics", nargs="+")
    p.add_argument("--review", action="store_true")
    p = sub.add_parser("accept-change")
    p.add_argument("id")
    a = ap.parse_args(argv)
    now = now or datetime.datetime.now()
    try:
        if a.cmd == "tick":
            lk = os.open(os.path.expanduser("~/.hermes/locks/ideas-tick.lock"), os.O_RDWR | os.O_CREAT, 0o644)
            try:
                fcntl.flock(lk, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                return 0  # a previous tick is still running (slow model): stay silent
            r = tick(now, llm, a.dry_run, a.limit)
            if a.dry_run:
                out("DRY RUN (nothing written, no message sent)")
                out("triage: %s" % r["triage"])
                out("auto-park (30 days): %s" % r["parked"])
                out("dashboard: %s" % r["dashboard"])
                out("messages that WOULD be sent: %s" % (r["messages"] or "none"))
            else:
                msg = "\n".join(r["messages"])
                if msg:
                    out(msg)  # stdout is the Telegram message; empty = nothing sent
        elif a.cmd == "triage":
            for r in T.run(now, llm, a.dry_run, a.limit):
                out(r)
        elif a.cmd == "dashboard":
            out("written" if V.write_dashboard(S.read(), now) else "unchanged")
        elif a.cmd == "list":
            for e in S.visible(S.read()):
                if not a.state or e.get("state") == a.state:
                    out("%s  %-8s %s  %s" % (V.sid(e), e.get("state"), S.title_of(e), ",".join(e.get("topics") or [])))
        elif a.cmd == "state":
            r = S.set_state(a.id, a.state, now, a.until, a.when, a.to, actor="cli")
            S.mutate(lambda reg: None)
            V.write_dashboard(S.read(), now)
            out(r)
        elif a.cmd == "confirm":
            done = []

            def fn(reg):
                for e in S.visible(reg):
                    if e.get("state") == "triaged" and e.get("proposed_state"):
                        if a.all or any(str(e["client_id"]).startswith(i) for i in a.ids):
                            S.apply_state(reg, e, e["proposed_state"], now, actor="cli")
                            done.append(V.sid(e))
            S.mutate(fn)
            V.write_dashboard(S.read(), now)
            out("confirmed %d: %s" % (len(done), " ".join(done)))
        elif a.cmd == "wake":
            out(S.set_state(a.id, "triaged", now, actor="cli"))
            V.write_dashboard(S.read(), now)
        elif a.cmd == "review-topic":
            r = review_topic(a.topic, now, _ids(a.do) if a.do else None, _ids(a.later) if a.later else None,
                             _ids(a.drop) if a.drop else None, a.until, a.when)
            for ln in r["lines"]:
                out(ln)
            if r["message"]:
                out(r["message"])
        elif a.cmd == "map":
            topics = S.validate_topics(a.topics, S.known_topics(S.read()))

            def fn(reg):
                S.meta(reg)["project_topics"][a.project] = topics
            S.mutate(fn)
            out("mapped %s -> %s" % (a.project, ", ".join(topics)))
            if a.review:
                for t in topics:
                    if SG.cooldown_ok(S.read(), t, now):
                        out(review_topic(t, now)["message"])
        elif a.cmd == "accept-change":
            def fn(reg):
                e = S.find(reg, a.id)
                data = S.read_note(e)
                if data is None:
                    raise S.IdeaError("note not found")
                e["sha256"] = S.sha_hex(data)
                e["rereview"] = False
                e["state"] = "inbox"
                e.pop("triage_at", None)
                e.pop("proposed_state", None)
                e["last_change"] = S.iso(now)
                S.log(e, now, "change-accepted")
            S.mutate(fn)
            out("accepted: will be triaged again after the quiet period")
    except S.IdeaError as ex:
        out("error: %s" % ex)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
