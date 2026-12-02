"""Tests for Idea System Phase 8 (api/ideas/chains.py): chains + gaps, cross-thread links, strength, thread -> project.
Run: cd api && /usr/bin/python3 test_ideas_phase8.py     (stdlib only; throwaway vault + throwaway Agent Log, fake model; never the real vaults)"""
import json, os, re, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_ideas_phase6 as P6
from test_ideas_phase6 import NOW, sha
from ideas import store as S, views as V, cli as C, threads as TH, chains as CH


class Fake8(P6.Fake):
    """Adds the chain and link prompts to the phase-6 fake. Chain: steps by role; always CLAIMS note 1 for 'channel' (the code must
    downgrade that to weak), always has an empty 'test' step. Links: threads that both have a supplier note share a resource."""
    def __init__(self, fail=False):
        super().__init__(fail)
        self.chains, self.links = 0, 0

    def __call__(self, body):
        sysm, user = body["messages"][0]["content"], body["messages"][1]["content"]
        if sysm.startswith("You turn ONE group"):
            self.chains += 1
            if self.fail:
                raise RuntimeError("model offline")
            notes = [(int(m.group(1)), m.group(2)) for m in re.finditer(r"(?m)^(\d+)\. \[(\w+)\] ", user)]
            pick = lambda *roles: [n for n, r in notes if r in roles]
            steps = [{"title": "Define the lavender line", "stage": "idea", "notes": pick("main", "variation"), "why": "the core notes"},
                     {"title": "Check burn time", "stage": "research", "notes": pick("research"), "why": "research notes exist"},
                     {"title": "Pick a wax supplier", "stage": "supplier", "notes": pick("supplier"), "why": "supplier list"},
                     {"title": "Pick a sales channel", "stage": "channel", "notes": [1], "why": "claimed without evidence"},
                     {"title": "Sell ten candles to friends", "stage": "test", "notes": [], "why": "nothing planned yet"}]
            return json.dumps({"steps": steps})
        if sysm.startswith("You compare idea THREADS"):
            self.links += 1
            if self.fail:
                raise RuntimeError("model offline")
            anchor = re.search(r"<anchor>\n(.*?)\n</anchor>", user, re.S).group(1)
            res = []
            for m in re.finditer(r"(?m)^(\d+)\. (.*)$", user):
                both = "(supplier)" in anchor and "(supplier)" in m.group(2)
                res.append({"n": int(m.group(1)), "type": "shares-resource" if both else "none", "from": "anchor",
                            "reason": "both need a wholesale supplier note" if both else "", "strength": 2 if both else 0})
            return json.dumps({"links": res})
        return super().__call__(body)


class Base8(P6.Base):
    def setUp(self):
        super().setUp()
        self.al = os.environ["KB_AGENTLOG"]
        self.fake = Fake8()
        self.pilot()

    def pilot(self):
        self.run_pilot(self.fake)
        r = S.read()
        self.tid = {k: TH.thread_of(r, self.ids[k])["id"] for k in ("c1", "t1", "k1", "d1")}
        CH.build_all(self.fake, now=NOW)

    def thread(self, k):
        return TH.find_thread(S.read(), self.tid[k])

    def agentlog_hashes(self):
        out = {}
        for dp, dn, fn in os.walk(self.al):
            for f in fn:
                out[os.path.relpath(os.path.join(dp, f), self.al)] = sha(open(os.path.join(dp, f), "rb").read())
        return out

    def cli(self, *argv, llm=None):
        lines = []
        rc = C.main(["threads"] + list(argv), now=NOW, llm=llm or self.fake, out=lines.append)
        return rc, "\n".join(lines)


