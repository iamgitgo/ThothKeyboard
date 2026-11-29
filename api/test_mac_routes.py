import os, sys, tempfile, unittest, datetime
d = tempfile.mkdtemp()
os.environ["KB_VAULT"] = d
os.makedirs(os.path.join(d, "Bot Notes", "Hermes"))
open(os.path.join(d, "Bot Notes", "Hermes", "Queue.md"), "w").write("%% header %%\n\n")
open(os.path.join(d, "Open Loops.md"), "w").write("# Open Loops\n\n## OPEN\n| a |\n\n## \u23f3 QUEUED \u2014 x\n+\n")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__))))
import mac_routes as m
NOW = datetime.datetime(2026, 11, 28, 17, 0)


class T(unittest.TestCase):
    def test_hermes(self):
        m.send_text("hermes", "call  Rahul\nabout   boxes", NOW)
        self.assertIn("- [ ] Q From keyboard 2026-11-28 17:00: call Rahul about boxes\n", open(m.HERMES_QUEUE).read())

    def test_hermes_plain_text_only(self):
        m.send_text("hermes", "fix <b>this</b> %% x > y", NOW)
        line = open(m.HERMES_QUEUE).read().splitlines()[-1]
        self.assertNotIn("<", line); self.assertNotIn(">", line); self.assertNotIn("%%", line)
        self.assertTrue(line.endswith("fix bthis/b % x y"))

    def test_loop_twice(self):
        m.send_text("loop", "idea one", NOW); m.send_text("loop", "idea two", NOW)
        b = open(m.OPEN_LOOPS).read()
        self.assertEqual(b.count("Keyboard intake"), 1)
        self.assertLess(b.index("idea two"), b.index("idea one"))
        self.assertLess(b.index("idea one"), b.index("QUEUED"))

    def test_vault(self):
        m.send_text("vault", "note body", NOW)
        f = os.listdir(m.CAPTURE_DIR)[0]
        self.assertIn("note body", open(os.path.join(m.CAPTURE_DIR, f)).read())

    def test_bad(self):
        with self.assertRaises(ValueError): m.send_text("hermes", "  ", NOW)
        with self.assertRaises(ValueError): m.send_text("nope", "x", NOW)
        with self.assertRaises(ValueError): m.action("rm")

    def test_clip_dedupe(self):
        m.clip_push("a", False); m.clip_push("b", False); m.clip_push("a", False)
        self.assertEqual(m._clips[:2], ["a", "b"])

    def test_queue_open(self):
        bn = os.path.join(d, "Bot Notes", "Deva"); os.makedirs(bn, exist_ok=True)
        open(os.path.join(bn, "Queue.md"), "w").write("%% h %%\n\n- [ ] Q " + "x" * 80 + "\n\n- [x] Q done one\n- [ ] Q Second <b>task</b>\n")
        before = m.queue_open()["count"]
        m.send_text("hermes", "from kb", NOW)
        q = m.queue_open()
        self.assertEqual(q["count"], before + 1)
        self.assertGreaterEqual(q["count"], 3)
        self.assertEqual(len(q["titles"]), 3)
        self.assertTrue(all(len(x) <= m.TITLE_MAX for x in q["titles"]))
        self.assertFalse(any("<" in x for x in q["titles"]))
        self.assertNotIn("done one", " ".join(q["titles"]))

    def test_status_shape(self):
        s = m.status()
        self.assertTrue(s["ok"]); self.assertIsInstance(s["gateway"], bool); self.assertIn("count", s["queue"])


unittest.main()
