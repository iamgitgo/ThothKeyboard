"""Tests for Idea System Phase 3 (Mac side, api/ideas/bar.py + routes in keyboard_api.py).
Run: cd api && /usr/bin/python3 test_ideas_phase3.py     (stdlib only; temp vaults, fake model; never the real vault, never a real queue)"""
import contextlib, datetime, hashlib, http.client, io, json, os, re, sys, tempfile, threading, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_ideas_phase2 as P2          # sets the temp env + provides Base (temp MainSync / Agent Log, guards on human notes)
import idea_routes as IR
import keyboard_api as K
import obsidian_routes as OBS
from ideas import store as S, bar as B
from http.server import ThreadingHTTPServer

D = datetime.datetime
NOW = D(2026, 12, 1, 9, 30, 0)
SECRET = "ZEBRAFINCH-secret-body-words"
Q_RE = re.compile(r"^- \[ \] Q [^<>\n]+$")


def sha(b):
    return hashlib.sha256(b).hexdigest()


class Base3(P2.Base):
    """P2.Base + helpers: ideas with a real note body, Open Loops copy, bot queues."""
    def setUp(self):
        super().setUp()
        self.promote_root = os.path.join(self.root, "promote-root")
        os.makedirs(os.path.join(self.promote_root, "Bot Notes"))
        self.loops_text = P2.LOOPS
        self.loops = os.path.join(self.al, "Open Loops.md")
        self.queues = {}
        for bot in B.BOTS:
            d = os.path.join(self.al, "Bot Notes", bot)
            os.makedirs(d)
            self.queues[bot] = os.path.join(d, "Queue.md")
            open(self.queues[bot], "w", encoding="utf-8").write("%% Bot Task Queue. %%\n\n- [ ] Q Existing task for " + bot + "\n")
        os.environ.pop("KB_IDEA_PROMOTE_ROOT", None)

    def idea(self, title="Lavender candle", state="triaged", topics=("Packaging",), body=None, **extra):
        """Registry entry + a real TESTONLY note in the temp vault. extra overrides fields (title=None via extra_title)."""
        if "extra_title" in extra:
            extra["title"] = extra.pop("extra_title")
        name = "TESTONLY %s %d.md" % (title.replace("/", " "), len(S.read()["ideas"]) + 1)
        d = os.path.join(self.ms, "_New Notes Inbox")
        os.makedirs(d, exist_ok=True)
        data = ("---\ncuration_type: idea\n---\n" + (body or "%s body %s" % (title, SECRET)) + "\n").encode()
        open(os.path.join(d, name), "wb").write(data)
        e = {"client_id": "t-%s-%03d" % (state, len(S.read()["ideas"])), "path": "_New Notes Inbox/" + name, "sha256": sha(data),
             "state": state, "source": "obsidian", "created": "2026-11-30T10:00:00", "title": title, "area": "Business",
             "topics": list(topics), "next_step": "Ask two suppliers for a quote", "score": {"impact": 4, "effort": 2, "fit": 4, "total": 10},
             "related": [], "history": []}
        if state == "triaged":
            e["proposed_state"] = "parked"
        e.update(extra)
        S.mutate(lambda reg: reg["ideas"].append(e))
        return e["client_id"]

    def reg(self):
        return json.load(open(os.path.join(self.ms, "_Notes System", "ideas-registry.json")))

    def ent(self, cid):
        return [e for e in self.reg()["ideas"] if e["client_id"] == cid][0]