class TestChain(Base8):
    def test_order_and_status_from_roles(self):
        d = CH.derive(S.read(), self.thread("c1"))
        stages = [s["stage"] for s in d["steps"]]
        self.assertEqual(stages, sorted(stages, key=CH.STAGES.index), "steps follow the fixed product -> test order")
        by = {s["stage"]: s for s in d["steps"]}
        self.assertEqual(by["idea"]["status"], "backed")
        self.assertEqual(by["research"]["status"], "backed")
        self.assertEqual(by["supplier"]["status"], "backed")     # c2 is the supplier note
        self.assertEqual(by["test"]["status"], "missing")
        self.assertEqual(by["channel"]["status"], "weak", "the model claimed a note for 'channel'; code checks the text and downgrades")
        self.assertEqual((d["backed"], d["weak"], d["missing"], d["total"]), (3, 1, 1, 5))

    def test_gaps_name_the_missing_pieces(self):
        g = CH.derive(S.read(), self.thread("k1"))["gaps"]
        self.assertTrue(any("no supplier note" in x for x in g), g)      # the kpop group has no supplier note
        self.assertTrue(any("no first test" in x for x in g), g)
        self.assertTrue(any("loosely covered" in x for x in g), g)
        self.assertFalse(any("no supplier note" in x for x in CH.derive(S.read(), self.thread("c1"))["gaps"]))

    def test_stored_in_registry_and_rendered(self):
        t = self.thread("c1")
        self.assertEqual(t["chain"]["progress"], {"backed": 3, "weak": 1, "missing": 1, "total": 5})
        self.assertEqual(t["chain"]["source"], "model")
        txt = open(os.path.join(TH.threads_dir(), TH.thread_fname(S.read(), t) + ".md"), encoding="utf-8").read()
        for needle in ("## 🚀 The Path (do these in order)", "## 🌑 Dark spots (what we still need)", "## 🔗 Starlines to other constellations", "☀️ Brightness:", "Sell ten candles to friends", "(nothing written yet)", "✅", "⭕", "🟡"):
            self.assertIn(needle, txt)

    def test_fallback_without_model_is_deterministic(self):
        S.mutate(lambda r: [t.pop("chain", None) for t in TH.tlist(r)])
        CH.build_all(None, use_model=False, now=NOW)
        a = json.dumps([t["chain"] for t in TH.tlist(S.read())], sort_keys=True)
        S.mutate(lambda r: [t.pop("chain", None) for t in TH.tlist(r)])
        CH.build_all(None, use_model=False, now=NOW)
        self.assertEqual(a, json.dumps([t["chain"] for t in TH.tlist(S.read())], sort_keys=True))
        self.assertTrue(all(t["chain"]["source"] == "fallback" for t in TH.tlist(S.read())))
        by = {s["stage"]: s for s in CH.derive(S.read(), self.thread("c1"))["steps"]}
        self.assertEqual(by["supplier"]["status"], "backed")

    def test_model_failure_falls_back_not_crash(self):
        S.mutate(lambda r: [t.pop("chain", None) for t in TH.tlist(r)])
        r = CH.build_all(Fake8(fail=True), now=NOW)
        self.assertEqual(r["model"], 0)
        self.assertEqual(r["fallback"], 4)

    def test_parse_chain_is_strict(self):
        ok = CH.parse_chain(json.dumps({"steps": [{"title": "a", "stage": "idea", "notes": [1], "why": ""}] * 3}), 2)
        self.assertEqual(len(ok), 3)
        for bad in ("nope", '{"steps":[]}', json.dumps({"steps": [{"title": "a", "stage": "magic", "notes": [], "why": ""}] * 3}),
                    json.dumps({"steps": [{"title": "a", "stage": "idea", "notes": [9], "why": ""}] * 3}),
                    json.dumps({"steps": [{"title": "a", "stage": "idea", "notes": "1", "why": ""}] * 3})):
            with self.assertRaises(CH.ChainError, msg=bad):
                CH.parse_chain(bad, 2)

    def test_prompt_is_data_only_no_tools(self):
        reg = S.read()
        t = self.thread("c1")
        body = CH.build_chain_body("m", t, [(m, e) for m in t["members"] for e in reg["ideas"] if e["client_id"] == m["id"]])
        self.assertNotIn("tools", body)
        self.assertIn("DATA", body["messages"][0]["content"])

    def test_amit_edits_lock_the_chain(self):
        t = self.thread("c1")
        ids = [s["id"] for s in t["chain"]["steps"]]
        with self.assertRaises(CH.ChainError):
            CH.reorder(t["id"], ids[:-1], NOW)                        # must name every step
        CH.reorder(t["id"], list(reversed(ids)), NOW)
        self.assertEqual([s["id"] for s in self.thread("c1")["chain"]["steps"]], list(reversed(ids)))
        sid = CH.add_step(t["id"], "Ask Dhev to taste-test", after=ids[0], notes=[self.ids["c1"]], now=NOW)
        CH.rename_step(t["id"], sid, "Ask a friend to try one", NOW)
        CH.drop_step(t["id"], ids[1], NOW)
        t = self.thread("c1")
        titles = [s["title"] for s in t["chain"]["steps"]]
        self.assertIn("Ask a friend to try one", titles)
        self.assertNotIn(ids[1], [s["id"] for s in t["chain"]["steps"]])
        self.assertTrue(t["chain"]["locked"])
        self.assertEqual(len(t["chain"]["dropped"]), 1, "a dropped step is recorded, never silently gone")
        before = json.dumps(t["chain"]["steps"], sort_keys=True)
        r = CH.build_all(self.fake, now=NOW)                          # an edited chain is never re-built silently
        self.assertNotIn(t["id"], r["built"])
        self.assertEqual(json.dumps(self.thread("c1")["chain"]["steps"], sort_keys=True), before)
        d = CH.derive(S.read(), t)
        self.assertEqual([s for s in d["steps"] if s["id"] == sid][0]["status"], "backed", "Amit's own backing note counts")
        with self.assertRaises(CH.ChainError):
            CH.add_step(t["id"], "x", notes=[self.ids["k1"]], now=NOW)    # a note from another thread cannot back a step

    def test_stale_chain_is_flagged_and_rebuilt_when_members_change(self):
        t = self.thread("t1")
        TH.move(self.ids["t3"], self.tid["c1"], NOW)                  # a member leaves, so the member set changed
        self.assertTrue(CH.derive(S.read(), self.thread("c1"))["stale"])
        self.assertIn(self.tid["c1"], CH.build_all(self.fake, now=NOW)["built"])
        self.assertFalse(CH.derive(S.read(), self.thread("c1"))["stale"])


