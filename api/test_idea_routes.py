"""Tests for Idea System Phase 1 (A): POST /v1/idea (idea_routes.py).
Run: cd api && /usr/bin/python3 test_idea_routes.py   (stdlib only; temp MainSync, never the real vault)"""
import datetime, hashlib, http.client, json, os, sys, tempfile, threading, unittest

ROOT = tempfile.mkdtemp()
MS = os.path.join(ROOT, "MainSync")
os.makedirs(os.path.join(MS, "_Notes System"))
os.environ["KB_MAINSYNC"] = MS
os.environ["KB_VAULT"] = os.path.join(ROOT, "agentlog")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keyboard_api as k
import idea_routes as I
from http.server import ThreadingHTTPServer

TOKEN = "t0k3n"
NOW = datetime.datetime(2026, 11, 30, 9, 41, 7)
EXISTING = os.path.join(MS, "Existing Human Note.md")
open(EXISTING, "w").write("# mine\nhands off\n")
CURATION = os.path.join(MS, "_Notes System", "curation-registry.json")
open(CURATION, "w").write('{"version": 40, "notes": []}')


def snapshot():
    out = {}
    for d, _, fs in os.walk(MS):
        for f in fs:
            p = os.path.join(d, f)
            out[os.path.relpath(p, MS)] = hashlib.sha256(open(p, "rb").read()).hexdigest()
    return out


def reg():
    return json.load(open(I.registry_path()))


def inbox_notes():
    d = I.inbox_dir()
    return sorted(f for f in os.listdir(d) if f.startswith("Idea ")) if os.path.isdir(d) else []


class Unit(unittest.TestCase):
    def test_note_is_exact_text_and_registry_has_hash(self):
        text = "Invented idea: lavender candle   with  odd spacing\nsecond line, hinglish kal karenge\n"
        out = I.save("unit-aaaaaaaa-1", text, "keyboard", NOW)
        self.assertEqual(out, {"ok": True, "saved": True, "duplicate": False})
        name = "Idea 2026-11-30 0941.md"
        data = open(os.path.join(I.inbox_dir(), name), "rb").read()
        s = data.decode()
        self.assertTrue(s.startswith("---\ncuration_type: idea\ncreated: 2026-11-30T09:41\nsource: keyboard\n---\n"))
        self.assertTrue(s.endswith(text))  # body byte for byte
        e = [x for x in reg()["ideas"] if x["client_id"] == "unit-aaaaaaaa-1"][0]
        self.assertEqual(e["sha256"], hashlib.sha256(data).hexdigest())
        self.assertEqual(e["state"], "inbox")
        self.assertEqual(e["path"], "_New Notes Inbox/" + name)
        self.assertNotIn("Invented", json.dumps(e))  # registry never holds the text
        self.assertEqual(open(os.path.join(I.inbox_dir(), "README.md")).read(), I.README_TEXT)

    def test_same_minute_never_overwrites(self):
        I.save("unit-bbbbbbbb-1", "one", "app", NOW)
        I.save("unit-bbbbbbbb-2", "two", "app", NOW)
        names = [x["path"] for x in reg()["ideas"] if x["client_id"].startswith("unit-bbbbbbbb")]
        self.assertEqual(len(set(names)), 2)
        self.assertTrue(any(n.endswith("0941 2.md") or n.endswith("0941 3.md") for n in names))

    def test_idempotent_even_if_note_was_moved_by_organizer(self):
        I.save("unit-cccccccc-1", "organizer will move me", "share", NOW)
        p = os.path.join(MS, reg()["ideas"][-1]["path"])
        os.rename(p, p + ".moved")  # simulate Phase 2 moving it away
        n = len(inbox_notes())
        out = I.save("unit-cccccccc-1", "organizer will move me", "share", NOW)
        self.assertTrue(out["duplicate"])
        self.assertEqual(len(inbox_notes()), n)
        os.unlink(p + ".moved")

    def test_validation(self):
        for bad in ("../../etc/passwd", "a/b/c/d/e/f/g/h", "short", "x" * 65, "has space  id", "..%2f..%2fetc", "", None, 12345678):
            with self.assertRaises(I.IdeaError, msg=repr(bad)):
                I.save(bad, "ok text", "app", NOW)
        for bad in ("../x", "other", "", None):
            with self.assertRaises(I.IdeaError):
                I.save("unit-dddddddd-1", "ok", bad, NOW)
        for bad in ("", "   \n\t", None, 5, "a\x00b", "x" * (I.MAX_TEXT + 1)):
            with self.assertRaises(I.IdeaError):
                I.save("unit-dddddddd-2", bad, "app", NOW)
        I.save("unit-dddddddd-3", "x" * I.MAX_TEXT, "app", NOW)  # exactly at the cap is fine

    def test_registry_with_unexpected_shape_is_never_overwritten(self):
        p = I.registry_path()
        good = open(p).read()
        open(p, "w").write('{"something": "else"}')
        n = len(inbox_notes())
        with self.assertRaises(RuntimeError):
            I.save("unit-eeeeeeee-1", "x", "app", NOW)
        self.assertEqual(open(p).read(), '{"something": "else"}')
        self.assertEqual(len(inbox_notes()), n)  # no orphan note
        open(p, "w").write(good)

    def test_threads_same_id_make_one_note(self):
        n = len(inbox_notes())
        res = []
        ts = [threading.Thread(target=lambda: res.append(I.save("unit-ffffffff-1", "race", "app", NOW)["duplicate"])) for _ in range(8)]
        [t.start() for t in ts]; [t.join() for t in ts]
        self.assertEqual(res.count(False), 1)
        self.assertEqual(len(inbox_notes()), n + 1)

    def test_no_temp_files_left_and_only_allowed_paths_written(self):
        for d, _, fs in os.walk(MS):
            for f in fs:
                self.assertFalse(f.endswith(".tmp"), f)
        rels = set(snapshot())
        allowed_prefix = ("_New Notes Inbox/", "_Notes System/ideas-registry.json")
        for r in rels:
            if r in ("Existing Human Note.md", "_Notes System/curation-registry.json"):
                continue
            self.assertTrue(r.startswith(allowed_prefix), r)


