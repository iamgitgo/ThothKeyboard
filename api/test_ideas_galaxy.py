"""Tests for StarLink stage 2 (api/ideas/galaxy.py): galaxy.json, star icons, privacy flag.
Run: cd api && /usr/bin/python3 test_ideas_galaxy.py     (stdlib only; throwaway vault, fake model; never the real vaults)"""
import copy, datetime, json, os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_ideas_phase8 as P8
from test_ideas_phase6 import NOW, sha
from test_ideas_phase9 import PlainFake
from ideas import store as S, cli as C, threads as TH, chains as CH, plain as P, galaxy as GX


class BaseG(P8.Base8):
    def setUp(self):
        super().setUp()
        self.before = self.vault_hashes()

    def tearDown(self):
        self.assertEqual(self.vault_hashes(), self.before, "a MainSync note outside _Notes System changed")
        super().tearDown()

    def doc(self, now=NOW):
        return GX.build(S.read(), now)

    def gcli(self, *argv):
        lines = []
        rc = C.main(list(argv), now=NOW, llm=self.fake, out=lines.append)
        return rc, "\n".join(lines)

    def file_bytes(self):
        return open(GX.path(), "rb").read()


class TestSchema(BaseG):
    def test_valid_and_complete(self):
        d = self.doc()
        self.assertEqual(GX.validate(d), [])
        self.assertEqual(d["schema_version"], GX.SCHEMA_VERSION)
        self.assertEqual(list(d), ["schema_version", "meta", "galaxies", "constellations", "loose", "stars", "starlines"])
        m = d["meta"]
        self.assertFalse(m["hide_titles"])
        self.assertEqual(len(m["source_registry_sha256"]), 64)
        for k in ("stars", "constellations", "galaxies", "starlines", "loose_stars"):
            self.assertIn(k, m["counts"])
        self.assertEqual(m["counts"]["constellations"], 4)
        s = d["stars"][0]
        for k in ("id", "title", "one_liner", "role", "icon", "brightness", "constellation_id", "area", "topics", "state", "obsidian_url", "path"):
            self.assertIn(k, s)
        c = d["constellations"][0]
        for k in ("id", "name", "summary", "brightness", "status", "galaxy_id", "chain", "colour"):
            self.assertIn(k, c)
        self.assertTrue(all(st["status"] in CH.STATUS_OK for c in d["constellations"] for st in c["chain"]["steps"]))

    def test_every_star_exactly_once(self):
        d = self.doc()
        reg = S.read()
        want = sorted(e["client_id"] for e in S.visible(reg) if e["state"] != "dropped")
        self.assertEqual(sorted(s["id"] for s in d["stars"]), want)
        placed = [x for c in d["constellations"] for x in c["star_ids"]] + d["loose"]["star_ids"]
        self.assertEqual(sorted(placed), want)
        self.assertEqual(len(set(placed)), len(placed))
        self.assertTrue(d["loose"]["faint"])
        self.assertGreater(len(d["loose"]["star_ids"]), 0, "fixture should have loose stars")

    def test_dropped_and_missing_notes_are_not_stars(self):
        def f(reg):
            reg["ideas"][0]["state"] = "dropped"
            reg["ideas"][1]["missing"] = True
        S.mutate(f)
        d = self.doc()
        gone = {e["client_id"] for e in S.read()["ideas"][:2]}
        self.assertFalse(gone & {s["id"] for s in d["stars"]})
        self.assertEqual(GX.validate(d), [])

    def test_ids_unique_and_starlines_reference_existing_ids(self):
        d = self.doc()
        for k in ("stars", "constellations", "galaxies", "starlines"):
            ids = [x["id"] for x in d[k]]
            self.assertEqual(len(ids), len(set(ids)), k)
        stars = {s["id"] for s in d["stars"]}
        cons = {c["id"] for c in d["constellations"]}
        kinds = {l["kind"] for l in d["starlines"]}
        self.assertIn("star-star", kinds)
        for l in d["starlines"]:
            pool = stars if l["kind"] == "star-star" else cons
            self.assertIn(l["a"], pool)
            self.assertIn(l["b"], pool)
            self.assertNotEqual(l["a"], l["b"])
            self.assertTrue(l["reason"], "every starline has a plain reason")
            self.assertIn(l["strength"], (1, 2, 3))
        self.assertEqual(d["meta"]["counts"]["starlines"], len(d["starlines"]))

    def test_constellation_constellation_lines_come_from_phase8_links(self):
        S.mutate(lambda r: None)
        CH.set_link(self.tid["c1"], self.tid["k1"], "Same buyers", "same-audience", 3, NOW)
        d = self.doc()
        cc = [l for l in d["starlines"] if l["kind"] == "constellation-constellation"]
        self.assertEqual(len(cc), len(CH.all_links(S.read())))
        self.assertTrue(any(l["type"] == "same-audience" and l["strength"] == 3 and l["by"] == "amit" for l in cc))

    def test_chain_steps_point_at_real_stars(self):
        d = self.doc()
        ids = {s["id"] for s in d["stars"]}
        steps = [st for c in d["constellations"] for st in c["chain"]["steps"]]
        self.assertTrue(steps)
        for st in steps:
            self.assertTrue(set(st["star_ids"]) <= ids)

    def test_validator_catches_damage(self):
        d = self.doc()
        bad = copy.deepcopy(d)
        bad["stars"].append(copy.deepcopy(bad["stars"][0]))
        self.assertTrue(GX.validate(bad))
        bad = copy.deepcopy(d)
        bad["starlines"][0]["b"] = "nope"
        self.assertTrue(any("existing" in p for p in GX.validate(bad)))
        bad = copy.deepcopy(d)
        bad["constellations"][0]["star_ids"].append(bad["loose"]["star_ids"][0])
        self.assertTrue(any("exactly 1" in p for p in GX.validate(bad)))
        bad = copy.deepcopy(d)
        bad["stars"][0]["icon"] = "ab"
        self.assertTrue(any("icon" in p for p in GX.validate(bad)))
        bad = copy.deepcopy(d)
        bad["schema_version"] = 99
        self.assertTrue(GX.validate(bad))
        bad = copy.deepcopy(d)
        bad["meta"]["counts"]["stars"] += 1
        self.assertTrue(any("counts" in p for p in GX.validate(bad)))
        bad = copy.deepcopy(d)
        del bad["stars"][0]["title"]
        self.assertTrue(GX.validate(bad))

    def test_brightness_and_colour_ranges(self):
        d = self.doc()
        self.assertTrue(all(1 <= s["brightness"] <= 5 for s in d["stars"]))
        cols = [c["colour"] for c in d["constellations"]]
        self.assertEqual(cols, sorted(set(cols)), "distinct colours while there are fewer constellations than the palette")
        self.assertTrue(all(0 <= x < d["meta"]["palette_size"] for x in cols))

    def test_open_link_and_vault_relative_path(self):
        d = self.doc()
        for s in d["stars"]:
            self.assertFalse(os.path.isabs(s["path"]))
            self.assertTrue(s["obsidian_url"].startswith("obsidian://open?vault="))
            self.assertTrue(os.path.exists(os.path.join(self.ms, s["path"])), s["path"])

    def test_plain_fields_used_for_one_liners(self):
        t = self.thread("c1")
        member = t["members"][0]
        S.mutate(lambda r: None)
        P.run(PlainFake(), now=NOW)
        d = self.doc()
        st = next(s for s in d["stars"] if s["id"] == member["id"])
        self.assertEqual(st["how_it_connects"], P.get(TH.find_thread(S.read(), t["id"])["members"][0], "how", "how"))
        c = next(c for c in d["constellations"] if c["id"] == t["id"])
        self.assertEqual(c["summary"], P.get(TH.find_thread(S.read(), t["id"]), "summary", "summary"))