class TestLinks(Base8):
    def test_reason_type_strength_stored_and_none_is_honest(self):
        r = CH.find_links(self.fake, now=NOW)
        self.assertEqual(r["found"], 1)
        reg = S.read()
        k = TH.pkey(self.tid["c1"], self.tid["t1"])
        rec = CH.tlinks(reg)[k]
        self.assertEqual((rec["type"], rec["by"], rec["strength"]), ("shares-resource", "ai", 2))
        self.assertIn("wholesale supplier", rec["reason"])
        nones = [v for v in CH.tlinks(reg).values() if v["type"] == "none"]
        self.assertEqual(len(nones) + 1, 6, "all 6 thread pairs were checked; 5 honestly have no clear link")
        txt = open(os.path.join(TH.threads_dir(), TH.thread_fname(reg, self.thread("c1")) + ".md"), encoding="utf-8").read()
        self.assertIn("**same supplier or tool**", txt)
        self.assertIn("Both need a wholesale supplier note.", txt)
        txt_k = open(os.path.join(TH.threads_dir(), TH.thread_fname(reg, self.thread("k1")) + ".md"), encoding="utf-8").read()
        self.assertIn("None yet.", txt_k)
        self.assertIn("It found no clear link.", txt_k)

    def test_cached_pairs_are_not_asked_again(self):
        CH.find_links(self.fake, now=NOW)
        n = self.fake.links
        r = CH.find_links(self.fake, now=NOW)
        self.assertEqual(self.fake.links, n)
        self.assertEqual(r["asked"], 0)

    def test_invented_reason_is_dropped(self):
        class Liar(Fake8):
            def __call__(self, body):
                if body["messages"][0]["content"].startswith("You compare idea THREADS"):
                    n = len(re.findall(r"(?m)^\d+\. ", body["messages"][1]["content"]))
                    return json.dumps({"links": [{"n": i, "type": "same-audience", "from": "anchor", "reason": "zzzqqq xxxwww", "strength": 3} for i in range(1, n + 1)]})
                return super().__call__(body)
        r = CH.find_links(Liar(), now=NOW)
        self.assertEqual(r["found"], 0, "a reason that uses no word from either thread is not trusted")

    def test_vault_wide_theme_is_not_a_specific_reason(self):
        """'gift' is in 3 threads' notes, i.e. a theme, not a named shared thing: a link whose only shared word is a theme is dropped."""
        def theme_reg():
            reg = S.read()
            for e in reg["ideas"]:
                if e["client_id"] in (self.ids["c1"], self.ids["t1"]):
                    e["summary"] += " zebra"
            return reg
        reg = theme_reg()
        a, b = TH.find_thread(reg, self.tid["c1"]), TH.find_thread(reg, self.tid["t1"])
        self.assertTrue(CH._grounded(reg, a, b, "both sell through a zebra theme"))          # rare shared word: accepted
        for e in reg["ideas"]:
            e["summary"] += " zebra"                                                           # now it is everywhere: a theme
        self.assertFalse(CH._grounded(reg, a, b, "both sell through a zebra theme"))
        self.assertFalse(CH._grounded(reg, a, b, "both are business ideas"))

    def test_parse_links_is_strict(self):
        ok = CH.parse_links('{"links":[{"n":1,"type":"depends-on","from":"candidate","reason":"needs it first","strength":3}]}', 1)
        self.assertEqual(ok[1]["from"], "candidate")
        for bad in ("x", '{"links":[{"n":1,"type":"friends","reason":"a","strength":2}]}', '{"links":[{"n":1,"type":"depends-on","reason":"","strength":2}]}',
                    '{"links":[{"n":1,"type":"depends-on","reason":"a","strength":9}]}', '{"links":[{"n":5,"type":"none"}]}'):
            with self.assertRaises(CH.ChainError, msg=bad):
                CH.parse_links(bad, 1)

    def test_manual_link_unlink_only_between_existing_threads(self):
        CH.set_link(self.tid["c1"], self.tid["k1"], "same launch month", "depends-on", now=NOW)
        rec = CH.tlinks(S.read())[TH.pkey(self.tid["c1"], self.tid["k1"])]
        self.assertEqual((rec["by"], rec["reason"], rec["type"]), ("amit", "same launch month", "depends-on"))
        with self.assertRaises(TH.ThreadError):
            CH.set_link(self.tid["c1"], "th-doesnotexist", "x", now=NOW)
        with self.assertRaises(CH.ChainError):
            CH.set_link(self.tid["c1"], self.tid["c1"], "x", now=NOW)
        with self.assertRaises(CH.ChainError):
            CH.set_link(self.tid["c1"], self.tid["k1"], "x", "best-friends", now=NOW)
        TH.reject(self.tid["d1"], NOW)
        with self.assertRaises(CH.ChainError):
            CH.set_link(self.tid["c1"], self.tid["d1"], "x", now=NOW)      # a rejected thread is not live
        CH.unlink(self.tid["c1"], self.tid["k1"], NOW)
        rec = CH.tlinks(S.read())[TH.pkey(self.tid["c1"], self.tid["k1"])]
        self.assertTrue(rec["removed"], "unlink keeps the record")
        CH.find_links(self.fake, now=NOW, force=True)
        self.assertTrue(CH.tlinks(S.read())[TH.pkey(self.tid["c1"], self.tid["k1"])].get("removed"), "never proposed again")
        with self.assertRaises(CH.ChainError):
            CH.unlink(self.tid["c1"], self.tid["k1"], NOW)


