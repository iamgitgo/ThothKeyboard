"""Tests for Idea System Phase 10: run-all (the other notes, pilot pictures frozen), plain-wording fixes, chain backing, brightness spread, galaxies.
Run: cd api && /usr/bin/python3 test_ideas_phase10.py     (stdlib only; throwaway vault, fake model; never the real vaults)

Regression tests for the four wording fixes Hermes found (4a-4d):
 a. an app word (star, constellation, galaxy ...) never leaks into text that came from a note ('influencer' became 'stars')
 b. a Path step's Why keeps the step's meaning, or is not shown when it adds nothing
 c. a step is only backed by a note whose role/type fits the step's stage (a sourcing note is no market test)
 d. star brightness is spread by quantile bands, not bunched at 4 stars
"""
import copy, json, os, re, sys, time, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_ideas_phase6 as P6
import test_ideas_phase8 as P8
import test_ideas_phase9 as P9
from test_ideas_phase6 import NOW, sha
from ideas import store as S, views as V, cli as C, threads as TH, chains as CH, plain as P, galaxy as GX, triage as T


# ----------------------------------------------------------------------------- 4a: the vocabulary guard
class TestVocabularyGuard(unittest.TestCase):
    SRC = "Specific application of AI and influencer strategy for beauty."

    def test_the_real_slip_is_refused(self):
        self.assertTrue(P.leaks_vocab("Use AI and stars to sell beauty items.", self.SRC))
        self.assertFalse(P.valid_plain("Use AI and stars to sell beauty items.", "how", self.SRC))
        self.assertTrue(P.valid_plain("Use AI and creators to sell beauty items.", "how", self.SRC))

    def test_every_app_word_is_guarded(self):
        for w in ("star", "stars", "Constellation", "galaxy", "galaxies", "starline", "Brightness"):
            self.assertTrue(P.leaks_vocab("A plan with the %s." % w, "A plan with nothing special."), w)

    def test_a_word_the_note_itself_uses_is_allowed(self):
        self.assertFalse(P.leaks_vocab("Sign a K-pop star.", "Contract for a K-pop star in Mexico."))
        self.assertTrue(P.leaks_vocab("Sign stars.", "Contract for a K-pop star in Mexico."), "'stars' is not 'star': only the exact word is allowed")

    def test_rules_fallback_says_creator_not_star(self):
        out = P.simplify(self.SRC, 12)
        self.assertIn("creator", out.lower())
        self.assertNotRegex(out.lower(), r"\bstars?\b")

    def test_a_leaking_answer_from_the_model_falls_back_to_rules(self):
        batch = [{"loc": ("member", "t", "m"), "field": "how", "kind": "how", "text": self.SRC, "src": P._src_hash(self.SRC)}]
        bad = lambda body: json.dumps({"items": [{"id": "a0", "plain": "Use AI and stars to sell beauty items."}]})
        (item, text, by), = P.rewrite_batch(batch, bad)
        self.assertEqual(by, "rules")
        self.assertNotRegex(text.lower(), r"\bstars?\b")

    def test_a_stored_leak_is_never_shown_and_is_made_again(self):
        rec = {"how": self.SRC, "plain_how": "Use AI and stars to sell beauty items.", "plain_meta": {"how": {"src": P._src_hash(self.SRC), "by": "model", "v": P.PLAIN_V}}}
        self.assertNotRegex(P.get(rec, "how", "how").lower(), r"\bstars?\b")
        reg = {"threads": [], "ideas": []}
        self.assertFalse(P.is_current(rec, "how"))

    def test_prompt_names_the_forbidden_words(self):
        for w in ("star", "constellation", "galaxy", "starline", "brightness"):
            self.assertIn(w, P.PLAIN_SYSTEM)


class Base10(P9.Base9):
    """Phase 8/9 fixture (4 pictures with chains) plus helpers."""
    def thread_text(self, k):
        return TH.render_thread(S.read(), self.thread(k))

    def set_steps(self, k, steps):
        def fn(reg):
            t = TH.find_thread(reg, self.tid[k])
            t["chain"]["steps"] = steps
            t["chain"]["locked"] = False
        S.mutate(fn)