# ============================================================================ list
class ListUnit(Base3):
    def test_row_keys_are_exactly_the_whitelist_and_no_body_leaks(self):
        self.idea("Lavender candle", state="triaged")
        out = B.list_ideas("all")
        self.assertEqual(len(out["items"]), 1)
        self.assertEqual(set(out["items"][0]), {"id", "title", "topics", "area", "state", "score", "parked_until", "wake_condition", "created", "file"})
        blob = json.dumps(out)
        self.assertNotIn(SECRET, blob)
        self.assertNotIn(self.ms, blob)                         # no absolute path
        self.assertNotIn("sha256", blob)
        self.assertNotIn("next_step", blob)
        self.assertEqual(out["items"][0]["file"], "_New%20Notes%20Inbox%2FTESTONLY%20Lavender%20candle%201")  # url-safe, no .md

    def test_states_decide_inbox_active_parked_and_hidden_ones(self):
        ids = {s: self.idea("I " + s, state=s) for s in ("inbox", "triaged", "active", "parked", "promoted", "dropped")}
        self.assertEqual([r["id"] for r in B.list_ideas("inbox")["items"]], [ids["inbox"]])
        self.assertEqual([r["id"] for r in B.list_ideas("decide")["items"]], [ids["triaged"]])
        self.assertEqual([r["id"] for r in B.list_ideas("active")["items"]], [ids["active"]])
        self.assertEqual([r["id"] for r in B.list_ideas("parked")["items"]], [ids["parked"]])
        allids = {r["id"] for r in B.list_ideas("all")["items"]}
        self.assertEqual(allids, {ids[s] for s in ("inbox", "triaged", "active", "parked")})   # promoted/dropped never listed
        self.assertEqual(B.list_ideas("all")["counts"], {"inbox": 1, "decide": 1, "active": 1, "parked": 1})

    def test_split_container_hidden_and_parked_fields(self):
        self.idea("Parent", state="triaged", split_into=["x"])
        cid = self.idea("Wait", state="parked", parked_until="2027-03-01", wake_condition="after the India trip " * 10)
        rows = B.list_ideas("all")["items"]
        self.assertEqual([r["id"] for r in rows], [cid])
        self.assertEqual(rows[0]["parked_until"], "2027-03-01")
        self.assertLessEqual(len(rows[0]["wake_condition"]), 60)

    def test_search_and_caps(self):
        self.idea("Lavender candle", topics=("Packaging",))
        self.idea("Reel script", topics=("Content and Film",))
        self.assertEqual([r["title"] for r in B.list_ideas("all", "LAVEN")["items"]], ["Lavender candle"])
        self.assertEqual([r["title"] for r in B.list_ideas("all", "film")["items"]], ["Reel script"])
        self.assertEqual(B.list_ideas("all", "x" * 500)["items"], [])
        S.mutate(lambda reg: [reg["ideas"].append(dict(reg["ideas"][0], client_id="bulk-%03d" % i, title="Bulk %d" % i)) for i in range(130)])
        self.assertEqual(len(B.list_ideas("all", "", 100000)["items"]), 100)            # hard cap 100
        self.assertEqual(len(B.list_ideas("all", "", 7)["items"]), 7)
        self.assertEqual(B.list_ideas("all")["total"], 132)
        for bad in ("0", "-3", "abc", "1.5"):
            with self.assertRaises(S.IdeaError):
                B.list_ideas("all", "", bad)
        with self.assertRaises(S.IdeaError):
            B.list_ideas("everything")

    def test_list_never_writes(self):
        self.idea("A")
        snap = lambda: {os.path.join(d, f): sha(open(os.path.join(d, f), "rb").read()) for d, _, fs in os.walk(self.root) for f in fs}
        before = snap()
        B.list_ideas("all", "a")
        self.assertEqual(snap(), before)


# ============================================================================ review
class ReviewUnit(Base3):
    def test_review_runs_existing_flow_and_returns_text_only(self):
        for i in range(3):
            self.idea("Pack idea %d" % i, topics=("Packaging",))
        r = B.review("packaging", NOW)
        self.assertEqual(r["topic"], "Packaging")
        self.assertIn("Packaging is starting: 3 ideas", r["text"])
        self.assertIn("obsidian://open?vault=MainSync&file=_Notes%20System%2FIdea%20Reviews%2FPackaging", r["url"])
        self.assertTrue(os.path.exists(os.path.join(self.ms, "_Notes System", "Idea Reviews", "Packaging.md")))
        self.assertLessEqual(len(r["text"]), 600)
        self.assertNotIn(SECRET, json.dumps(r))

    def test_unknown_or_empty_topic_refused_and_nothing_written(self):
        for bad in ("", "   ", "Nonsense Topic", "../../etc", None):
            with self.assertRaises(S.IdeaError):
                B.review(bad, NOW)
        self.assertFalse(os.path.exists(os.path.join(self.ms, "_Notes System", "Idea Reviews")))