class TestStrength(Base8):
    def test_formula_is_deterministic_and_exact(self):
        reg = S.read()
        t = self.thread("c1")
        s1, s2 = CH.strength(reg, t), CH.strength(S.read(), self.thread("c1"))
        self.assertEqual(s1, s2)
        d = CH.derive(reg, t)
        N, B = min(len(t["members"]), 5) / 5, min(1.0, TH.best_score(reg, t) / 15)
        C = (d["backed"] + 0.5 * d["weak"]) / d["total"]
        F = float(t["confidence"])
        self.assertEqual(s1["score"], int(round(100 * (0.2 * N + 0.2 * B + 0.4 * C + 0.2 * F))))
        self.assertIn(s1["word"], ("strong", "building", "thin"))

    def test_no_chain_counts_zero_and_more_backing_is_stronger(self):
        t = self.thread("c1")
        full = CH.strength(S.read(), t)["score"]
        S.mutate(lambda r: TH.find_thread(r, t["id"]).pop("chain"))
        none = CH.strength(S.read(), self.thread("c1"))
        self.assertFalse(none["has_chain"])
        self.assertEqual(none["chain"], 0.0)
        self.assertLess(none["score"], full)

    def test_formula_visible_in_notes_and_index_sorted(self):
        reg = S.read()
        idx = open(os.path.join(TH.threads_dir(), "Threads.md"), encoding="utf-8").read()
        self.assertIn("Brightness is worked out from 4 things", idx)
        self.assertIn("20 to 39 = 2", idx)
        order = sorted(TH.live_threads(reg), key=lambda t: (-CH.strength(reg, t)["score"], -TH.best_score(reg, t), t["name"]))
        pos = [idx.index("### ✨ [%s]" % t["name"]) for t in order]
        self.assertEqual(pos, sorted(pos), "sorted by brightness, brightest first")
        note = open(os.path.join(TH.threads_dir(), TH.thread_fname(reg, self.thread("c1")) + ".md"), encoding="utf-8").read()
        self.assertIn("☀️ Brightness: ★", note)
        self.assertIn("It is only a guide. You decide.", note)
        self.assertIn("strength score", note)

    def test_dashboard_shows_confirmed_thread_progress_and_gaps(self):
        t = self.thread("c1")
        TH.confirm(t["id"], NOW)
        dash = open(S.dashboard_path(), encoding="utf-8").read()
        i = dash.index("- ✨ [%s]" % t["name"], dash.index("## ✨ Constellations"))
        block = dash[i:i + 400].split("\n- ")[0]
        self.assertIn("✅ Yes", block)
        self.assertIn("★", block)
        self.assertIn("3 of 5 steps ready", block)