# ----------------------------------------------------------------------------- 4b: Why lines
class TestWhyLines(Base10):
    def test_vague_why_is_not_useful(self):
        self.assertFalse(P.why_useful("It checks if it works well.", "Learn how to keep flowers safe."))
        self.assertFalse(P.why_useful("It makes it better.", "Plan how to make and sell."))
        self.assertFalse(P.why_useful("To keep flowers safe.", "Learn how to keep flowers safe."), "a repeat of the title adds nothing")
        self.assertFalse(P.why_useful("", "Anything"))
        self.assertFalse(P.why_useful("from the note roles (no model)", "Anything"))
        self.assertTrue(P.why_useful("Wet flowers can turn brown in resin.", "Learn how to keep flowers safe."))

    def test_why_must_keep_the_steps_meaning(self):
        src, title = "Validates feasibility and quality standards of dried flower preservation.", "Research preservation techniques"
        self.assertFalse(P.why_matches("Money plans keep taxes low.", src, title), "unrelated")
        self.assertTrue(P.why_matches("Checks that dried flowers keep their quality.", src, title))
        self.assertTrue(P.valid_plain("Checks that dried flowers keep their quality.", "why", src, title))
        # a child-level paraphrase shares no word with the original and must still be accepted (a word match cannot judge meaning)
        self.assertTrue(P.valid_plain("Find makers and save money on taxes.", "why", "Identify manufacturing partners and minimize duty costs.", "Plan how to ship parts"))

    def test_vague_why_line_is_dropped_from_the_note_not_shown_as_dash(self):
        t = self.thread("c1")
        s = t["chain"]["steps"][1]
        sid = s["id"]

        def fn(reg):
            st = next(x for x in TH.find_thread(reg, t["id"])["chain"]["steps"] if x["id"] == sid)
            st["title"], st["why"] = "Learn how to keep flowers safe", "Validates feasibility and quality standards."
            st["plain_title"], st["plain_why"] = "Learn how to keep flowers safe.", "It checks if it works well."
            st["plain_meta"] = {"title": {"src": P._src_hash(st["title"]), "by": "model", "v": P.PLAIN_V}, "why": {"src": P._src_hash(st["why"]), "by": "model", "v": P.PLAIN_V}}
        S.mutate(fn)
        txt = self.thread_text("c1")
        self.assertIn("Learn how to keep flowers safe.", txt)
        self.assertNotIn("It checks if it works well", txt)
        self.assertNotIn("Why: -", txt)
        d = GX.build(S.read(), NOW)
        steps = [x for c in d["constellations"] for x in c["chain"]["steps"] if x["title"] == "Learn how to keep flowers safe."]
        self.assertEqual([x["why"] for x in steps], [""])

    def test_a_good_why_is_still_shown(self):
        t = self.thread("c1")
        sid = t["chain"]["steps"][0]["id"]

        def fn(reg):
            st = next(x for x in TH.find_thread(reg, t["id"])["chain"]["steps"] if x["id"] == sid)
            st["title"], st["why"] = "Define the lavender candle", "Everything else depends on this scent."
            st["plain_title"], st["plain_why"] = "Pick the lavender candle.", "Every other step depends on this scent."
            st["plain_meta"] = {"title": {"src": P._src_hash(st["title"]), "by": "model", "v": P.PLAIN_V}, "why": {"src": P._src_hash(st["why"]), "by": "model", "v": P.PLAIN_V}}
        S.mutate(fn)
        self.assertIn("Why: Every other step depends on this scent.", self.thread_text("c1"))

    def test_the_step_is_sent_to_the_model_with_its_why(self):
        todo = [x for x in P.pending(S.read(), True, True) if x["kind"] == "why"]
        self.assertTrue(todo and all(x.get("ctx") for x in todo))
        for i, b in enumerate(todo[:2]):
            b["id"] = "a%d" % i
        body = P.build_plain_body("m", todo[:2])
        self.assertIn("[its step:", body["messages"][1]["content"])
        self.assertIn("vague line", P.PLAIN_SYSTEM)

    def test_old_plain_texts_are_made_again_once(self):
        P.run(self.pf, now=NOW)
        self.assertEqual(P.pending(S.read(), True), [])

        def old(reg):                       # texts made before this phase have no version stamp
            for loc, rec, field, kind in P._walk(reg):
                m = (rec.get("plain_meta") or {}).get(field)
                if m:
                    m.pop("v", None)
        S.mutate(old)
        self.assertTrue(P.pending(S.read(), True))
        P.run(self.pf, now=NOW)
        self.assertEqual(P.pending(S.read(), True), [], "and then it is quiet again (idempotent)")


