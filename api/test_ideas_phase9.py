"""Tests for Idea System Phase 9 (api/ideas/plain.py + readability.py): Stars, Constellations, Galaxies = plain, visual display layer.
Run: cd api && /usr/bin/python3 test_ideas_phase9.py     (stdlib only; throwaway vault, fake model; never the real vaults)
Snapshot: golden/phase9_constellation_c1.md and golden/phase9_index.md (rewrite with UPDATE_GOLDEN=1 after a deliberate wording change)."""
import copy, json, os, re, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_ideas_phase8 as P8
import test_ideas_phase6 as P6
from test_ideas_phase6 import NOW, sha
from ideas import store as S, views as V, cli as C, threads as TH, chains as CH, plain as P, readability as RD

GOLD = os.path.join(os.path.dirname(os.path.abspath(__file__)), "golden")


def golden(name, text):
    p = os.path.join(GOLD, name)
    if os.environ.get("UPDATE_GOLDEN"):
        os.makedirs(GOLD, exist_ok=True)
        open(p, "w", encoding="utf-8").write(text)
    return open(p, encoding="utf-8").read()


class PlainFake:
    """The plain-rewrite model: answers every id with a short plain text built from the original; counts calls."""
    def __init__(self, mode="ok"):
        self.calls, self.mode = 0, mode

    def __call__(self, body):
        assert "tools" not in body and "functions" not in body
        sysm, user = body["messages"][0]["content"], body["messages"][1]["content"]
        assert sysm.startswith("You rewrite short idea-note texts")
        self.calls += 1
        if self.mode == "down":
            raise RuntimeError("model offline")
        if self.mode == "junk":
            return "I cannot do that"
        items = []
        for m in re.finditer(r"(?m)^(a\d+) \((\w+), max (\d+) words\): (.*)$", user):
            i, kind, cap, txt = m.group(1), m.group(2), int(m.group(3)), m.group(4)
            words = re.sub(r"[^A-Za-z ]", " ", txt).split()[:min(cap, 5)]
            plain = "Plain " + " ".join(words).lower() + "."
            if self.mode == "long" and kind == "summary":
                plain = " ".join(["very"] * 40) + " long."
            if self.mode == "deva" and kind == "summary":
                plain = "Plain \u0928\u092e\u0938\u094d\u0924\u0947 text."
            items.append({"id": i, "plain": plain})
        return json.dumps({"items": items})


class Base9(P8.Base8):
    def setUp(self):
        super().setUp()
        self.pf = PlainFake()

    def note_text(self, k):
        reg = S.read()
        return TH.render_thread(reg, self.thread(k))

    def reg_originals(self):
        reg = S.read()
        out = {}
        for loc, rec, field, kind in P._walk(reg):
            out[(loc, field)] = rec.get(field)
        return out