class TestProject(Base8):
    def test_propose_writes_only_the_draft(self):
        vault, al = self.vault_hashes(), self.agentlog_hashes()
        r = CH.propose_project(self.tid["c1"], NOW)
        self.assertTrue(r["path"].endswith(os.path.join("Idea Threads", "_Drafts", TH.safe_name(self.thread("c1")["name"]) + ".project-draft.md")))
        self.assertTrue(os.path.isfile(r["path"]))
        self.assertEqual(self.vault_hashes(), vault, "no note outside _Notes System changed")
        self.assertEqual(self.agentlog_hashes(), al, "the Agent Log is untouched")
        txt = open(r["path"], encoding="utf-8").read()
        for needle in ("# 🛰️ Mission:", "## 🎯 Goal", "## 🚀 The Path (as tasks)", "- [ ] 1.", "## 🌑 Dark spots (learn these first)", "Find out:", "## 👉 First small test", "[[Lavender candle line]]", "obsidian://open?vault=MainSync"):
            self.assertIn(needle, txt)

    def test_dry_run_writes_nothing(self):
        r = CH.propose_project(self.tid["t1"], NOW, dry_run=True)
        self.assertFalse(os.path.exists(r["path"]))
        self.assertIn("## 🎯 Goal", r["text"])

    def test_make_project_refuses_without_flag_and_for_unconfirmed(self):
        al = self.agentlog_hashes()
        with self.assertRaises(CH.ChainError) as cm:
            CH.make_project(self.tid["c1"], False, now=NOW)
        self.assertIn("--confirmed-by-amit", str(cm.exception))
        with self.assertRaises(CH.ChainError) as cm:
            CH.make_project(self.tid["c1"], True, now=NOW)            # proposed, not confirmed
        self.assertIn("confirm", str(cm.exception))
        rc, out = self.cli("make-project", self.tid["c1"])
        self.assertNotEqual(rc, 0)
        self.assertEqual(self.agentlog_hashes(), al)
        self.assertNotIn("project", self.thread("c1"))

    def test_throwaway_vault_write_proof_and_idempotent(self):
        t = self.thread("c1")
        TH.confirm(t["id"], NOW)
        al0 = self.agentlog_hashes()
        loops0 = open(os.path.join(self.al, "Open Loops.md"), "rb").read()
        CH.propose_project(t["id"], NOW)
        r = CH.make_project(t["id"], True, now=NOW)
        self.assertFalse(r["noop"])
        name = TH.safe_name(t["name"])
        page = os.path.join(self.al, "Projects", name + ".md")
        self.assertTrue(os.path.isfile(page))
        txt = open(page, encoding="utf-8").read()
        self.assertIn("type: project", txt)
        self.assertIn("thread_id: %s" % t["id"], txt)
        self.assertNotIn("DRAFT", txt)
        rows = open(os.path.join(self.al, "Projects", "_Projects.md"), encoding="utf-8").read()
        self.assertEqual(rows.count("[[Projects/%s]]" % name), 1, "exactly one _Projects.md row")
        self.assertEqual(open(os.path.join(self.al, "Open Loops.md"), "rb").read(), loops0, "Open Loops untouched without --open-loop")
        arch = os.path.join(TH.threads_dir(), "_Drafts", "Archive")
        self.assertTrue(os.listdir(arch), "the draft is archived, not deleted")
        # second run: no-op, nothing changes
        after = self.agentlog_hashes()
        r2 = CH.make_project(t["id"], True, open_loop=True, now=NOW)
        self.assertTrue(r2["noop"])
        self.assertEqual(self.agentlog_hashes(), after)
        # only the new page + the appended _Projects.md row changed in the Agent Log
        changed = {k for k in after if al0.get(k) != after[k]}
        self.assertEqual(changed, {"Projects/%s.md" % name, "Projects/_Projects.md"})
        # _Projects.md is the old text plus ONE appended row
        old = "# Projects\n| Project | Status | Last touch | Next thing | Page |\n| :--- | :--- | :--- | :--- | :--- |\n"
        self.assertTrue(rows.startswith(old))
        self.assertEqual(len(rows[len(old):].strip().splitlines()), 1)
        self.assertEqual(self.thread("c1")["project"]["page"], "Projects/%s.md" % name)

    def test_open_loop_line_only_when_asked(self):
        t = self.thread("t1")
        TH.confirm(t["id"], NOW)
        CH.make_project(t["id"], True, open_loop=True, now=NOW)
        loops = open(os.path.join(self.al, "Open Loops.md"), encoding="utf-8").read()
        self.assertEqual(loops.count("Constellation:"), 1)
        self.assertIn("[[Projects/%s]]" % TH.safe_name(t["name"]), loops)

    def test_never_overwrites_a_foreign_page(self):
        t = self.thread("k1")
        TH.confirm(t["id"], NOW)
        page = os.path.join(self.al, "Projects", TH.safe_name(t["name"]) + ".md")
        open(page, "w").write("Amit's own page\n")
        with self.assertRaises(CH.ChainError):
            CH.make_project(t["id"], True, now=NOW)
        self.assertEqual(open(page).read(), "Amit's own page\n")
        self.assertNotIn("project", self.thread("k1"))

    def test_dry_run_make_project_writes_nothing(self):
        t = self.thread("c1")
        TH.confirm(t["id"], NOW)
        al = self.agentlog_hashes()
        r = CH.make_project(t["id"], True, now=NOW, dry_run=True)
        self.assertFalse(r["noop"])
        self.assertEqual(self.agentlog_hashes(), al)
        self.assertNotIn("project", self.thread("c1"))