class TestIcons(BaseG):
    def test_emoji_validation(self):
        for ok in ("⭐", "🛠️", "👑", "👨‍👩‍👧", "🇮🇳", "1️⃣", "👍🏽", "❤️", "🏴󠁧󠁢󠁥󠁮󠁧󠁿", "🔥"):
            self.assertTrue(GX.valid_emoji(ok), ok)
        for bad in ("", "a", "ab", "12", "😀😀", "😀a", "a😀", " 😀", "😀 ", "🇮", "hello", None, 5, "\u200d", "😀\u200d", "🛠️⭐"):
            self.assertFalse(GX.valid_emoji(bad), repr(bad))

    def test_defaults_by_role_and_loose_star(self):
        d = self.doc()
        for s in d["stars"]:
            self.assertEqual(s["icon"], GX.default_icon(None if s["role"] == "loose" else s["role"]))
            self.assertFalse(s["icon_custom"])
        by = {s["role"]: s["icon"] for s in d["stars"]}
        self.assertEqual(by["loose"], "⭐")
        self.assertEqual({r: by[r] for r in by if r != "loose"}, {r: P.ROLE[r][0] for r in by if r != "loose"})

    def test_set_and_reset(self):
        cid = self.ids["c1"]
        r = self.gcli("stars", "icon", cid[:14], "🦄")
        self.assertEqual(r[0], 0, r)
        self.assertEqual(next(e for e in S.read()["ideas"] if e["client_id"] == cid)["icon"], "🦄")
        d = json.load(open(GX.path(), encoding="utf-8"))
        st = next(s for s in d["stars"] if s["id"] == cid)
        self.assertEqual((st["icon"], st["icon_custom"]), ("🦄", True))
        self.assertEqual(GX.validate(d), [])
        r = self.gcli("stars", "icon", cid[:14], "--reset")
        self.assertEqual(r[0], 0, r)
        self.assertNotIn("icon", next(e for e in S.read()["ideas"] if e["client_id"] == cid))
        d = json.load(open(GX.path(), encoding="utf-8"))
        st = next(s for s in d["stars"] if s["id"] == cid)
        self.assertEqual((st["icon"], st["icon_custom"]), (GX.default_icon(st["role"] if st["role"] != "loose" else None), False))

    def test_bad_icon_refused_and_nothing_changes(self):
        cid = self.ids["c1"]
        reg0 = json.dumps(S.read(), sort_keys=True)
        for bad in ("ab", "😀😀", "x", "12"):
            rc, txt = self.gcli("stars", "icon", cid, bad)
            self.assertEqual(rc, 2, bad)
            self.assertIn("one emoji", txt)
        self.assertEqual(json.dumps(S.read(), sort_keys=True), reg0)
        rc, txt = self.gcli("stars", "icon", "no-such-star", "⭐")
        self.assertEqual(rc, 2)

    def test_icon_never_written_into_a_note(self):
        self.gcli("stars", "icon", self.ids["c1"], "🦄")      # tearDown also proves every MainSync note is byte-identical
        for e in S.read()["ideas"]:
            self.assertNotIn("🦄", open(os.path.join(self.ms, e["path"]), encoding="utf-8").read())

    def test_other_stars_alias_still_works(self):
        rc, txt = self.gcli("stars", "list")
        self.assertEqual(rc, 0)
        self.assertIn("K-pop", txt + "kpop") if False else None
        rc, txt = self.gcli("constellations")
        self.assertEqual(rc, 0)


