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

Phase 5 (sources + read-only backfill; notes outside _New Notes Inbox/ are INDEX-ONLY, never edited):
  add-source PATH [--index-only]   include a folder or a note (path inside MainSync); outside the inbox it is always index-only
  remove-source PATH               soft: stop scanning, keep entries and history
  list-sources                     sources with state
  scan-sources [--dry-run]         index new files (no model), follow moved files by hash, flag duplicates; idempotent
  candidates [--refresh]           idea-looking root notes waiting for approval (--refresh = title heuristic + local model check)
  approve-candidates IDS|all       make approved candidates index-only note sources and index them
  report-sources                   per source: files found, indexed, skipped, duplicates flagged
  backfill [--limit N] [--dry-run] [--any-time]   model pass over pending old notes (one at a time, window + busy-flag gated)
  confirm-backfill [--topic T]     the ONE batch confirm: accept 'parked' for all (or one topic's) backfilled notes
  manifest write|check             sha256 manifest of every source file: proof that no note was touched

Phase 6 (threads: related notes = one big idea; the AI proposes, Amit confirms per thread; index-only):
  threads list | show ID | confirm ID | rename ID NAME | split ID NOTE... [--name N] | merge ID ID | reject ID | move NOTE ID
  threads pilot [--reselect]       the ~20 pilot notes (strongest links)
  threads run [--all] [--no-model] pilot run (default); --all only works after `threads run-all on` (Hermes, on Amit's say-so)
  threads run-all on|off           the switch threads.run_all (default off). Phase 10: the first `run --all` freezes the pictures that exist (the pilot): never
                                   re-grouped; other notes are grouped into NEW proposed pictures, or get a 'belongs to this picture?' proposal; resumable, paced
                                   (KB_IDEA_PACE_S, default 2 s after each model call), prints the model time used
  threads notify-ready [TEXT]      queue ONE Telegram line (default 'Constellation proposals are ready to review'); the next tick sends it once
  galaxy label [--no-model] [--force]   one model call: a plain main-topic label per constellation (galaxy names); galaxy list shows the galaxies
  threads eval [--no-model]        precision of each similarity signal on the labelled mini-set
  threads refresh                  regenerate Idea Threads/ notes + canvas + dashboard from the registry
Phase 8 (chains, links, strength, thread -> project; the AI proposes, Amit decides):
  threads chains [--no-model]      build the chain (ordered steps + gaps) of every thread that has none or a stale one
  threads chain ID [show|build [--force]|reorder S1 S2..|add-step TITLE [--after S] [--notes N,N] [--stage ST]|drop-step S|rename-step S TITLE]
  threads links [find]             list cross-thread links / `find` asks the local model (types: depends-on shares-resource variation-of same-audience)
  threads link ID ID [--reason R] [--type T] | unlink ID ID     add / remove a link by hand (unlink keeps the record, never re-proposed)
  threads strength                 strength guide per thread (formula printed)
  threads propose-project ID [--dry-run]   DRAFT project page into Idea Threads/_Drafts/ only

Phase 9 (plain wording: Star = one idea note, Constellation = a thread, Galaxy = a group of constellations by topic, Starline = a link):
  constellations ...               same as `threads ...` (also: stars ..., starlines ... = `threads links` by default); every old command still works
  threads galaxies                 the proposed galaxies (constellations grouped by their main topic)
  plain run [--no-model] [--force] plain rewrite of the model-written texts into plain_* display fields (originals untouched), then regenerate notes
  plain show                       how many texts have a stored plain version
  readability [FILE...] [--footer] sentence length / rare words / Devanagari / empty sections of the generated notes (default: the constellation notes + dashboard)
  threads make-project ID --confirmed-by-amit [--open-loop] [--dry-run]   the ONLY writer into the Agent Log (confirmed threads only, idempotent)

StarLink stage 2 (galaxy data file for the future constellation viewer; docs/GALAXY.md):
  galaxy build                     write Idea Threads/galaxy.json from the registry (identical bytes when nothing changed; the tick calls it only when the registry changed)
  galaxy show | check              counts / schema check of the file on disk
  galaxy privacy on|off            hide_titles: strip every title and sentence from galaxy.json (default off)
  stars icon ID EMOJI | ID --reset one emoji per star (registry field `icon`, never in a note); default by role, loose stars get a star
"""
from __future__ import annotations

import argparse
import copy
import datetime
import fcntl
import os
import sys
import time

if __package__ in (None, ""):
    sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    __package__ = "ideas"

from . import backfill as BF  # noqa: E402
from . import signals as SG  # noqa: E402
from . import sources as SRC  # noqa: E402
from . import store as S  # noqa: E402
from . import threads as TH  # noqa: E402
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
    t_start = time.time()
    out["triage"] = T.run(now, llm, dry_run=False, limit=limit)
    if SRC.exists():   # Phase 5: the sources file is the on/off switch; no model, no messages from this part
        SRC.run_scan(now)
        out["backfill"] = BF.run_pass(now, llm, started=t_start)

    def life(reg):
        if any(t["status"] == "confirmed" for t in reg.get("threads", [])):
            TH.match_all_new(reg)   # Phase 6: 'belongs to thread X?' proposals only; never joins a thread by itself
        out["parked"] = V.auto_park(reg, now)
        out["messages"] = V.decide_messages(reg, now)
    S.mutate(life)
    out["dashboard"] = "written" if V.write_dashboard(S.read(), now) else "unchanged"
    try:   # StarLink: galaxy.json only when the registry changed; never lets the tick fail
        from . import galaxy as GX
        out["galaxy"] = GX.maybe_build(S.read(), now)
    except Exception as ex:   # noqa: BLE001
        out["galaxy"] = "error: %s" % ex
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


ALIASES = {"constellations": "threads", "stars": "threads", "starlines": "threads"}      # Phase 9: Amit's words for the same thing


def _alias(argv):
    """`ideas-cli constellations|stars|starlines ...` == `ideas-cli threads ...` (starlines with no action = list the links)."""
    argv = list(argv) if argv is not None else sys.argv[1:]
    if argv and argv[0] in ALIASES and not (argv[0] == "stars" and argv[1:2] == ["icon"]):
        word = argv[0]
        argv[0] = "threads"
        if word == "starlines" and (len(argv) == 1 or argv[1].startswith("-")):
            argv.insert(1, "links")
        elif len(argv) == 1:
            argv.insert(1, "list")
    return argv


def main(argv=None, now=None, llm=None, out=print) -> int:
    argv = _alias(argv)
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
    p = sub.add_parser("add-source")
    p.add_argument("path")
    p.add_argument("--index-only", action="store_true")
    p = sub.add_parser("remove-source")
    p.add_argument("path")
    sub.add_parser("list-sources")
    p = sub.add_parser("scan-sources")
    p.add_argument("--dry-run", action="store_true")
    p = sub.add_parser("candidates")
    p.add_argument("--refresh", action="store_true")
    p.add_argument("--all", action="store_true", help="also list the root notes that were NOT flagged")
    p = sub.add_parser("approve-candidates")
    p.add_argument("ids")
    sub.add_parser("report-sources")
    p = sub.add_parser("backfill")
    p.add_argument("--limit", type=int, default=BF.TICK_LIMIT)
    p.add_argument("--dry-run", action="store_true")
    p.add_argument("--any-time", action="store_true")
    p = sub.add_parser("confirm-backfill")
    p.add_argument("--topic")
    p = sub.add_parser("manifest")
    p.add_argument("what", choices=("write", "check"))
    p = sub.add_parser("threads")
    p.add_argument("action", choices=("list", "show", "confirm", "rename", "split", "merge", "reject", "move", "run", "run-all", "pilot", "eval", "refresh",
                                      "chain", "chains", "links", "link", "unlink", "strength", "propose-project", "make-project", "galaxies", "notify-ready"))
    p.add_argument("args", nargs="*")
    p.add_argument("--no-model", action="store_true")
    p.add_argument("--all", action="store_true")
    p.add_argument("--reselect", action="store_true")
    p.add_argument("--name")
    p.add_argument("--reason", default="")
    p.add_argument("--type")
    p.add_argument("--after")
    p.add_argument("--notes", default="")
    p.add_argument("--stage", default="custom")
    p.add_argument("--force", action="store_true")
    p.add_argument("--dry-run", action="store_true")
    p.add_argument("--confirmed-by-amit", action="store_true")
    p.add_argument("--open-loop", action="store_true")
    p = sub.add_parser("plain")
    p.add_argument("what", choices=("run", "show"))
    p.add_argument("--no-model", action="store_true")
    p.add_argument("--force", action="store_true")
    p = sub.add_parser("readability")
    p.add_argument("files", nargs="*")
    p.add_argument("--footer", action="store_true")
    p = sub.add_parser("galaxy")
    p.add_argument("action", choices=("build", "show", "check", "privacy", "label", "list"))
    p.add_argument("--no-model", action="store_true")
    p.add_argument("--force", action="store_true")
    p.add_argument("args", nargs="*")
    p = sub.add_parser("stars")         # only `stars icon ...` lands here; every other `stars ...` is the Phase 9 alias of `threads ...`
    p.add_argument("action", choices=("icon",))
    p.add_argument("args", nargs="*")
    p.add_argument("--reset", action="store_true")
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
                    if e.get("state") == "triaged" and e.get("proposed_state") and not e.get("bf_pending"):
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
        elif a.cmd == "add-source":
            r = SRC.add_source(a.path, now, True)
            out("%s: %s (%s, index-only; run scan-sources or wait for the next tick)" % (r["action"], r["source"]["path"], r["source"]["kind"]))
        elif a.cmd == "remove-source":
            out("removed (soft; entries and history kept): %s" % SRC.remove_source(a.path, now)["removed"])
            V.write_dashboard(S.read(), now)
        elif a.cmd == "list-sources":
            for r in SRC.load(now)["sources"]:
                out("%s  [%s%s]  %s  added %s%s" % (r["path"], r["kind"], ", index-only" if r["index_only"] else ", properties on",
                                                   "active" if r.get("active", True) else "REMOVED", str(r.get("added_at"))[:10],
                                                   "" if SRC.exists() else "  (default, not saved yet)"))
        elif a.cmd == "scan-sources":
            r = SRC.run_scan(now, a.dry_run)
            out(("DRY RUN (nothing written): " if a.dry_run else "") + "new %d, followed (moved) %d, changed-on-disk %d, missing %d, back %d, entries with a possible duplicate %d" % (
                len(r["new"]), len(r["followed"]), len(r["changed"]), len(r["missing"]), len(r["back"]), r["possible_duplicate"]))
            for p, v in r["per_source"].items():
                out("  %s: found %d, with text %d, skipped %s" % (p, v["found"], v["files"], {k: n for k, n in v["skipped"].items() if n} or "none"))
            if not a.dry_run:
                V.write_dashboard(S.read(), now)
        elif a.cmd == "candidates":
            if a.refresh:
                out("refreshed: %s" % SRC.refresh_candidates(now, llm))
            doc = SRC.load(now)
            cs = SRC.list_candidates(doc)
            if a.all:
                for c in doc["candidates"]:
                    if not c.get("idea"):
                        out("not flagged: %s  - %s" % (c["title"], c.get("reason", "")))
            for i, c in enumerate(cs, 1):
                out("%d. %s  %s  - %s%s" % (i, c["id"], c["title"], c.get("reason", ""), "  [APPROVED]" if c.get("approved") else ""))
            out("%d idea-looking root notes (%d approved). Approve: ideas-cli approve-candidates 1,3 | all. Nothing is indexed until you do." % (
                len(cs), sum(1 for c in cs if c.get("approved"))))
        elif a.cmd == "approve-candidates":
            r = SRC.approve_candidates(a.ids, now)
            SRC.run_scan(now)
            V.write_dashboard(S.read(), now)
            out("approved %d: %s" % (len(r["approved"]), "; ".join(r["approved"])))
        elif a.cmd == "report-sources":
            doc = SRC.load(now)
            for ln in SRC.format_report(SRC.source_stats(S.read(), doc, now), doc.get("last_scan")):
                out(ln)
        elif a.cmd == "backfill":
            r = BF.run_pass(now, llm, a.limit, ignore_window=a.any_time, dry_run=a.dry_run)
            out("%sbackfill: done %d, failed %d, near-duplicate checks %d, still pending %d, model %.0fs%s" % (
                "DRY RUN " if a.dry_run else "", len(r["done"]), len(r["failed"]), len(r["dups"]), r["pending"], r["secs"],
                (" (skipped: %s)" % r["skipped"]) if r["skipped"] else ""))
            for d in r["failed"]:
                out("  failed %s: %s" % (d["id"], d.get("why")))
            if not a.dry_run:
                V.write_dashboard(S.read(), now)
        elif a.cmd == "confirm-backfill":
            r = BF.confirm_backfill(now, a.topic)
            V.write_dashboard(S.read(), now)
            out("confirmed %d backfilled ideas as parked%s" % (r["confirmed"], (" (topic %s)" % a.topic) if a.topic else ""))
        elif a.cmd == "manifest":
            if a.what == "write":
                r = SRC.write_manifest(now)
                out("manifest written: %d files -> %s" % (r["count"], r["path"]))
            else:
                r = SRC.check_manifest(now)
                out("manifest check: %d files, changed %d, missing %d, new (not in manifest) %d -> %s" % (
                    r["checked"], len(r["changed"]), len(r["missing"]), len(r["new"]), "OK, byte-identical" if r["ok"] else "MISMATCH"))
                for p in r["changed"] + r["missing"]:
                    out("  !! " + p)
                if not r["ok"]:
                    return 3
        elif a.cmd == "threads":
            return _with_model_line(threads_cmd(a, now, llm or TH.paced(), out), out)      # real model: paused (KB_IDEA_PACE_S) after each call
        elif a.cmd == "plain":
            return _with_model_line(plain_cmd(a, now, llm or TH.paced(), out), out)
        elif a.cmd == "readability":
            return readability_cmd(a, out)
        elif a.cmd in ("galaxy", "stars"):
            return _with_model_line(galaxy_cmd(a, now, out, llm or TH.paced()), out)
    except S.IdeaError as ex:
        out("error: %s" % ex)
        return 2
    return 0


def _with_model_line(rc: int, out) -> int:
    """Phase 10: say how much local-model time a long command used (nothing printed when the model was not called)."""
    st = T.MODEL_STATS
    if st["calls"]:
        out("model time this command: %d call(s), %.0f s" % (st["calls"], st["seconds"]))
    return rc


def threads_cmd(a, now, llm, out) -> int:
    """Phase 6: Hermes runs these when Amit answers in chat. Nothing here joins or confirms anything by itself."""
    act, args = a.action, a.args

    def need(n, usage):
        if len(args) < n:
            raise S.IdeaError("usage: ideas-cli threads " + usage)
    if act == "list":
        for ln in TH.list_lines(S.read()):
            out(ln)
        m = TH.tmeta(S.read())
        out("run_all=%s, pilot notes=%d" % (m["run_all"], len(m["pilot"])))
    elif act == "show":
        need(1, "show <id>")
        for ln in TH.show_lines(S.read(), args[0]):
            out(ln)
    elif act == "confirm":
        need(1, "confirm <id>")
        out("confirmed: %s" % TH.confirm(args[0], now))
    elif act == "rename":
        need(2, "rename <id> <new name>")
        out("renamed: %s" % TH.rename(args[0], " ".join(args[1:]), now))
    elif act == "split":
        need(2, "split <id> <note-id> <note-id>... [--name NAME]")
        out("split: %s" % TH.split(args[0], args[1:], now, a.name))
    elif act == "merge":
        need(2, "merge <id> <id>")
        out("merged: %s" % TH.merge(args[0], args[1], now))
    elif act == "reject":
        need(1, "reject <id>")
        out("rejected: %s" % TH.reject(args[0], now))
    elif act == "move":
        need(2, "move <note-id> <thread-id>")
        out("moved: %s" % TH.move(args[0], args[1], now))
    elif act == "pilot":
        reg = S.read()
        if args:   # hand-picked pilot: note ids (prefixes) or file-name prefixes; replaces the automatic pick
            ids = [S.find(reg, r)["client_id"] for r in args]
            S.mutate(lambda r: TH.tmeta(r).__setitem__("pilot", ids))
        elif a.reselect or not TH.tmeta(reg)["pilot"]:
            ids = TH.pick_pilot(reg)
            S.mutate(lambda r: TH.tmeta(r).__setitem__("pilot", ids))
        byid = {e["client_id"]: e for e in S.read()["ideas"]}
        for i in TH.tmeta(S.read())["pilot"]:
            out("%s  %s" % (i[:12], S.title_of(byid[i])))
    elif act == "run-all":
        need(1, "run-all on|off")
        if args[0] not in ("on", "off"):
            raise S.IdeaError("on or off")
        S.mutate(lambda r: TH.tmeta(r).__setitem__("run_all", args[0] == "on"))
        out("threads.run_all = %s" % (args[0] == "on"))
    elif act == "notify-ready":      # Phase 10: ONE short Telegram line through the tick ('Constellation proposals are ready to review')
        line = " ".join(args) or "Constellation proposals are ready to review"

        def queue(reg):
            m = S.meta(reg)
            if line in (m.get("notify_once") or []):
                return False
            m.setdefault("notify_once", []).append(line)
            return True
        out("queued for the next tick: %s" % line if S.mutate(queue) else "already queued: %s" % line)
    elif act == "run":
        r = TH.run(now, llm, "all" if a.all else "pilot", use_model=not a.no_model)
        out("threads run (%s): scope %d notes, %d pairs compared, %d model calls (%d failed); new %d, kept %d, updated %d, 'belongs here?' proposals %d; written %s" % (
            "all" if a.all else "pilot", r["scope"], r["pairs"], r["model_calls"], r["failed"], len(r["new"]), len(r["kept"]), len(r["updated"]),
            r.get("member_hints", 0), r["written"]["canvases"]))
    elif act in ("chain", "chains", "links", "link", "unlink", "strength", "propose-project", "make-project"):
        return threads8_cmd(a, now, llm, out)
    elif act == "galaxies":
        from . import plain as P
        for ln in P.galaxy_lines(S.read()):
            out(ln)
    elif act == "refresh":   # regenerate the notes/canvas/dashboard from the registry (no model)
        out("refreshed: %s" % TH.write_outputs(S.read(), now))
        V.write_dashboard(S.read(), now)
    elif act == "eval":
        from . import threads_eval as TE
        for ln in TE.evaluate(llm, use_model=not a.no_model):
            out(ln)
    return 0


def plain_cmd(a, now, llm, out) -> int:
    """Phase 9: plain_* display fields. Originals are never touched; the notes and the dashboard are regenerated afterwards."""
    from . import plain as P
    if a.what == "show":
        reg = S.read()
        todo = P.pending(reg, True, False)
        out("plain texts: %d still to rewrite (use `ideas-cli plain run`)" % len(todo))
        for g in P.galaxies(reg):
            out("galaxy %s: %s" % (g["name"], ", ".join(t["name"] for t in g["threads"])))
        return 0
    r = P.run(llm, use_model=not a.no_model, now=now, force=a.force)
    out("plain run: %d texts, %d by the model, %d by the rules, %d changed meanwhile and skipped" % (r["todo"], r["model"], r["rules"], r["stale"]))
    TH.write_outputs(S.read(), now)
    V.write_dashboard(S.read(), now)
    return 0


def galaxy_cmd(a, now, out, llm=None) -> int:
    """StarLink stage 2: galaxy.json (api/ideas/galaxy.py) and star icons. Registry + galaxy.json only; no note, no model, no message."""
    from . import galaxy as GX
    import json
    if a.cmd == "stars":      # stars icon <id> <emoji> | stars icon <id> --reset
        if a.reset and len(a.args) == 1 or not a.reset and len(a.args) == 2:
            r = GX.set_icon(a.args[0], None if a.reset else a.args[1], a.reset, now)
            out("icon of '%s' is now %s%s (registry only; no note changed; galaxy.json rebuilt)" % (r["title"], r["icon"], " (default)" if a.reset else ""))
            return 0
        raise S.IdeaError("usage: ideas-cli stars icon <id> <emoji>   |   ideas-cli stars icon <id> --reset")
    if a.action == "label":       # Phase 10: one local-model call gives every constellation a plain main-topic label (galaxy names come from it)
        from . import plain as PL
        r = PL.label_run(llm, use_model=not a.no_model, now=now, force=a.force)
        out("galaxy labels: %d to do, %d by the model, %d by the rules" % (r["todo"], r["model"], r["rules"]))
        TH.write_outputs(S.read(), now)
        V.write_dashboard(S.read(), now)
        GX.write(S.read(), now)
    elif a.action == "list":
        from . import plain as PL
        for g in PL.galaxies(S.read()):
            out("%s  %s: %s%s" % (g["id"], g["name"], ", ".join(t["name"] for t in g["threads"]), "   (only 1 constellation)" if len(g["threads"]) == 1 else ""))
    elif a.action == "build":
        r = GX.write(S.read(), now)
        out("galaxy.json %s: %s" % ("written" if r["changed"] else "unchanged", r["path"]))
        out("counts: %s" % json.dumps(r["counts"]))
    elif a.action == "show":
        doc = json.load(open(GX.path(), encoding="utf-8"))
        for ln in GX.summary_lines(doc):
            out(ln)
    elif a.action == "check":
        doc = json.load(open(GX.path(), encoding="utf-8"))
        probs = GX.validate(doc)
        for ln in GX.summary_lines(doc):
            out(ln)
        out("schema: %s" % ("OK" if not probs else "%d problem(s): %s" % (len(probs), probs[:5])))
        return 3 if probs else 0
    elif a.action == "privacy":
        if a.args not in (["on"], ["off"]):
            raise S.IdeaError("usage: ideas-cli galaxy privacy on|off   (on = hide_titles: no titles or sentences in galaxy.json)")
        r = GX.set_privacy(a.args[0] == "on", now)
        out("hide_titles = %s; galaxy.json %s" % (a.args[0] == "on", "rewritten" if r["changed"] else "unchanged"))
    return 0


def readability_cmd(a, out) -> int:
    from . import readability as RD
    files = list(a.files)
    if not files:
        d = TH.threads_dir()
        files = [os.path.join(d, f) for f in sorted(os.listdir(d)) if f.endswith(".md")] + [S.dashboard_path()]
    bad = 0
    for r in RD.check_files(files):
        rr = RD.check(open(r["file"], encoding="utf-8").read(), skip_footer=not a.footer)
        out(RD.summary_line(os.path.basename(r["file"]), rr))
        out("   longest sentence: " + rr["longest_text"][:160])
        out("   rare words (for review): " + (", ".join(rr["uncommon"]) or "none"))
        bad += int(rr["devanagari"]) + len(rr["empty_sections"])
    return 3 if bad else 0


def threads8_cmd(a, now, llm, out) -> int:
    """Phase 8 commands (see api/ideas/chains.py). Nothing here confirms a thread or flips run_all."""
    from . import chains as CH
    act, args = a.action, a.args
    if act == "chains":
        r = CH.build_all(llm, use_model=not a.no_model, now=now, force=a.force)
        out("chains: built %s (%d by model, %d by role rules)" % (r["built"], r["model"], r["fallback"]))
    elif act == "chain":
        if not args:
            raise S.IdeaError("usage: ideas-cli threads chain <id> [show|build|reorder|add-step|drop-step|rename-step]")
        ref, sub, rest = args[0], (args[1] if len(args) > 1 else "show"), args[2:]
        if sub == "show":
            for ln in CH.chain_lines(S.read(), ref):
                out(ln)
            return 0
        if sub == "build":
            r = CH.build_all(llm, use_model=not a.no_model, now=now, ref=ref, force=a.force)
            out("chain: built %s" % r["built"] if r["built"] else "chain: nothing to build (it is edited by you or up to date; --force to rebuild)")
        elif sub == "reorder":
            out("reordered: %s" % CH.reorder(ref, rest, now))
        elif sub == "add-step":
            if not rest:
                raise S.IdeaError("usage: threads chain <id> add-step TITLE [--after S] [--notes N,N] [--stage ST]")
            out("added step %s" % CH.add_step(ref, " ".join(rest), a.after, [x for x in a.notes.split(",") if x], a.stage, now))
        elif sub == "drop-step":
            if len(rest) != 1:
                raise S.IdeaError("usage: threads chain <id> drop-step <step id>")
            out("dropped step: %s" % CH.drop_step(ref, rest[0], now))
        elif sub == "rename-step":
            if len(rest) < 2:
                raise S.IdeaError("usage: threads chain <id> rename-step <step id> NEW TITLE")
            out("renamed step to: %s" % CH.rename_step(ref, rest[0], " ".join(rest[1:]), now))
        else:
            raise S.IdeaError("chain action: show|build|reorder|add-step|drop-step|rename-step")
        for ln in CH.chain_lines(S.read(), ref):
            out(ln)
    elif act == "links":
        if args and args[0] == "find":
            out("links find: %s" % CH.find_links(llm, use_model=not a.no_model, now=now, force=a.force))
        for ln in CH.link_lines(S.read()):
            out(ln)
    elif act == "link":
        if len(args) < 2:
            raise S.IdeaError("usage: ideas-cli threads link <id> <id> [--reason R] [--type T]")
        out("linked: %s" % CH.set_link(args[0], args[1], a.reason, a.type, 3, now))
    elif act == "unlink":
        if len(args) < 2:
            raise S.IdeaError("usage: ideas-cli threads unlink <id> <id>")
        out("unlinked: %s" % CH.unlink(args[0], args[1], now))
    elif act == "strength":
        reg = S.read()
        for t in sorted(TH.live_threads(reg), key=lambda t: (-CH.strength(reg, t)["score"], t["id"])):
            out("%s  %-9s %s  %s" % (t["id"], t["status"], CH.strength_line(reg, t), t["name"]))
        out("formula: " + CH.STRENGTH_FORMULA)
    elif act == "propose-project":
        if not args:
            raise S.IdeaError("usage: ideas-cli threads propose-project <id> [--dry-run]")
        r = CH.propose_project(args[0], now, a.dry_run)
        out("%s: %s" % ("DRY RUN (nothing written)" if a.dry_run else "draft written (machine lane only; the Agent Log is untouched)", r["path"]))
        out(r["text"])
    elif act == "make-project":
        if not args:
            raise S.IdeaError("usage: ideas-cli threads make-project <id> --confirmed-by-amit [--open-loop] [--dry-run]")
        r = CH.make_project(args[0], a.confirmed_by_amit, a.open_loop, now, a.dry_run)
        if r.get("noop"):
            out("no-op: %s (%s)" % (r["page"], r.get("why")))
        elif a.dry_run:
            out("DRY RUN, would create: %s" % r["page"])
        else:
            out("project created: %s + _Projects.md row%s" % (r["page"], " + Open Loops line" if r.get("loop_added") else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