class TestInvariants(Base8):
    def test_index_only_checksums_and_switches(self):
        before = self.vault_hashes()
        CH.build_all(self.fake, now=NOW, force=True)
        CH.find_links(self.fake, now=NOW, force=True)
        CH.propose_project(self.tid["c1"], NOW)
        self.cli("strength")
        self.cli("refresh")
        self.assertEqual(self.vault_hashes(), before, "every note outside _Notes System is byte-identical")
        r = S.read()
        self.assertFalse(TH.tmeta(r)["run_all"], "run_all stays off")
        self.assertTrue(all(t["status"] == "proposed" for t in TH.tlist(r)), "Phase 8 never confirms, renames, splits or rejects")
        names = {t["name"] for t in TH.tlist(r)}
        self.assertTrue(all(n.startswith("Thread about") for n in names))

    def test_idempotent_regeneration(self):
        CH.find_links(self.fake, now=NOW)
        d = TH.threads_dir()
        snap = {f: open(os.path.join(d, f), "rb").read() for f in os.listdir(d) if os.path.isfile(os.path.join(d, f))}
        TH.write_outputs(S.read(), NOW)
        snap2 = {f: open(os.path.join(d, f), "rb").read() for f in os.listdir(d) if os.path.isfile(os.path.join(d, f))}
        self.assertEqual(snap, snap2)