# ----------------------------------------------------------------------------- 4c: chain step backing
class TestStepBacking(Base10):
    def test_stage_fit_rules(self):
        sup, ref, plan, res = {"type": "reference"}, {"type": "reference"}, {"type": "plan"}, {"type": "research"}
        self.assertFalse(CH.stage_fit("test", "supplier", {"type": "idea"}), "a supplier note is no market test")
        self.assertFalse(CH.stage_fit("channel", "supplier", {"type": "idea"}))
        self.assertFalse(CH.stage_fit("test", "variation", ref), "a plain reference is no test")
        self.assertTrue(CH.stage_fit("test", "main", {"type": "idea"}))
        self.assertTrue(CH.stage_fit("supplier", "supplier", sup))
        self.assertFalse(CH.stage_fit("supplier", "variation", {"type": "idea"}))
        self.assertTrue(CH.stage_fit("research", "variation", res))
        self.assertFalse(CH.stage_fit("research", "variation", {"type": "idea"}))
        self.assertTrue(CH.stage_fit("plan", "variation", plan))
        self.assertTrue(CH.stage_fit("idea", "main", {"type": "plan"}))

    def test_sample_is_no_test_word(self):
        self.assertIsNone(CH.TEST_RE.search("Ask the supplier for a sample batch"))
        self.assertTrue(CH.TEST_RE.search("Run a pilot with ten buyers"))

    def test_sourcing_note_cannot_back_a_selling_test(self):
        c2 = self.ids["c2"]                     # the supplier note of the candle picture
        S.mutate(lambda r: next(e for e in r["ideas"] if e["client_id"] == c2).update(summary="Wholesale wax suppliers. Order a sample batch for a pilot run."))
        self.set_steps("c1", [{"id": "s1", "title": "Try selling lavender candles to friends", "stage": "test", "why": "x", "by": "ai", "notes": [c2]}])
        d = CH.derive(S.read(), self.thread("c1"))
        s = d["steps"][0]
        self.assertEqual(s["status"], "missing")
        self.assertEqual(s["notes"], [], "an unfit note is not shown as backing")
        self.assertEqual(s["unfit"], [c2])
        self.assertTrue(any("no first test" in g for g in d["gaps"]))

    def test_fitting_note_still_backs_the_step(self):
        c1 = self.ids["c1"]
        S.mutate(lambda r: next(e for e in r["ideas"] if e["client_id"] == c1).update(summary="Run a pilot: sell lavender candles to ten friends."))
        self.set_steps("c1", [{"id": "s1", "title": "Try selling lavender candles to friends", "stage": "test", "why": "x", "by": "ai", "notes": [c1]}])
        s = CH.derive(S.read(), self.thread("c1"))["steps"][0]
        self.assertEqual((s["status"], s["notes"]), ("backed", [c1]))

    def test_fitting_role_but_other_topic_is_only_weak(self):
        c3 = self.ids["c3"]                     # research note about wax burn time
        self.set_steps("c1", [{"id": "s1", "title": "Study hiking boots", "stage": "research", "why": "x", "by": "ai", "notes": [c3]}])
        self.assertEqual(CH.derive(S.read(), self.thread("c1"))["steps"][0]["status"], "weak")

    def test_amit_own_steps_are_not_second_guessed(self):
        c2 = self.ids["c2"]
        self.set_steps("c1", [{"id": "s1", "title": "Whatever he wants", "stage": "test", "why": "added by you", "by": "amit", "notes": [c2]}])
        s = CH.derive(S.read(), self.thread("c1"))["steps"][0]
        self.assertEqual((s["status"], s["notes"]), ("backed", [c2]))

    def test_note_shows_no_star_for_an_unfit_note(self):
        c2 = self.ids["c2"]
        self.set_steps("c1", [{"id": "s1", "title": "Try selling lavender candles to friends", "stage": "test", "why": "x", "by": "ai", "notes": [c2]}])
        txt = self.thread_text("c1")
        self.assertIn("no star yet", txt)
        self.assertNotIn("Candle wax supplier list](", txt.split("## 🌑")[0])