class Http(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), k.Handler)
        cls.srv.token = TOKEN
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.port = cls.srv.server_address[1]

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def call(self, method, path, body=None, token=TOKEN, raw=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20)
        h = {"Content-Type": "application/json"}
        if token: h["Authorization"] = f"Bearer {token}"
        if raw is not None:
            data = raw
        else:
            data = json.dumps(body) if isinstance(body, (dict, list)) else body
        c.request(method, path, data, h)
        resp = c.getresponse()
        txt = resp.read()
        try:
            return resp.status, json.loads(txt) if txt else {}
        except ValueError:
            return resp.status, {}

    def test_token_required(self):
        before = snapshot()
        for tok in (None, "nope", ""):
            self.assertEqual(self.call("POST", "/v1/idea", {"id": "http-aaaaaaaa-1", "text": "x"}, token=tok)[0], 401)
        self.assertEqual(snapshot(), before)

    def test_get_is_not_a_thing_and_nothing_is_read_back(self):
        self.assertEqual(self.call("GET", "/v1/idea")[0], 404)
        self.assertEqual(self.call("GET", "/v1/idea?id=http-aaaaaaaa-1")[0], 404)
        st, out = self.call("POST", "/v1/idea", {"id": "http-bbbbbbbb-1", "text": "Invented secret sauce idea", "source": "lock"})
        self.assertEqual((st, set(out)), (200, {"ok", "saved", "duplicate"}))
        self.assertNotIn("Idea 20", json.dumps(out))  # no file names / paths
        self.assertNotIn("secret", json.dumps(out))

    def test_retry_makes_one_note(self):
        n = len(inbox_notes())
        a = self.call("POST", "/v1/idea", {"id": "http-cccccccc-1", "text": "retry me", "source": "app"})
        b = self.call("POST", "/v1/idea", {"id": "http-cccccccc-1", "text": "retry me", "source": "app"})
        self.assertEqual((a[1]["duplicate"], b[1]["duplicate"]), (False, True))
        self.assertEqual(len(inbox_notes()), n + 1)

    def test_path_traversal_and_bad_input(self):
        before = snapshot()
        outside = os.path.join(ROOT, "pwned.md")
        cases = [
            {"id": "../../pwned", "text": "x", "source": "app"},
            {"id": "http-dddddddd-1", "text": "x", "source": "../../pwned"},
            {"id": "http-dddddddd-1/../../../pwned", "text": "x"},
            {"id": "http-dddddddd-1", "text": ""},
            {"id": "http-dddddddd-1", "text": "a\u0000b"},
            {"id": "http-dddddddd-1"},
            {"text": "no id"},
            {"id": ["list"], "text": "x"},
        ]
        for c in cases:
            self.assertEqual(self.call("POST", "/v1/idea", c)[0], 400, c)
        self.assertEqual(self.call("POST", "/v1/idea", raw="not json{")[0], 400)
        self.assertEqual(self.call("POST", "/v1/idea", raw="[1,2]")[0], 400)
        self.assertEqual(snapshot(), before)
        self.assertFalse(os.path.exists(outside))

    def test_size_caps(self):
        before = snapshot()
        self.assertEqual(self.call("POST", "/v1/idea", {"id": "http-eeeeeeee-1", "text": "x" * (I.MAX_TEXT + 1)})[0], 400)
        self.assertEqual(self.call("POST", "/v1/idea", raw=json.dumps({"id": "http-eeeeeeee-1", "text": "x" * (I.MAX_BODY + 10)}))[0], 413)
        self.assertEqual(snapshot(), before)
        self.assertEqual(self.call("POST", "/v1/idea", {"id": "http-eeeeeeee-2", "text": "x" * I.MAX_TEXT})[0], 200)

    def test_existing_notes_untouched(self):
        self.call("POST", "/v1/idea", {"id": "http-ffffffff-1", "text": "another invented thing"})
        self.assertEqual(open(EXISTING).read(), "# mine\nhands off\n")
        self.assertEqual(open(CURATION).read(), '{"version": 40, "notes": []}')

    def test_unicode_roundtrip(self):
        t = "Idea: ek naya perfume — \u00e9clat \u2728 kal baat karenge"
        self.assertEqual(self.call("POST", "/v1/idea", {"id": "http-gggggggg-1", "text": t})[0], 200)
        p = os.path.join(MS, [x for x in reg()["ideas"] if x["client_id"] == "http-gggggggg-1"][0]["path"])
        self.assertTrue(open(p, encoding="utf-8").read().endswith(t + "\n"))


if __name__ == "__main__":
    unittest.main(verbosity=1)