class TestCanvas(Base8):
    def canvas(self):
        return json.load(open(os.path.join(TH.threads_dir(), "Threads.canvas"), encoding="utf-8"))

    def test_valid_unique_ids_edges_reference_nodes_sane_groups(self):
        CH.find_links(self.fake, now=NOW)
        doc = self.canvas()
        self.assertEqual(TH.validate_canvas(doc), [])
        ids = [n["id"] for n in doc["nodes"]]
        self.assertEqual(len(ids), len(set(ids)))
        eids = [e["id"] for e in doc["edges"]]
        self.assertEqual(len(eids), len(set(eids)))
        self.assertFalse(set(ids) & set(eids))
        for e in doc["edges"]:
            self.assertIn(e["fromNode"], ids)
            self.assertIn(e["toNode"], ids)
        groups = [n for n in doc["nodes"] if n["type"] == "group"]
        self.assertEqual(len(groups), 4)
        for g in groups:
            self.assertTrue(200 <= g["width"] <= 8000 and 100 <= g["height"] <= 8000)
        self.assertEqual(TH.canvas_geometry(doc["nodes"]), [])

    def test_chain_flow_is_left_to_right_and_coloured_by_status(self):
        doc = self.canvas()
        by = {n["id"]: n for n in doc["nodes"]}
        flow = [e for e in doc["edges"] if e.get("label") == "next"]
        self.assertGreaterEqual(len(flow), 4 * 3)
        for e in flow:
            a, b = by[e["fromNode"]], by[e["toNode"]]
            self.assertLess(a["x"], b["x"])
            self.assertEqual(a["y"], b["y"])
            self.assertEqual((e["fromSide"], e["toSide"]), ("right", "left"))
        text = " ".join(n["text"] for n in doc["nodes"] if n["type"] == "text")
        self.assertTrue("✅" in text and "⭕" in text, "a backed and a missing step both show their emoji")
        groups = [n for n in doc["nodes"] if n["type"] == "group"]
        self.assertEqual(len({g["color"] for g in groups}), 4, "one colour per constellation")
        for g in groups:      # every node inside the group has the group's colour
            inside = [n for n in doc["nodes"] if n["type"] != "group" and g["x"] <= n["x"] <= g["x"] + g["width"] and g["y"] <= n["y"] <= g["y"] + g["height"]]
            self.assertTrue(inside and all(n.get("color") == g["color"] for n in inside))
            self.assertIn("✨", g["label"])
            self.assertRegex(g["label"], r"[★☆]{5}")

    def test_cross_thread_link_is_a_labelled_edge_between_groups(self):
        CH.find_links(self.fake, now=NOW)
        doc = self.canvas()
        groups = {n["id"] for n in doc["nodes"] if n["type"] == "group"}
        link = [e for e in doc["edges"] if e["fromNode"] in groups and e["toNode"] in groups]
        self.assertEqual(len(link), 1)
        self.assertIn("same supplier or tool", link[0]["label"])
        self.assertIn("wholesale supplier", link[0]["label"])
        self.assertEqual(TH.validate_canvas(doc), [])

    def test_no_link_no_group_edge(self):
        doc = self.canvas()
        groups = {n["id"] for n in doc["nodes"] if n["type"] == "group"}
        self.assertEqual([e for e in doc["edges"] if e["fromNode"] in groups and e["toNode"] in groups], [])


class TestCli(Base8):
    def test_chain_commands_and_usage(self):
        tid = self.tid["c1"]
        rc, out = self.cli("chain", tid, "show")
        self.assertEqual(rc, 0)
        self.assertIn("3 of 5 steps backed", out)
        sid = re.findall(r"\[(s\d+)\]", out)
        rc, out = self.cli("chain", tid, "rename-step", sid[0], "Define", "the", "candle", "line")
        self.assertIn("Define the candle line", out)
        rc, out = self.cli("chain", tid, "reorder", *reversed(sid))
        self.assertIn("1. [%s]" % sid[-1], out)
        rc, out = self.cli("chain", tid, "drop-step", sid[1])
        self.assertIn("of 4 steps", out)
        rc, out = self.cli("chain", tid, "add-step", "Photograph", "samples", "--after", sid[2])
        self.assertIn("Photograph samples", out)
        rc, out = self.cli("links", "find")
        self.assertIn("shares-resource", out)
        rc, out = self.cli("link", self.tid["c1"], self.tid["k1"], "--reason", "same audience of gift buyers", "--type", "same-audience")
        self.assertIn("same-audience", out)
        rc, out = self.cli("links")
        self.assertIn("same audience of gift buyers", out)
        rc, out = self.cli("unlink", self.tid["c1"], self.tid["k1"])
        self.assertEqual(rc, 0)
        rc, out = self.cli("strength")
        self.assertIn("formula:", out)
        rc, out = self.cli("propose-project", tid, "--dry-run")
        self.assertIn("DRY RUN", out)
        rc, out = self.cli("make-project", tid, "--confirmed-by-amit")
        self.assertNotEqual(rc, 0)        # not confirmed yet: refused


if __name__ == "__main__":
    unittest.main(verbosity=1)