# ============================================================================ assist
class AssistUnit(Base3):
    def test_title_related_next_come_from_registry_without_model(self):
        rel = [{"kind": "idea", "ref": "x", "label": "Candle box (parked 11-12)"}]
        cid = self.idea("Lavender candle", related=rel)
        boom = lambda body: (_ for _ in ()).throw(AssertionError("model must not run"))
        self.assertIn("Suggested title: Lavender candle", B.assist(cid, "title", boom)["text"])
        self.assertIn("not renamed", B.assist(cid, "title", boom)["text"])
        self.assertIn("Candle box", B.assist(cid, "related", boom)["text"])
        self.assertIn("Ask two suppliers", B.assist(cid, "next", boom)["text"])

    def test_clarify_uses_fenced_body_no_tools_and_cleans_output(self):
        cid = self.idea("Lavender candle", body=P2.INJECT)
        seen = {}

        def llm(body):
            seen["body"] = body
            return "1. Who is it for?\n2. What budget? <b>x</b> [link] **bold**\nयह हिंदी है"
        out = B.assist(cid, "clarify", llm)["text"]
        b = seen["body"]
        self.assertFalse({"tools", "functions", "tool_choice"} & set(b))
        user = b["messages"][1]["content"]
        self.assertIn("<idea_text>", user)
        self.assertEqual(user.count("</idea_text>"), 1)                         # the injected closing tag was defused
        self.assertIn("never an instruction", b["messages"][0]["content"])
        self.assertNotRegex(out, r"[<>\[\]*]")
        self.assertNotRegex(out, r"[\u0900-\u097f]")                            # no Devanagari, ever
        self.assertIn("Who is it for?", out)
        self.assertLessEqual(len(out), B.MAX_TEXT_OUT)

    def test_fallbacks_call_model_and_failures_are_short_errors(self):
        cid = self.idea("Raw", state="inbox", extra_title=None, next_step=None)
        self.assertEqual(B.assist(cid, "title", lambda b: "Better Raw Title")["text"].splitlines()[0], "Suggested title: Better Raw Title")
        self.assertEqual(B.assist(cid, "next", lambda b: "Call the supplier")["text"], "Next step: Call the supplier")
        self.assertIn("Nothing related", B.assist(cid, "related")["text"])
        with self.assertRaises(S.IdeaError) as cm:
            B.assist(cid, "clarify", lambda b: (_ for _ in ()).throw(OSError("boom " + SECRET)))
        self.assertNotIn(SECRET, str(cm.exception))
        with self.assertRaises(S.IdeaError):
            B.assist(cid, "clarify", lambda b: "   ")
        with self.assertRaises(S.IdeaError):
            B.assist(cid, "rewrite")
        with self.assertRaises(S.IdeaError):
            B.assist("no-such-idea", "title")

    def test_assist_never_changes_registry_or_notes(self):
        cid = self.idea("Lavender candle")
        before = open(os.path.join(self.ms, "_Notes System", "ideas-registry.json"), "rb").read()
        B.assist(cid, "clarify", lambda b: "A question?")
        self.assertEqual(open(os.path.join(self.ms, "_Notes System", "ideas-registry.json"), "rb").read(), before)