# ----------------------------------------------------------------------------- 4d: brightness
def synthetic_stars():
    """75 stars shaped like the real vault: totals bunch at 9 to 11 (46 of 75)."""
    dist = {4: 1, 5: 1, 6: 2, 7: 7, 8: 8, 9: 20, 10: 14, 11: 12, 12: 8, 14: 1}
    stars, n = [], 0
    for total, cnt in sorted(dist.items()):
        for i in range(cnt):
            impact = min(5, max(1, total // 3 + (i % 3)))
            effort = 1 + (i % 4)
            fit = total - impact - (6 - effort)
            if not 1 <= fit <= 5:
                fit, impact = max(1, min(5, fit)), max(1, min(5, total - (6 - effort) - max(1, min(5, fit))))
            n += 1
            stars.append({"client_id": "s%03d" % n, "score": {"impact": impact, "effort": effort, "fit": fit, "total": total}})
    return stars


class TestBrightness(unittest.TestCase):
    def test_old_scale_bunched_46_of_75_at_four_stars(self):
        old = [P.stars_n(round(100 * min(e["score"]["total"], 15) / 15)) for e in synthetic_stars()]
        self.assertEqual(old.count(4), 46)

    def test_quantile_bands_spread_the_same_stars(self):
        stars = synthetic_stars()
        m = GX.brightness_map(stars)
        counts = {b: sum(1 for v in m.values() if v == b) for b in range(1, 6)}
        self.assertTrue(all(counts[b] > 0 for b in range(1, 6)), counts)
        self.assertLess(max(counts.values()), 0.45 * len(stars), counts)
        self.assertTrue(set(m.values()) <= {1, 2, 3, 4, 5})

    def test_better_idea_is_never_dimmer(self):
        stars = sorted(synthetic_stars(), key=GX._score_key)
        m = GX.brightness_map(stars)
        vals = [m[e["client_id"]] for e in stars]
        self.assertEqual(vals, sorted(vals))

    def test_equal_scores_get_equal_brightness_and_it_is_deterministic(self):
        a = {"client_id": "a", "score": {"impact": 3, "effort": 2, "fit": 4, "total": 11}}
        b = {"client_id": "b", "score": {"impact": 3, "effort": 2, "fit": 4, "total": 11}}
        m1 = GX.brightness_map(synthetic_stars() + [a, b])
        m2 = GX.brightness_map(list(reversed(synthetic_stars() + [a, b])))
        self.assertEqual(m1["a"], m1["b"])
        self.assertEqual(m1, m2)

    def test_documented_bands(self):
        self.assertEqual(GX.BRIGHT_CUTS, (0.10, 0.30, 0.70, 0.90))
        doc = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "docs", "GALAXY.md"), encoding="utf-8").read()
        self.assertIn("quantile", doc.lower())

    def test_galaxy_json_uses_the_spread(self):
        m = GX.brightness_map(synthetic_stars())
        self.assertGreaterEqual(len(set(m.values())), 4)