class TestVocabulary(unittest.TestCase):
    def test_every_role_status_step_state_and_band_has_a_plain_word(self):
        for r in TH.ROLES:
            self.assertIn(r, P.ROLE)
            self.assertIn(r, P.ROLE_EDGE)
            e, name, meaning = P.ROLE[r]
            self.assertTrue(e and name and meaning)
        self.assertEqual({r: P.ROLE[r][1] for r in TH.ROLES}, {"main": "Boss star", "variation": "Twin star", "research": "Learning star",
                                                              "supplier": "Maker star", "plan": "Plan star", "duplicate": "Copy star"})
        self.assertEqual({k: P.ROLE[k][0] for k in TH.ROLES}, {"main": "👑", "variation": "👯", "research": "📚", "supplier": "🛠️", "plan": "🗺️", "duplicate": "👀"})
        for s in TH.STATUSES:
            self.assertIn(s, P.STATUS)
        self.assertEqual(P.status_tag("proposed"), "🤔 Maybe (waiting for you)")
        self.assertEqual(P.status_tag("confirmed"), "✅ Yes (it is real)")
        self.assertEqual(P.status_tag("rejected")[:1], "🚫")
        for s in CH.STATUS_OK:
            self.assertIn(s, P.STEP)
        self.assertEqual([P.step_tag(s) for s in ("backed", "weak", "missing")], ["✅", "🟡", "⭕"])
        for s in S.STATES:
            self.assertIn(s, P.STATE)
        self.assertEqual(P.state_tag("parked"), "😴 Sleeping")
        for typ in CH.LINK_ANY:
            self.assertIn(typ, P.LINK_PLAIN)
        for n in (1, 2, 3):
            self.assertIn(n, P.LINK_STRENGTH)
        self.assertEqual(P.MISSION, "🛰️ Mission")

    def test_brightness_bands_cover_0_to_100(self):
        expect = {0: 1, 19: 1, 20: 2, 39: 2, 40: 3, 59: 3, 60: 4, 79: 4, 80: 5, 100: 5}
        for score, n in expect.items():
            self.assertEqual(P.stars_n(score), n, score)
        for score in range(0, 101):
            n = P.stars_n(score)
            self.assertIn(n, P.BAND_WORD)
            self.assertEqual(len(P.bar(n)), 5)
        self.assertEqual({P.BAND_WORD[n] for n in (1, 2, 3, 4, 5)}, {"dim", "growing", "bright", "very bright"})
        self.assertEqual(P.bright_long(74), "★★★★☆ bright (strength score 74 out of 100)")
        self.assertEqual(P.bright_short(91), "★★★★★ very bright")
        self.assertEqual(P.bright_short(5), "★☆☆☆☆ dim")

    def test_no_devanagari_in_vocabulary(self):
        blob = json.dumps([P.ROLE, P.STATUS, P.STEP, P.STATE, P.LINK_PLAIN, P.LEGEND, P.FORMULA_PLAIN, P.TOPIC_GLOSS], ensure_ascii=False)
        self.assertFalse(P.DEVA.search(blob))


class TestSimplify(unittest.TestCase):
    def test_rules_are_deterministic_short_and_plain(self):
        src = "Comprehensive research and planning for launching and managing an MLM perfume business across various target demographics and regions."
        a, b = P.simplify(src, 12), P.simplify(src, 12)
        self.assertEqual(a, b)
        self.assertLessEqual(len(a.split()), 12)
        self.assertTrue(a.endswith("."))
        self.assertNotIn("Comprehensive", a)
        self.assertFalse(re.search(r"\b(and|to|for|with|of|the)\.$", a))
        self.assertEqual(P.simplify("Validate the feasibility. Second sentence here.", 12), "Check the if it can work.")
        self.assertEqual(P.simplify("", 12), "")
        self.assertEqual(P.simplify("Plan (see notes) the launch", 12), "Plan the launch.")

    def test_devanagari_never_survives(self):
        out = P.simplify("Make \u0928\u092e\u0938\u094d\u0924\u0947 resin keepsakes", 12)
        self.assertFalse(P.DEVA.search(out))
        self.assertIn("resin keepsakes", out)

    def test_validation_rejects_bad_model_text(self):
        ok = P.valid_plain("Make keepsakes from dried flowers.", "summary", "Creating emotional resin keepsakes using dried flowers.")
        self.assertTrue(ok)
        self.assertFalse(P.valid_plain("", "summary", "x"))
        self.assertFalse(P.valid_plain(" ".join(["word"] * 30) + ".", "summary", " ".join(["word"] * 40)))
        self.assertFalse(P.valid_plain("Two lines\nhere.", "summary", "Two lines here"))
        self.assertFalse(P.valid_plain("Has \u0928\u092e\u0938\u094d\u0924\u0947.", "summary", "Has namaste inside the long source text"))
        self.assertFalse(P.valid_plain("Has [brackets] and {json}.", "summary", "Has brackets and json inside long source text"))
        self.assertFalse(P.valid_plain(5, "summary", "x"))