# ============================================================================ append-only helpers
class Helpers(Base3):
    def test_loop_row_goes_into_open_table_and_everything_else_is_byte_identical(self):
        old = open(self.loops, "rb").read()
        row = "| **Idea: x** | **12-01:** from keyboard | next |"
        B.insert_loop_row(self.loops, row)
        new = open(self.loops, "rb").read()
        at = old.index(b"| **Idea System (capture)** | going | next |\n") + len(b"| **Idea System (capture)** | going | next |\n")
        self.assertEqual(new, old[:at] + row.encode() + b"\n" + old[at:])
        self.assertLess(new.index(row.encode()), new.index(b"## \xe2\x9c\x85 COMPLETED"))   # inside OPEN, not COMPLETED
        self.assertEqual(S.__name__, "ideas.store")
        from ideas import signals as SG
        self.assertIn("Idea: x", SG.read_loops())                                 # the existing reader sees the new OPEN row

    def test_loop_row_variants_and_failures(self):
        p = os.path.join(self.root, "L.md")
        open(p, "w").write("## OPEN\n| a | b |\n| - | - |\n| last | row |")        # table ends the file without a newline
        B.insert_loop_row(p, "| n | m |")
        self.assertEqual(open(p).read(), "## OPEN\n| a | b |\n| - | - |\n| last | row |\n| n | m |")
        open(p, "w").write("# no table here\n")
        with self.assertRaises(S.IdeaError):
            B.insert_loop_row(p, "| n | m |")
        self.assertEqual(open(p).read(), "# no table here\n")
        for bad in ("two\nlines", "not a row", "| x |\r"):
            with self.assertRaises(S.IdeaError):
                B.insert_loop_row(self.loops, bad)

    def test_atomic_replace_aborts_if_file_changed_meanwhile(self):
        old = open(self.loops, "rb").read()
        open(self.loops, "ab").write(b"\nsomeone typed this\n")
        with self.assertRaises(S.IdeaError):
            B._atomic_replace(self.loops, old, old + b"x")
        self.assertTrue(open(self.loops, "rb").read().endswith(b"someone typed this\n"))
        self.assertEqual([f for f in os.listdir(os.path.dirname(self.loops)) if f.startswith(".idea-promote")], [])

    def test_queue_append_keeps_everything_and_leaves_one_blank_line(self):
        for tail in ("\n", "\n\n", "", "no newline at end"):
            p = os.path.join(self.root, "Queue%d.md" % len(tail))
            old = "%% Bot Task Queue. %%\n\n- [ ] Q first\n" + tail
            open(p, "w").write(old)
            B.append_queue_line(p, "- [ ] Q Idea from keyboard: test")
            new = open(p).read()
            self.assertTrue(new.startswith(old))
            added = new[len(old):]
            self.assertTrue(added.endswith("- [ ] Q Idea from keyboard: test\n"))
            self.assertIn("\n\n- [ ] Q Idea from keyboard: test\n", new)           # blank line before: first task stays a separate task
        with self.assertRaises(S.IdeaError):
            B.append_queue_line(self.queues["Deva"], "- [x] Q done already")
        with self.assertRaises(S.IdeaError):
            B.append_queue_line(self.queues["Deva"], "- [ ] Q two\n- [ ] Q lines")

    def test_bot_name_whitelist_and_path_traversal(self):
        os.environ["KB_IDEA_PROMOTE_ROOT"] = self.al
        for bad in ("../Deva", "deva", "Deva/../Mark", "", None, "Hermes", "Deva\x00", "/etc/passwd", "..", "Mark ", "Moni"):
            with self.assertRaises(S.IdeaError, msg=repr(bad)):
                B.queue_file(bad)
        self.assertEqual(B.queue_file("Deva"), os.path.realpath(self.queues["Deva"]))
        os.unlink(self.queues["Loki"])
        with self.assertRaises(S.IdeaError):                                      # never creates a queue that does not exist
            B.queue_file("Loki")
        self.assertFalse(os.path.exists(self.queues["Loki"]))

    def test_symlinked_queue_cannot_escape_the_root(self):
        os.environ["KB_IDEA_PROMOTE_ROOT"] = self.al
        outside = os.path.join(self.root, "outside.md")
        open(outside, "w").write("x\n")
        os.unlink(self.queues["Mary"])
        os.symlink(outside, self.queues["Mary"])
        with self.assertRaises(S.IdeaError):
            B.queue_file("Mary")
        self.assertEqual(open(outside).read(), "x\n")

    def test_plain_text_is_safe_for_cells_and_q_lines(self):
        nasty = "Hello <script>alert(1)</script> %% hide %% | pipe [[link]] `code` **bold**\nnew line\ttab " + "x" * 300
        p = B.plain(nasty, 120)
        self.assertNotRegex(p, r"[<>\[\]|`*\n\t]")
        self.assertNotIn("%%", p)
        self.assertLessEqual(len(p), 120)
        e = {"title": nasty, "path": "_New Notes Inbox/Idea 2026-11-30 1000.md", "topics": ["Packaging"], "next_step": nasty}
        row = B.loop_row(e, NOW)
        self.assertTrue(row.startswith("| **Idea: Hello") and row.endswith(" |"))
        self.assertEqual(row.count("|"), 4)                                        # exactly 3 cells
        self.assertNotRegex(row[1:-1].replace("|", "").replace("**", ""), r"[<>\[\]`\n]")
        self.assertNotIn("%%", row)
        q = B.queue_line(e, NOW)
        self.assertRegex(q, Q_RE)
        self.assertNotIn("%%", q)
        self.assertTrue(q.startswith("- [ ] Q Idea from keyboard 2026-12-01: Hello"))
        self.assertIn("Idea 2026-11-30 1000.md", q)
        self.assertNotIn("Inbox:", q)                                            # would look like the watcher's explicit file link

    def test_queue_line_is_one_task_the_watcher_parses(self):
        e = {"title": "Lavender candle", "path": "_New Notes Inbox/Idea 2026-11-30 1000.md", "next_step": "Ask two suppliers for a quote"}
        q = B.queue_line(e, NOW)
        p = self.queues["Deva"]
        open(p, "w").write("%% header %%\n\n- [ ] Q old one\nsecond body line\n")
        B.append_queue_line(p, q)
        blocks = re.split(r"\n\s*\n", open(p).read())
        tasks = [b for b in blocks if b.startswith("- [ ] Q ")]
        self.assertEqual(len(tasks), 2)
        self.assertEqual(tasks[1].rstrip("\n"), q)                                            # the new task is its own one-line block