# ----------------------------------------------------------------------------- galaxies
class TestGalaxies10(Base10):
    def test_label_run_gives_plain_names_and_a_label_is_remade_when_stars_change(self):
        asked = []

        def llm(body):
            asked.append(body)
            ids = re.findall(r"(?m)^(c\d+): ", body["messages"][1]["content"])
            labs = ["Perfume and Beauty", "Crafts and Gifts", "Music and Entertainment", "Perfume and Beauty"]
            return json.dumps({"labels": [{"id": i, "label": labs[k % 4]} for k, i in enumerate(ids)]})
        r = P.label_run(llm, now=NOW)
        self.assertEqual((r["todo"], r["model"], r["rules"]), (4, 4, 0))
        self.assertEqual(len(asked), 1, "one call for all pictures")
        names = {g["name"] for g in P.galaxies(S.read())}
        self.assertIn("Perfume and Beauty galaxy", names)
        self.assertTrue(all(n.endswith(" galaxy") and "Sourcing" not in n and "Money and Tax" not in n for n in names), names)
        self.assertEqual(P.label_run(llm, now=NOW)["todo"], 0, "idempotent")
        self.assertEqual(len(asked), 1)

    def test_same_label_means_same_galaxy_and_one_picture_is_said_honestly(self):
        reg = S.read()
        gl = S.meta(reg).setdefault("galaxy_labels", {})
        ts = sorted(TH.live_threads(reg), key=lambda t: t["id"])
        for t, lab in zip(ts, ("Perfume and Beauty", "beauty & perfume", "Crafts and Gifts", "Music")):
            gl[t["id"]] = {"label": lab, "sig": P.label_sig(t), "by": "model"}
        gs = P.galaxies(reg)
        sizes = sorted(len(g["threads"]) for g in gs)
        self.assertEqual(sizes, [1, 1, 2])
        self.assertIn("Only 1 picture here so far.", "\n".join(P.galaxy_lines(reg)))
        self.assertEqual(len({g["id"] for g in gs}), len(gs), "galaxy ids are unique")

    def test_really_linked_pictures_are_joined_even_with_other_labels(self):
        reg = S.read()
        ts = sorted(TH.live_threads(reg), key=lambda t: t["id"])
        gl = S.meta(reg).setdefault("galaxy_labels", {})
        for t, lab in zip(ts, ("Candles", "Tumblers", "Kpop", "Hampers")):
            gl[t["id"]] = {"label": lab, "sig": P.label_sig(t), "by": "model"}
        self.assertEqual(len(P.galaxies(reg)), 4)
        a, b = ts[0], ts[1]
        reg["thread_links"] = {TH.pkey(a["id"], b["id"]): {"a": a["id"], "b": b["id"], "type": "shares-resource", "reason": "same wax", "strength": 3, "by": "ai"}}
        gs = P.galaxies(reg)
        self.assertEqual(len(gs), 3)
        self.assertTrue(any({x["id"] for x in g["threads"]} == {a["id"], b["id"]} for g in gs))

    def test_bad_labels_fail_closed_to_the_rules(self):
        for bad in ("", "Business", "My galaxy of stars", "x" * 60, "Plan and Ideas", None, 5, "line\nbreak"):
            self.assertFalse(P.valid_label(bad), bad)
        r = P.label_run(lambda body: "not json", now=NOW)
        self.assertEqual((r["model"], r["rules"]), (0, 4))
        for g in P.galaxies(S.read()):
            self.assertTrue(g["name"].endswith(" galaxy"))

    def test_galaxy_json_and_canvas_follow_the_same_galaxies(self):
        d = GX.build(S.read(), NOW)
        self.assertEqual([x["id"] for x in d["galaxies"]], sorted([x["id"] for x in d["galaxies"]], key=lambda i: (-len(next(g for g in d["galaxies"] if g["id"] == i)["constellation_ids"]), i)))
        self.assertEqual(GX.validate(d), [])
        old = TH.CANVAS_NODE_CAP
        TH.CANVAS_NODE_CAP = 6
        try:
            cans = TH.canvases(S.read())
        finally:
            TH.CANVAS_NODE_CAP = old
        self.assertIn("Threads.canvas", cans)
        for g in P.galaxies(S.read()):
            self.assertTrue(any(fn.startswith("Threads - " + TH.safe_name(g["name"])) for fn in cans), (g["name"], list(cans)))
        for name, doc in cans.items():
            self.assertEqual(TH.validate_canvas(doc), [], name)

    def test_canvas_rows_never_overlap(self):
        """Many groups of different heights wrap into rows; a group never overlaps the row above (it used to: 'node sticks out of its group')."""
        reg = S.read()
        base = copy.deepcopy(TH.find_thread(reg, self.tid["c1"]))
        for i in range(9):
            t = copy.deepcopy(base)
            t["id"] = "th-extra%02d" % i
            t["name"] = "Extra %d" % i
            t["members"] = t["members"][: (2, 4)[i % 2]]
            t["chain"] = None
            TH.tlist(reg).append(t)
        reg["ideas"] = reg["ideas"]
        # extra threads share notes with c1: only the geometry matters here
        doc = TH.build_canvas(reg, [t for t in TH.tlist(reg) if t["status"] in TH.LIVE])
        self.assertEqual(TH.validate_canvas(doc), [])
        gs = [n for n in doc["nodes"] if n["type"] == "group"]
        for i, a in enumerate(gs):
            for b in gs[i + 1:]:
                sep = a["x"] + a["width"] <= b["x"] or b["x"] + b["width"] <= a["x"] or a["y"] + a["height"] <= b["y"] or b["y"] + b["height"] <= a["y"]
                self.assertTrue(sep, "two groups overlap")