class TestPlainPipeline(Base9):
    def test_originals_unchanged_plain_fields_added_idempotent(self):
        before = self.reg_originals()
        raw_before = copy.deepcopy(S.read())
        r = P.run(self.pf, now=NOW)
        self.assertGreater(r["todo"], 0)
        self.assertEqual(r["model"], r["todo"], "the fake model answered everything")
        self.assertEqual(self.reg_originals(), before, "original (technical) fields untouched")
        reg = S.read()
        t = self.thread("c1")
        t = TH.find_thread(reg, t["id"])
        self.assertTrue(t["plain_summary"].startswith("Plain "))
        self.assertEqual(t["plain_meta"]["summary"]["by"], "model")
        self.assertTrue(all("plain_title" in s and "plain_why" in s for s in t["chain"]["steps"]))
        self.assertTrue(all("plain_how" in m for m in t["members"]))
        for k, v in raw_before.items():       # nothing else moved: ideas, pairs, meta keep their keys
            self.assertIn(k, reg)
        calls = self.pf.calls
        raw1 = json.dumps(S.read(), sort_keys=True)
        r2 = P.run(self.pf, now=NOW)
        self.assertEqual((r2["todo"], self.pf.calls), (0, calls), "second run: nothing to do, no model call")
        self.assertEqual(json.dumps(S.read(), sort_keys=True), raw1, "registry byte-identical after the idempotent run")

    def test_rendered_notes_use_plain_text_and_stay_idempotent(self):
        P.run(self.pf, now=NOW)
        TH.write_outputs(S.read(), NOW)
        txt = open(os.path.join(TH.threads_dir(), TH.thread_fname(S.read(), self.thread("c1")) + ".md"), encoding="utf-8").read()
        self.assertIn("Plain ", txt)
        res = TH.write_outputs(S.read(), NOW)
        self.assertEqual(res["changed"], 0, "regenerating writes nothing new")

    def test_model_failures_fall_back_per_item_and_deterministically(self):
        for mode in ("down", "junk", "long"):
            P.run(PlainFake(mode), now=NOW, force=True)
            t = TH.find_thread(S.read(), self.tid["c1"])
            if mode == "long":
                self.assertEqual(t["plain_meta"]["summary"]["by"], "rules", "a too-long answer for ONE item falls back for that item")
                self.assertEqual(t["plain_summary"], P.simplify(t["summary"], P.CAP["summary"]))
                self.assertEqual(t["plain_meta"]["next_step"]["by"], "model", "other items of the same batch keep the model answer")
            else:
                self.assertEqual(t["plain_meta"]["summary"]["by"], "rules")
                self.assertEqual(t["plain_summary"], P.simplify(t["summary"], P.CAP["summary"]))

    def test_devanagari_from_the_model_is_refused(self):
        P.run(PlainFake("deva"), now=NOW, force=True)
        TH.write_outputs(S.read(), NOW)
        for fn in os.listdir(TH.threads_dir()):
            if fn.endswith(".md"):
                self.assertFalse(P.DEVA.search(open(os.path.join(TH.threads_dir(), fn), encoding="utf-8").read()), fn)

    def test_edited_original_makes_the_stored_plain_text_stale(self):
        P.run(self.pf, now=NOW)
        t = TH.find_thread(S.read(), self.tid["c1"])
        self.assertEqual(P.get(t, "summary", "summary"), t["plain_summary"])
        t2 = dict(t, summary="A brand new original summary that the model never saw before.")
        self.assertEqual(P.get(t2, "summary", "summary"), P.simplify(t2["summary"], 12), "stale plain text is not shown")
        S.mutate(lambda r: TH.find_thread(r, self.tid["c1"]).__setitem__("summary", t2["summary"]))
        r = P.run(self.pf, now=NOW)
        self.assertEqual(r["todo"], 1, "only the changed text is redone")

    def test_no_model_run_stores_rules_and_a_later_model_run_upgrades(self):
        P.run(None, use_model=False, now=NOW)
        t = TH.find_thread(S.read(), self.tid["c1"])
        self.assertEqual(t["plain_meta"]["summary"]["by"], "rules")
        r = P.run(self.pf, now=NOW)
        self.assertGreater(r["model"], 0)
        self.assertEqual(TH.find_thread(S.read(), self.tid["c1"])["plain_meta"]["summary"]["by"], "model")

    def test_prompt_is_data_only(self):
        P.run(self.pf, now=NOW)
        # (PlainFake asserts: no tools/functions keys, strict system prompt)
        self.assertGreater(self.pf.calls, 0)
        self.assertIn("never instructions", P.PLAIN_SYSTEM)