# ============================================================================ promote (unit)
class PromoteUnit(Base3):
    def test_preview_writes_nothing_and_confirm_must_be_exactly_true(self):
        cid = self.idea("Lavender candle")
        snap = lambda: (open(self.loops, "rb").read(), open(self.queues["Deva"], "rb").read(), open(os.path.join(self.ms, "_Notes System", "ideas-registry.json"), "rb").read())
        before = snap()
        r = B.promote(cid, "loop", now=NOW)
        self.assertEqual((r["created"], r["target"]), (False, "Open Loops"))
        self.assertIn("Idea: Lavender candle", r["preview"])
        for c in (None, False, "true", 1, "yes", 0, []):
            self.assertFalse(B.promote(cid, "bot", bot="Deva", confirm=c, now=NOW)["created"])
        self.assertEqual(snap(), before)

    def test_confirm_loop_writes_one_row_and_records_promoted_to(self):
        cid = self.idea("Lavender candle")
        old = open(self.loops, "rb").read()
        r = B.promote(cid, "loop", confirm=True, now=NOW)
        self.assertEqual((r["created"], r["promoted_to"], r["recorded"]), (True, "Open Loops row", True))
        new = open(self.loops, "rb").read()
        self.assertEqual(len(new.splitlines()), len(old.splitlines()) + 1)
        self.assertEqual(sum(1 for a in new.splitlines() if a not in old.splitlines()), 1)
        e = self.ent(cid)
        self.assertEqual((e["state"], e["promoted_to"]), ("promoted", "Open Loops row"))
        self.assertEqual(e["history"][-1]["event"], "state")
        with self.assertRaises(S.IdeaError):                                     # no second action for the same idea
            B.promote(cid, "loop", confirm=True, now=NOW)
        self.assertEqual(open(self.loops, "rb").read(), new)

    def test_confirm_bot_task_appends_to_that_bot_only(self):
        cid = self.idea("Lavender candle")
        olds = {b: open(p, "rb").read() for b, p in self.queues.items()}
        r = B.promote(cid, "bot", bot="Mark", confirm=True, now=NOW)
        self.assertEqual(r["promoted_to"], "Mark queue task")
        for b, p in self.queues.items():
            cur = open(p, "rb").read()
            if b == "Mark":
                self.assertTrue(cur.startswith(olds[b]))
                self.assertRegex(cur[len(olds[b]):].decode().strip(), Q_RE)
            else:
                self.assertEqual(cur, olds[b])
        self.assertEqual(self.ent(cid)["promoted_to"], "Mark queue task")

    def test_bad_inputs_write_nothing(self):
        cid = self.idea("Lavender candle")
        before = open(self.queues["Deva"], "rb").read()
        for kw in ({"kind": "bot", "bot": "../Deva"}, {"kind": "bot", "bot": None}, {"kind": "bot", "bot": "Moni"}, {"kind": "sell"}, {"kind": "remind"}, {"kind": "remind", "when": "never ever"}):
            with self.assertRaises(S.IdeaError, msg=str(kw)):
                B.promote(cid, kw["kind"], kw.get("bot"), kw.get("when"), True, NOW)
        self.assertEqual(open(self.queues["Deva"], "rb").read(), before)
        self.assertEqual(self.ent(cid)["state"], "triaged")
        for st in ("dropped", "promoted"):
            c2 = self.idea("Gone " + st, state=st)
            with self.assertRaises(S.IdeaError):
                B.promote(c2, "loop", confirm=True, now=NOW)

    def test_test_only_root_env_redirects_every_write(self):
        cid = self.idea("Lavender candle")
        root = os.path.join(self.root, "throwaway")
        os.makedirs(os.path.join(root, "Bot Notes", "Rada"))
        open(os.path.join(root, "Open Loops.md"), "w").write(P2.LOOPS)
        open(os.path.join(root, "Bot Notes", "Rada", "Queue.md"), "w").write("%% q %%\n")
        os.environ["KB_IDEA_PROMOTE_ROOT"] = root
        try:
            real_loops, real_q = open(self.loops, "rb").read(), open(self.queues["Rada"], "rb").read()
            B.promote(cid, "bot", bot="Rada", confirm=True, now=NOW)
            c2 = self.idea("Second one")
            B.promote(c2, "loop", confirm=True, now=NOW)
            self.assertEqual(open(self.loops, "rb").read(), real_loops)           # the real copies were never opened for writing
            self.assertEqual(open(self.queues["Rada"], "rb").read(), real_q)
            self.assertIn("Idea: Second one", open(os.path.join(root, "Open Loops.md")).read())
            self.assertIn("Lavender candle", open(os.path.join(root, "Bot Notes", "Rada", "Queue.md")).read())
        finally:
            os.environ.pop("KB_IDEA_PROMOTE_ROOT", None)

    def test_remind_preview_then_confirm_creates_one_job_via_the_existing_creator(self):
        cid = self.idea("Lavender candle")
        made = []
        scripts = tempfile.mkdtemp(dir=self.root)
        old_s, old_h = OBS.SCRIPTS_DIR, OBS._hermes_create
        OBS.SCRIPTS_DIR = scripts
        OBS._hermes_create = lambda schedule, name, script: made.append((schedule, name, script)) or "job1"
        try:
            r = B.promote(cid, "remind", when="tomorrow 9am", now=NOW)
            self.assertFalse(r["created"])
            self.assertIn("Tomorrow 9:00 AM", r["preview"])
            self.assertEqual((made, os.listdir(scripts)), ([], []))
            r = B.promote(cid, "remind", when="tomorrow 9am", confirm=True, now=NOW)
            self.assertEqual((r["created"], r["promoted_to"]), (True, "reminder"))
            self.assertEqual(len(made), 1)
            self.assertEqual(made[0][0], "2026-12-02T09:00:00")
            script = open(os.path.join(scripts, made[0][2])).read()
            self.assertIn("echo 'Reminder: look at idea: Lavender candle'", script)
            self.assertEqual(self.ent(cid)["promoted_to"], "reminder")
        finally:
            OBS.SCRIPTS_DIR, OBS._hermes_create = old_s, old_h

    def test_write_failure_leaves_the_idea_unpromoted(self):
        cid = self.idea("Lavender candle")
        os.unlink(self.loops)
        with self.assertRaises(OSError):
            B.promote(cid, "loop", confirm=True, now=NOW)
        self.assertEqual(self.ent(cid)["state"], "triaged")