# ----------------------------------------------------------------------------- run-all
class RunAllBase(P6.Base):
    """18-note corpus, pilot = the candle group + two tumbler notes. The rest is what run-all reads."""
    def setUp(self):
        super().setUp()
        self.set_pilot([self.ids[k] for k in ("c1", "c2", "c3", "c4", "t1", "t2")])
        self.fake = P6.Fake()
        TH.run(NOW, self.fake, "pilot")
        self.before = {t["id"]: json.dumps(t, sort_keys=True) for t in TH.tlist(S.read())}
        C.main(["threads", "run-all", "on"], now=NOW, out=lambda x: None)

    def go(self, fake=None):
        fake = fake or P6.Fake()
        return TH.run(NOW, fake, "all"), fake


class TestRunAll(RunAllBase):
    def test_pilot_pictures_are_frozen_and_new_notes_only_get_a_proposal(self):
        r, fake = self.go()
        reg = S.read()
        for tid, js in self.before.items():          # exactly the same members, roles, names, status
            t = TH.find_thread(reg, tid)
            self.assertEqual(json.dumps({k: t[k] for k in ("id", "name", "status", "members")}, sort_keys=True),
                             json.dumps({k: json.loads(js)[k] for k in ("id", "name", "status", "members")}, sort_keys=True))
        self.assertEqual(sorted(TH.frozen_ids(reg)), sorted(self.before))
        t3 = next(e for e in reg["ideas"] if e["client_id"] == self.ids["t3"])
        self.assertIsNone(TH.thread_of(reg, t3["client_id"]), "t3 has NOT joined")
        self.assertEqual(t3["thread_hint"]["kind"], "member")
        self.assertEqual(t3["thread_hint"]["thread"], TH.thread_of(reg, self.ids["t1"])["id"])
        self.assertEqual(r["member_hints"], 1)
        self.assertTrue(all(t["status"] == "proposed" for t in TH.live_threads(reg)), "nothing confirmed")
        TH.check_invariants(reg)

    def test_other_groups_are_proposed_and_pilot_notes_are_not_regrouped(self):
        self.go()
        reg = S.read()
        groups = sorted([{k for k, v in self.ids.items() if v in {m["id"] for m in t["members"]}} for t in TH.live_threads(reg)], key=lambda s: sorted(s))
        self.assertIn({"k1", "k2", "k3"}, groups)
        self.assertIn({"d1", "d2"}, groups)
        pilot = set(TH.tmeta(reg)["pilot"])
        new = [t for t in TH.live_threads(reg) if t["id"] not in self.before]
        self.assertTrue(new and all(t["status"] == "proposed" for t in new))
        for t in new:
            self.assertFalse({m["id"] for m in t["members"]} & pilot)
        noise = {self.ids[k] for k in ("n1", "n2", "n3", "n4", "n5", "n6")}
        self.assertFalse(noise & {m["id"] for t in TH.live_threads(reg) for m in t["members"]}, "notes that fit nowhere stay loose")

    def test_second_run_is_quiet(self):
        self.go()
        a = json.dumps(S.read()["threads"], sort_keys=True)
        r, fake = self.go()
        self.assertEqual(fake.pairs + fake.roles, 0, "no model call again")
        self.assertEqual(a, json.dumps(S.read()["threads"], sort_keys=True))

    def test_hint_survives_the_tick_keyword_matcher_and_is_shown(self):
        self.go()
        reg = S.read()
        t3 = next(e for e in reg["ideas"] if e["client_id"] == self.ids["t3"])
        S.mutate(lambda r: TH.match_all_new(r))
        self.assertEqual(next(e for e in S.read()["ideas"] if e["client_id"] == self.ids["t3"])["thread_hint"]["kind"], "member")
        t = TH.thread_of(S.read(), self.ids["t1"])
        txt = TH.render_thread(S.read(), t)
        self.assertIn("🧲 Maybe these stars belong here", txt)
        self.assertIn("Belongs to this constellation?", txt)
        self.assertIn("Belongs to ✨", open(S.dashboard_path(), encoding="utf-8").read())

    def test_room_cap_for_proposals(self):
        reg = S.read()
        t = TH.thread_of(reg, self.ids["c1"])
        sc = {TH.pkey(self.ids["n1"], m["id"]): 0.9 for m in t["members"]}
        self.assertEqual(list(TH.member_candidates(reg, [self.ids["n1"]], sc, {t["id"]})), [self.ids["n1"]])
        t["members"] += [{"id": "x%d" % i, "role": "variation", "how": "", "score": None} for i in range(TH.MEMBER_CAP)]
        self.assertEqual(TH.member_candidates(reg, [self.ids["n1"]], sc, {t["id"]}), {}, "a picture that is already big takes no more proposals")

    def test_notes_unchanged_and_candidates_not_indexed(self):
        before = self.vault_hashes()
        n0 = len(S.read()["ideas"])
        self.go()
        self.assertEqual(before, self.vault_hashes(), "index-only: no note changed")
        self.assertEqual(len(S.read()["ideas"]), n0, "run-all indexes nothing new")

    def test_resumable_after_an_interrupt(self):
        """Answers are saved every few calls; an interrupted run keeps them and the next run only asks the rest."""
        class Cut(P6.Fake):
            def __call__(self, body):
                if self.pairs >= 3:
                    raise KeyboardInterrupt()
                return super().__call__(body)
        cut = Cut()
        with self.assertRaises(KeyboardInterrupt):
            TH.run(NOW, cut, "all")
        saved = [v for v in TH.pairs(S.read()).values() if "rel" in v]
        self.assertGreaterEqual(len(saved), 1, "nothing was kept")
        r, fake = self.go()
        self.assertEqual(r["scope"], len([e for e in S.read()["ideas"]]))
        self.assertLess(fake.pairs, 12, "it did not start from zero")
        self.assertTrue(any(e.get("thread_hint") for e in S.read()["ideas"]))

    def test_pace_pauses_after_each_model_call_but_not_for_a_fake(self):
        calls = []
        slow = TH.paced(lambda b: calls.append(1) or "x", pace=0.05)
        t0 = time.time()
        slow({}), slow({})
        self.assertGreaterEqual(time.time() - t0, 0.1)
        quick = TH.paced(lambda b: "x")
        t0 = time.time()
        quick({})
        self.assertLess(time.time() - t0, 0.04)

    def test_one_short_telegram_line_is_sent_once(self):
        out = []
        C.main(["threads", "notify-ready"], now=NOW, out=out.append)
        C.main(["threads", "notify-ready"], now=NOW, out=out.append)
        self.assertIn("already queued", out[1])
        first = S.mutate(lambda r: V.decide_messages(r, NOW))
        self.assertEqual(first, ["Constellation proposals are ready to review"])
        self.assertEqual(S.mutate(lambda r: V.decide_messages(r, NOW)), [], "sent once, then quiet")

    def test_off_switch_still_blocks(self):
        C.main(["threads", "run-all", "off"], now=NOW, out=lambda x: None)
        with self.assertRaises(TH.ThreadError):
            TH.run(NOW, P6.Fake(), "all")


class TestStrayNote(P6.Base):
    def test_dropping_is_a_registry_state_change_only(self):
        e = next(e for e in S.read()["ideas"] if e["client_id"] == self.ids["n1"])
        p = os.path.join(self.ms, e["path"])
        h = sha(open(p, "rb").read())
        S.set_state(e["client_id"], "dropped", NOW, actor="cli")
        self.assertEqual(sha(open(p, "rb").read()), h, "the file is never touched")
        self.assertEqual(next(x for x in S.read()["ideas"] if x["client_id"] == e["client_id"])["state"], "dropped")
        self.assertNotIn(e["client_id"], [s["id"] for s in GX.build(S.read(), NOW)["stars"]])
        S.set_state(e["client_id"], "triaged", NOW, actor="cli")        # reversible
        self.assertIn(e["client_id"], [s["id"] for s in GX.build(S.read(), NOW)["stars"]])


if __name__ == "__main__":
    unittest.main()