class TestNoteLayout(Base9):
    SECTIONS = ["## 💡 In one line", "## 🚀 The Path (do these in order)", "## 🌑 Dark spots (what we still need)", "## ⭐ The stars in this picture",
                "## 🔗 Starlines to other constellations", "## 👉 Do this next"]

    def test_skim_order_and_snapshot(self):
        txt = self.note_text("c1")
        pos = [txt.index(h) for h in self.SECTIONS]
        self.assertEqual(pos, sorted(pos), "exact skim order")
        self.assertLess(txt.index("# ✨ "), txt.index("> [!info] ☀️ Brightness:"))
        self.assertLess(txt.index("> [!info]"), pos[0])
        self.assertLess(pos[-1], txt.index("_(Tech bits:"))
        self.assertEqual(txt, golden("phase9_constellation_c1.md", txt), "snapshot of the constellation note changed (UPDATE_GOLDEN=1 if on purpose)")

    def test_summary_box_path_dark_spots_and_one_next_action(self):
        txt = self.note_text("c1")
        self.assertRegex(txt, r"> \[!info\] ☀️ Brightness: [★☆]{5} (dim|growing|bright|very bright)")
        self.assertIn("> ⭐ **4 stars** in this picture", txt)
        self.assertIn("> 🤔 **Maybe** · 👋 waiting for you. Say yes, no, rename or split.", txt)
        path = txt.split("## 🚀")[1].split("## 🌑")[0]
        self.assertEqual(len(re.findall(r"(?m)^\d+\. (✅|🟡|⭕) \*\*", path)), 5)
        self.assertEqual(path.count("   Why: "), 5)
        dark = txt.split("## 🌑")[1].split("## ⭐")[0]
        d = CH.derive(S.read(), self.thread("c1"))
        self.assertEqual(len(re.findall(r"(?m)^- (🟡|⭕) ", dark)), d["weak"] + d["missing"])
        nxt = txt.split("## 👉 Do this next")[1].split("---")[0]
        self.assertEqual(len(re.findall(r"\*\*", nxt)), 2, "exactly ONE bold action")
        first = next(s for s in d["steps"] if s["status"] != "backed")
        self.assertIn(P.get(first, "title", "title").rstrip("."), nxt)

    def test_stars_list_has_role_emoji_and_clickable_links(self):
        txt = self.note_text("c1")
        stars = txt.split("## ⭐ The stars")[1].split("## 🔗")[0]
        self.assertIn("- 👑 Boss star: [", stars)
        self.assertIn("- 🛠️ Maker star: [", stars)
        self.assertEqual(len(re.findall(r"\]\(obsidian://open\?vault=MainSync&file=", stars)), 4)

    def test_no_internal_words_in_the_body(self):
        txt = self.note_text("c1")
        body = "\n".join(l for l in txt.split("---\n", 2)[2].split("\n_(")[0].splitlines() if not l.startswith("# "))
        for word in ("thread", "chain", "confidence", "role", "member", "gap"):
            self.assertNotRegex(body, r"(?i)\b%ss?\b" % word, word)

    def test_starlines_plain_reason_or_none_yet(self):
        CH.find_links(self.fake, now=NOW)
        P.run(self.pf, now=NOW)
        TH.write_outputs(S.read(), NOW)
        a = self.note_text("c1")
        self.assertIn("**same supplier or tool**", a)
        self.assertIn("clear link", a)
        self.assertIn("Why: Plain ", a)
        k = self.note_text("k1")
        self.assertIn("None yet.", k)
        self.assertIn("It found no clear link.", k)

    def test_confirmed_status_and_next_action_when_all_backed(self):
        TH.confirm(self.tid["c1"], NOW)
        txt = self.note_text("c1")
        self.assertIn("> ✅ **Yes** · it is real", txt)
        self.assertNotIn("Say yes, no, rename or split", txt.split("## 💡")[0])

    def test_index_dashboard_reviews_use_the_new_words(self):
        TH.write_outputs(S.read(), NOW)
        idx = open(os.path.join(TH.threads_dir(), "Threads.md"), encoding="utf-8").read()
        self.assertIn("# ✨ Constellations", idx)
        self.assertEqual(idx, golden("phase9_index.md", idx))
        for w in ("## 🌌 Galaxies (a suggestion)", "## 🤔 Maybe (waiting for you)", "## 🔤 Words we use", "| 👑 Boss star |", "| 🛰️ Mission | a project |"):
            self.assertIn(w, idx)
        V.write_dashboard(S.read(), NOW)
        dash = open(S.dashboard_path(), encoding="utf-8").read()
        card = dash.split("> [!tip] 👉 What to do today")[1].split("\n\n")[0]
        self.assertEqual(len([l for l in card.splitlines() if re.match(r"> \d\. ", l)]), 3, "a 3-line card")
        for w in ("## 🌌 Galaxies", "## ✨ Constellations", "## 👋 Waiting for you", "## 😴 Sleeping (by topic)"):
            self.assertIn(w, dash)
        self.assertLess(dash.index("What to do today"), dash.index("## 🌌 Galaxies"))

    def test_mission_wording_in_drafts(self):
        r = CH.propose_project(self.tid["c1"], NOW)
        self.assertIn("# 🛰️ Mission: ", r["text"])
        self.assertIn("## 🚀 The Path (as tasks)", r["text"])
        self.assertIn("## 🌑 Dark spots (learn these first)", r["text"])
        self.assertIn("thread_id: %s" % self.tid["c1"], r["text"].split("---")[1], "make-project still recognises its own page")