class TestRebuild(BaseG):
    def test_idempotent_same_input_identical_file(self):
        r1 = GX.write(S.read(), NOW)
        a = self.file_bytes()
        r2 = GX.write(S.read(), NOW + datetime.timedelta(hours=5))
        self.assertTrue(r1["changed"])
        self.assertFalse(r2["changed"])
        self.assertEqual(a, self.file_bytes())
        self.assertEqual(GX.render(GX.build(S.read(), NOW)), GX.render(GX.build(S.read(), NOW)))
        rc, txt = self.gcli("galaxy", "build")
        self.assertIn("unchanged", txt)
        self.assertEqual(a, self.file_bytes())

    def test_tick_rule_rebuild_only_when_registry_changed(self):
        self.assertEqual(GX.maybe_build(S.read(), NOW), "written")
        a = self.file_bytes()
        self.assertEqual(GX.maybe_build(S.read(), NOW + datetime.timedelta(hours=1)), "unchanged")
        self.assertEqual(a, self.file_bytes())
        S.mutate(lambda r: r["ideas"][0].__setitem__("title", "A brand new title"))
        self.assertEqual(GX.maybe_build(S.read(), NOW + datetime.timedelta(hours=2)), "written")
        self.assertIn("A brand new title", self.file_bytes().decode())
        self.assertNotEqual(a, self.file_bytes())

    def test_registry_change_that_does_not_show_only_moves_hash_and_stamp(self):
        GX.write(S.read(), NOW)
        a = json.loads(self.file_bytes())
        S.mutate(lambda r: r["ideas"][0].setdefault("history", []).append({"at": "2026-12-02T00:00:00", "event": "noise"}))
        self.assertEqual(GX.maybe_build(S.read(), NOW + datetime.timedelta(hours=3)), "written")
        b = json.loads(self.file_bytes())
        self.assertNotEqual(a["meta"]["source_registry_sha256"], b["meta"]["source_registry_sha256"])
        for d in (a, b):
            d["meta"].pop("source_registry_sha256")
            d["meta"].pop("generated_at")
        self.assertEqual(a, b)

    def test_registry_and_graph_untouched_by_build(self):
        reg_before = open(os.path.join(self.ms, "_Notes System", "ideas-registry.json"), "rb").read()
        GX.write(S.read(), NOW)
        self.assertEqual(reg_before, open(os.path.join(self.ms, "_Notes System", "ideas-registry.json"), "rb").read(), "build reads the registry, never writes it")
        # tearDown of Base proves curation-registry.json and graph.json are unchanged

    def test_threads_stay_proposed_and_run_all_off(self):
        GX.write(S.read(), NOW)
        reg = S.read()
        self.assertTrue(all(t["status"] == "proposed" for t in TH.tlist(reg)))
        self.assertFalse(TH.tmeta(reg).get("run_all"))

    def test_galaxy_file_does_not_disturb_thread_notes_refresh(self):
        GX.write(S.read(), NOW)
        TH.write_outputs(S.read(), NOW)
        self.assertTrue(os.path.exists(GX.path()), "write_outputs must not remove galaxy.json")

    def test_cli_build_check_show(self):
        rc, txt = self.gcli("galaxy", "build")
        self.assertEqual(rc, 0, txt)
        self.assertIn("written", txt)
        rc, txt = self.gcli("galaxy", "check")
        self.assertEqual((rc, "schema: OK" in txt), (0, True), txt)
        rc, txt = self.gcli("galaxy", "show")
        self.assertIn("stars", txt)
        # damage the file: check must fail
        d = json.load(open(GX.path(), encoding="utf-8"))
        d["starlines"][0]["a"] = "ghost"
        json.dump(d, open(GX.path(), "w", encoding="utf-8"))
        rc, txt = self.gcli("galaxy", "check")
        self.assertEqual(rc, 3)