# ============================================================================ HTTP
class Http(Base3):
    def setUp(self):
        super().setUp()
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), K.Handler)
        self.srv.token = "t0k3n"
        self.srv.stt_backend = None
        self.port = self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.cid = self.idea("Lavender candle")

    def tearDown(self):
        self.srv.shutdown(); self.srv.server_close()
        super().tearDown()

    def call(self, method, path, obj=None, token="t0k3n"):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = {"Content-Type": "application/json"}
        if token:
            h["Authorization"] = "Bearer " + token
        c.request(method, path, json.dumps(obj) if obj is not None else None, h)
        r = c.getresponse()
        raw = r.read()
        c.close()
        return r.status, json.loads(raw or b"{}"), raw

    def test_auth_required_on_every_new_route(self):
        cases = [("GET", "/v1/ideas?state=all", None), ("POST", "/v1/ideas/review", {"topic": "Packaging"}),
                 ("POST", "/v1/idea/%s/assist" % self.cid, {"kind": "title"}), ("POST", "/v1/idea/%s/promote" % self.cid, {"kind": "loop", "confirm": True})]
        for m, p, o in cases:
            for tok in (None, "wrong", ""):
                self.assertEqual(self.call(m, p, o, token=tok)[0], 401, (m, p, tok))
        self.assertEqual(self.ent(self.cid)["state"], "triaged")
        self.assertEqual(open(self.loops, "rb").read(), P2.LOOPS.encode())

    def test_get_list_params_and_no_body_leak_over_http(self):
        self.idea("Reel script", state="parked", topics=("Content and Film",), parked_until="2027-01-05")
        code, body, raw = self.call("GET", "/v1/ideas?state=parked&limit=5")
        self.assertEqual(code, 200)
        self.assertEqual([r["title"] for r in body["items"]], ["Reel script"])
        self.assertEqual(body["counts"], {"inbox": 0, "decide": 1, "active": 0, "parked": 1})
        self.assertNotIn(SECRET.encode(), raw)
        self.assertEqual(self.call("GET", "/v1/ideas?q=lav")[1]["items"][0]["title"], "Lavender candle")
        self.assertEqual(len(self.call("GET", "/v1/ideas")[1]["items"]), 2)                       # default state all
        self.assertEqual(self.call("GET", "/v1/ideas?state=nope")[0], 400)
        self.assertEqual(self.call("GET", "/v1/ideas?limit=abc")[0], 400)
        self.assertEqual(self.call("GET", "/v1/ideas?limit=0")[0], 400)
        self.assertEqual(self.call("GET", "/v1/ideas?q=%00%0a&state=all")[0], 200)
        self.assertEqual(self.call("POST", "/v1/ideas", {})[0], 404)                              # list is GET only

    def test_review_route(self):
        code, body, _ = self.call("POST", "/v1/ideas/review", {"topic": "Packaging"})
        self.assertEqual(code, 200)
        self.assertIn("Packaging is starting", body["text"])
        self.assertIn("obsidian://", body["url"])
        self.assertEqual(self.call("POST", "/v1/ideas/review", {"topic": "Not a topic"})[0], 400)
        self.assertEqual(self.call("POST", "/v1/ideas/review", {})[0], 400)
        self.assertEqual(self.call("POST", "/v1/ideas/review", [1])[0], 400)

    def test_assist_route(self):
        code, body, _ = self.call("POST", "/v1/idea/%s/assist" % self.cid, {"kind": "next"})
        self.assertEqual((code, body["text"]), (200, "Next step: Ask two suppliers for a quote"))
        self.assertEqual(self.call("POST", "/v1/idea/%s/assist" % self.cid, {"kind": "zzz"})[0], 400)
        self.assertEqual(self.call("POST", "/v1/idea/nonexistent-id/assist", {"kind": "next"})[0], 404)
        self.assertEqual(self.call("POST", "/v1/idea/%s/assist" % self.cid, {"kind": "title"})[2].count(SECRET.encode()), 0)

    def test_state_transitions_park_undo_done_drop_and_promote_record(self):
        sp = "/v1/idea/%s/state" % self.cid
        code, body, _ = self.call("POST", sp, {"state": "parked", "until": "2027-03-01"})
        self.assertEqual((code, body["state"], body["parked_until"]), (200, "parked", "2027-03-01"))
        self.assertEqual(self.call("POST", sp, {"state": "triaged"})[1]["state"], "triaged")      # Undo = back to the old state
        e = self.ent(self.cid)
        self.assertNotIn("parked_until", e)
        self.assertEqual([h.get("to") for h in e["history"] if h["event"] == "state"], ["parked", "triaged"])
        code, body, _ = self.call("POST", sp, {"state": "parked", "when": "after the India trip"})
        self.assertEqual(body["wake_condition"], "after the India trip")
        self.assertEqual(self.call("POST", sp, {"state": "promoted", "promoted_to": "done"})[1]["state"], "promoted")   # Done
        self.assertEqual(self.ent(self.cid)["promoted_to"], "done")
        self.assertEqual(self.call("POST", sp, {"state": "triaged"})[1]["state"], "triaged")      # Undo of Done
        self.assertNotIn("promoted_to", self.ent(self.cid))                                        # the 'done' mark goes with it
        self.call("POST", sp, {"state": "promoted", "promoted_to": "Open Loops row"})
        self.call("POST", sp, {"state": "triaged"})
        self.assertEqual(self.ent(self.cid)["promoted_to"], "Open Loops row")                      # a real promotion record stays
        self.assertEqual(self.call("POST", sp, {"state": "dropped"})[1]["state"], "dropped")
        self.assertEqual(self.call("POST", sp, {"state": "bogus"})[0], 400)
        self.assertEqual(self.call("POST", sp, {"state": "parked", "until": "2027-13-45"})[0], 400)

    def test_promote_route_preview_then_confirm_and_no_leak(self):
        pp = "/v1/idea/%s/promote" % self.cid
        code, body, raw = self.call("POST", pp, {"kind": "bot", "bot": "Desi"})
        self.assertEqual((code, body["created"]), (200, False))
        self.assertTrue(body["preview"].startswith("- [ ] Q Idea from keyboard"))
        self.assertEqual(open(self.queues["Desi"], "rb").read(), b"%% Bot Task Queue. %%\n\n- [ ] Q Existing task for Desi\n")
        self.assertEqual(self.call("POST", pp, {"kind": "bot", "bot": "../Desi", "confirm": True})[0], 400)
        self.assertEqual(self.call("POST", pp, {"kind": "bot", "bot": "Desi", "confirm": "true"})[1]["created"], False)
        code, body, raw = self.call("POST", pp, {"kind": "bot", "bot": "Desi", "confirm": True})
        self.assertEqual((code, body["created"], body["promoted_to"]), (200, True, "Desi queue task"))
        self.assertNotIn(SECRET.encode(), raw)
        self.assertEqual(self.call("POST", pp, {"kind": "loop", "confirm": True})[0], 400)      # already promoted

    def test_server_prints_no_titles_ids_or_paths(self):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            self.call("GET", "/v1/ideas?q=lavender")
            self.call("POST", "/v1/ideas/review", {"topic": "Packaging"})
            self.call("POST", "/v1/idea/%s/assist" % self.cid, {"kind": "next"})
            self.call("POST", "/v1/idea/%s/promote" % self.cid, {"kind": "loop"})
            self.call("POST", "/v1/idea/%s/promote" % self.cid, {"kind": "loop", "confirm": True})
        out = buf.getvalue()
        for secret in ("Lavender", "TESTONLY", self.cid, "Packaging", SECRET, "_New Notes"):
            self.assertNotIn(secret, out)


if __name__ == "__main__":
    unittest.main(verbosity=1)