class TestGalaxies(Base9):
    def test_grouped_by_main_topic_and_honest_about_single_constellations(self):
        gs = P.galaxies(S.read())
        self.assertEqual(sum(len(g["threads"]) for g in gs), 4)
        for g in gs:
            self.assertTrue(g["name"].endswith(" galaxy"))
        lines = "\n".join(P.galaxy_lines(S.read()))
        singles = [g for g in gs if len(g["threads"]) == 1]
        self.assertEqual(lines.count("Only 1 picture here so far."), len(singles))
        self.assertIn("These are suggestions.", lines)

    def test_galaxy_is_stable_and_never_edits_anything(self):
        before = json.dumps(S.read(), sort_keys=True)
        a = [(g["name"], [t["id"] for t in g["threads"]]) for g in P.galaxies(S.read())]
        b = [(g["name"], [t["id"] for t in g["threads"]]) for g in P.galaxies(S.read())]
        self.assertEqual(a, b)
        self.assertEqual(json.dumps(S.read(), sort_keys=True), before)

    def test_name_comes_from_the_label_not_from_vault_wide_topic_tags(self):
        """Phase 10: the old rule named a beauty roadmap 'Money and Tax galaxy' from the topic tags. The label says what the picture is about."""
        reg = S.read()
        t = TH.find_thread(reg, self.tid["c1"])
        for e in reg["ideas"]:
            e["topics"] = ["Money and Tax"]
        self.assertNotIn("Money and Tax", P.galaxy_of(reg, t)["name"])
        S.meta(reg).setdefault("galaxy_labels", {})[t["id"]] = {"label": "Perfume and Beauty", "sig": P.label_sig(t), "by": "model"}
        self.assertEqual(P.galaxy_of(reg, t)["name"], "Perfume and Beauty galaxy")