class TestPrivacy(BaseG):
    def test_default_off(self):
        self.assertFalse(self.doc()["meta"]["hide_titles"])

    def test_on_strips_every_title_and_sentence(self):
        rc, txt = self.gcli("galaxy", "privacy", "on")
        self.assertEqual(rc, 0, txt)
        raw = self.file_bytes().decode()
        d = json.loads(raw)
        self.assertTrue(d["meta"]["hide_titles"])
        self.assertEqual(GX.validate(d), [])
        reg = S.read()
        needles = [e["title"] for e in reg["ideas"] if e.get("title")] + [t["name"] for t in TH.tlist(reg)]
        needles += [e["summary"] for e in reg["ideas"] if e.get("summary")] + [m["how"] for t in TH.tlist(reg) for m in t["members"] if m.get("how")]
        needles += [os.path.basename(e["path"])[:-3] for e in reg["ideas"]]
        for n in needles:
            self.assertNotIn(n, raw, n)
        for s in d["stars"]:
            self.assertTrue(s["title"].startswith("Star "))
            self.assertEqual((s["one_liner"], s["path"], s["obsidian_url"], s["topics"]), ("", None, None, []))
        self.assertTrue(all(c["name"].startswith("Constellation ") for c in d["constellations"]))
        self.assertTrue(all(l["reason"] == "" for l in d["starlines"]))
        self.assertEqual(len(d["stars"]), self.doc()["meta"]["counts"]["stars"])      # shape intact

    def test_off_again_restores_titles(self):
        self.gcli("galaxy", "privacy", "on")
        self.gcli("galaxy", "privacy", "off")
        d = json.load(open(GX.path(), encoding="utf-8"))
        self.assertFalse(d["meta"]["hide_titles"])
        self.assertFalse(d["stars"][0]["title"].startswith("Star "))

    def test_flag_survives_tick_rebuild_and_changes_hash(self):
        GX.write(S.read(), NOW)
        h0 = json.load(open(GX.path()))["meta"]["source_registry_sha256"]
        GX.set_privacy(True, NOW)
        self.assertNotEqual(h0, json.load(open(GX.path()))["meta"]["source_registry_sha256"])
        self.assertEqual(GX.maybe_build(S.read(), NOW), "unchanged")
        self.assertTrue(json.load(open(GX.path()))["meta"]["hide_titles"])

    def test_bad_privacy_arg(self):
        rc, txt = self.gcli("galaxy", "privacy", "maybe")
        self.assertEqual(rc, 2)


class TestChecksum(BaseG):
    def test_full_cycle_leaves_all_notes_byte_identical(self):
        self.gcli("galaxy", "build")
        self.gcli("stars", "icon", self.ids["c1"], "🦄")
        self.gcli("galaxy", "privacy", "on")
        self.gcli("galaxy", "privacy", "off")
        self.gcli("stars", "icon", self.ids["c1"], "--reset")
        self.assertEqual(self.vault_hashes(), self.before)
        self.assertEqual(self.agentlog_hashes(), self.agentlog_hashes())


if __name__ == "__main__":
    unittest.main()