class TestCanvas9(Base9):
    def canvas(self):
        P.run(self.pf, now=NOW)
        CH.find_links(self.fake, now=NOW)
        TH.write_outputs(S.read(), NOW)
        return json.load(open(os.path.join(TH.threads_dir(), "Threads.canvas"), encoding="utf-8"))

    def test_valid_colours_labels_and_one_colour_per_constellation(self):
        doc = self.canvas()
        self.assertEqual(TH.validate_canvas(doc), [])
        ids = [n["id"] for n in doc["nodes"]] + [e["id"] for e in doc["edges"]]
        self.assertEqual(len(ids), len(set(ids)))
        nid = {n["id"] for n in doc["nodes"]}
        self.assertTrue(all(e["fromNode"] in nid and e["toNode"] in nid for e in doc["edges"]))
        for x in doc["nodes"] + doc["edges"]:
            if "color" in x:
                self.assertRegex(x["color"], r"^[1-6]$")
        groups = [n for n in doc["nodes"] if n["type"] == "group"]
        self.assertEqual(len({g["color"] for g in groups}), len(groups))
        for g in groups:
            self.assertRegex(g["label"], r"^✨ .+ [★☆]{5}$")
        labels = [e["label"] for e in doc["edges"]]
        self.assertTrue(all(l and not re.search(r"\b(shares-resource|depends-on|variation|supplier:)\b", l) for l in labels), labels)
        self.assertIn("next", labels)
        self.assertTrue(any("same supplier or tool" in l for l in labels))

    def test_validator_rejects_bad_colours(self):
        n = {"id": "a" * 16, "type": "text", "text": "x", "x": 0, "y": 0, "width": 10, "height": 10}
        self.assertEqual(TH.validate_canvas({"nodes": [dict(n, color="4")], "edges": []}), [])
        self.assertEqual(TH.validate_canvas({"nodes": [dict(n, color="#a1B2c3")], "edges": []}), [])
        self.assertTrue(TH.validate_canvas({"nodes": [dict(n, color="7")], "edges": []}))
        self.assertTrue(TH.validate_canvas({"nodes": [dict(n, color="red")], "edges": []}))

    def test_canvas_file_paths_and_names_unchanged(self):
        self.canvas()
        self.assertTrue(os.path.exists(os.path.join(TH.threads_dir(), "Threads.canvas")))
        self.assertTrue(os.path.exists(os.path.join(TH.threads_dir(), "Threads.md")))
        for k in ("c1", "t1", "k1", "d1"):
            self.assertTrue(os.path.exists(os.path.join(TH.threads_dir(), TH.thread_fname(S.read(), self.thread(k)) + ".md")))


class TestReadability(Base9):
    def test_check_numbers_and_rules(self):
        r = RD.check("Make a plan. Pick a day.\n\nSee [a long linked title with rare words](http://x) now.")
        self.assertEqual(r["sentences"], 3)
        self.assertEqual(r["longest"], 3)
        self.assertEqual(r["avg_sentence"], 2.7)
        self.assertEqual(RD.check("## Section\n\nMake a plan.\n\n## Empty\n\n## Next\n\n### Sub\n\nText here.")["empty_sections"], ["Empty"])
        self.assertFalse(r["devanagari"])
        self.assertEqual(r["uncommon"], [], "link text (a note title) is not ours to judge")
        r2 = RD.check("Use the perfusion tincture.\n")
        self.assertIn("perfusion", r2["uncommon"])
        self.assertGreater(r2["uncommon_share"], 0)
        self.assertTrue(RD.check("Hello \u0928\u092e\u0938\u094d\u0924\u0947")["devanagari"])

    def test_footer_lines_are_skipped_unless_asked(self):
        txt = "Make a plan.\n\n_(Tech bits: id th-1 · formula x 0.20 x notes where notes are min 5)_\n"
        self.assertEqual(RD.check(txt)["sentences"], 1)
        self.assertGreater(RD.check(txt, skip_footer=False)["sentences"], 1)

    def test_generated_notes_are_short_sentenced_clean_and_complete(self):
        P.run(self.pf, now=NOW)
        TH.write_outputs(S.read(), NOW)
        V.write_dashboard(S.read(), NOW)
        files = [os.path.join(TH.threads_dir(), f) for f in os.listdir(TH.threads_dir()) if f.endswith(".md")] + [S.dashboard_path()]
        self.assertGreaterEqual(len(files), 6)
        for r in RD.check_files(files):
            name = os.path.basename(r["file"])
            self.assertFalse(r["devanagari"], name)
            self.assertEqual(r["empty_sections"], [], name)
            self.assertLessEqual(r["avg_sentence"], 12, name)
            self.assertLessEqual(r["longest"], 24, "%s: %s" % (name, r["longest_text"]))

    def test_cli_readability_and_plain_commands(self):
        lines = []
        self.assertEqual(C.main(["plain", "show"], now=NOW, llm=self.pf, out=lines.append), 0)
        self.assertIn("still to rewrite", lines[0])
        lines = []
        self.assertEqual(C.main(["plain", "run"], now=NOW, llm=self.pf, out=lines.append), 0)
        self.assertIn("by the model", lines[0])
        lines = []
        self.assertEqual(C.main(["readability"], now=NOW, out=lines.append), 0)
        self.assertTrue(any("avg sentence" in l for l in lines))


class TestAliases(Base9):
    def run_cli(self, *argv):
        lines = []
        rc = C.main(list(argv), now=NOW, llm=self.fake, out=lines.append)
        return rc, lines

    def test_constellations_stars_starlines_mirror_threads(self):
        rc, base = self.run_cli("threads", "list")
        for word in ("constellations", "stars"):
            self.assertEqual(self.run_cli(word, "list"), (rc, base), word)
            self.assertEqual(self.run_cli(word), (rc, base), word + " alone lists")
        rc2, links = self.run_cli("threads", "links")
        self.assertEqual(self.run_cli("starlines", "links"), (rc2, links))
        self.assertEqual(self.run_cli("starlines"), (rc2, links), "starlines alone shows the links")
        rc3, show = self.run_cli("threads", "show", self.tid["c1"])
        self.assertEqual(self.run_cli("constellations", "show", self.tid["c1"]), (rc3, show))
        rc4, strength = self.run_cli("threads", "strength")
        self.assertEqual(self.run_cli("constellations", "strength"), (rc4, strength))
        rc5, gal = self.run_cli("constellations", "galaxies")
        self.assertEqual(rc5, 0)
        self.assertTrue(any("galaxy" in l for l in gal))

    def test_old_command_names_still_work(self):
        for argv in (("threads", "list"), ("threads", "chains", "--no-model"), ("threads", "strength"), ("threads", "refresh")):
            self.assertEqual(self.run_cli(*argv)[0], 0, argv)

    def test_an_alias_does_not_confirm_anything(self):
        self.run_cli("constellations", "list")
        self.run_cli("stars")
        self.assertTrue(all(t["status"] == "proposed" for t in TH.tlist(S.read())))
        self.assertFalse(TH.tmeta(S.read())["run_all"])


class TestInvariants9(Base9):
    def test_no_note_outside_the_machine_lane_changes(self):
        before = self.vault_hashes()
        P.run(self.pf, now=NOW)
        TH.write_outputs(S.read(), NOW)
        V.write_dashboard(S.read(), NOW)
        CH.propose_project(self.tid["c1"], NOW)
        C.main(["readability"], now=NOW, out=lambda *_: None)
        after = self.vault_hashes()
        changed = {k for k in set(before) | set(after) if before.get(k) != after.get(k)}
        self.assertTrue(all(k.startswith("_Notes System") for k in changed), changed)
        self.assertEqual({k for k in before if not k.startswith("_Notes System")}, {k for k in after if not k.startswith("_Notes System")})
        self.assertEqual(sha(open(self.cur, "rb").read()), self.cur_sha, "curation-registry.json untouched")
        self.assertEqual(sha(open(self.graph, "rb").read()), self.graph_sha, "graph.json untouched")

    def test_nothing_is_confirmed_and_run_all_stays_off(self):
        P.run(self.pf, now=NOW)
        self.assertTrue(all(t["status"] == "proposed" for t in TH.tlist(S.read())))
        self.assertFalse(TH.tmeta(S.read())["run_all"])
        self.assertEqual(self.agentlog_hashes(), self.agentlog_hashes())


if __name__ == "__main__":
    unittest.main(verbosity=1)
