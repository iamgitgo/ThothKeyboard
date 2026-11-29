"""Tests for Thoth F: capture / remind / project note / vault search / OCR routes (obsidian_routes.py).
Run: cd api && /usr/bin/python3 test_obsidian_routes.py   (stdlib only; temp vault, fake `hermes` and fake OCR binary)"""
import contextlib, datetime, http.client, io, json, os, socket, stat, sys, tempfile, threading, unittest

ROOT = tempfile.mkdtemp()
VAULT = os.path.join(ROOT, "vault")
os.makedirs(VAULT)
os.environ["KB_VAULT"] = VAULT
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keyboard_api as k
import mac_routes as M
import obsidian_routes as O
from http.server import ThreadingHTTPServer

TOKEN = "t0k3n"
NOW = datetime.datetime(2026, 11, 29, 15, 0)  # a Sunday


def w(rel, text):
    p = os.path.join(VAULT, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    open(p, "w", encoding="utf-8").write(text)
    return p


def r(rel):
    return open(os.path.join(VAULT, rel), encoding="utf-8").read()


FAKE_HERMES = os.path.join(ROOT, "fake-hermes.sh")
CALLS = os.path.join(ROOT, "hermes-calls.txt")
open(FAKE_HERMES, "w").write(f'#!/bin/bash\necho "$@" >> "{CALLS}"\nif [ -n "$FAKE_FAIL" ]; then exit 1; fi\necho "Created job: abc123def456"\n')
os.chmod(FAKE_HERMES, 0o755)
O.HERMES_BIN = FAKE_HERMES
O.SCRIPTS_DIR = os.path.join(ROOT, "scripts")


def hermes_calls():
    return open(CALLS).read().splitlines() if os.path.exists(CALLS) else []


class Remind(unittest.TestCase):
    def p(self, s):
        return O.parse_remind(s, NOW)

    def test_basic_time_today(self):
        x = self.p("remind me 5pm call Rahul")
        self.assertEqual(x["when"], datetime.datetime(2026, 11, 29, 17, 0))
        self.assertEqual(x["what"], "call Rahul")
        self.assertEqual(x["human"], "Today 5:00 PM")

    def test_tomorrow_and_hinglish(self):
        self.assertEqual(self.p("remind me tomorrow 9am email Stella")["when"], datetime.datetime(2026, 11, 30, 9, 0))
        self.assertEqual(self.p("remind me kal 10:30 am meeting")["when"], datetime.datetime(2026, 11, 30, 10, 30))
        self.assertEqual(self.p("remind me parso 4pm pay")["when"], datetime.datetime(2026, 12, 1, 16, 0))
        self.assertEqual(self.p("remind me kal 10:30 am meeting")["what"], "meeting")

    def test_relative(self):
        self.assertEqual(self.p("remind me in 20 minutes check oven")["when"], datetime.datetime(2026, 11, 29, 15, 20))
        self.assertEqual(self.p("remind me in 2 hours call X")["when"], datetime.datetime(2026, 11, 29, 17, 0))
        self.assertEqual(self.p("remind me in an hour stretch")["when"], datetime.datetime(2026, 11, 29, 16, 0))
        x = self.p("remind me in 2 days pack boxes")
        self.assertEqual(x["when"], datetime.datetime(2026, 12, 1, 9, 0)); self.assertEqual(x["what"], "pack boxes")

    def test_weekday(self):
        self.assertEqual(self.p("remind me friday 3pm ship samples")["when"], datetime.datetime(2026, 12, 4, 15, 0))
        self.assertEqual(self.p("remind me next monday call dad")["when"], datetime.datetime(2026, 11, 30, 9, 0))
        # said on a Sunday for Sunday: today if still ahead, else next week
        self.assertEqual(self.p("remind me sunday 6pm dinner")["when"], datetime.datetime(2026, 11, 29, 18, 0))
        self.assertEqual(self.p("remind me sunday 1pm lunch")["when"], datetime.datetime(2026, 12, 6, 13, 0))

    def test_dates(self):
        self.assertEqual(self.p("remind me on Dec 5 pay invoice")["when"], datetime.datetime(2026, 12, 5, 9, 0))
        self.assertEqual(self.p("remind me 5 Dec 2pm pay invoice")["when"], datetime.datetime(2026, 12, 5, 14, 0))
        self.assertEqual(self.p("remind me 12/24 buy gift")["when"], datetime.datetime(2026, 12, 24, 9, 0))
        self.assertEqual(self.p("remind me 2026-12-07 4pm sign")["when"], datetime.datetime(2026, 12, 7, 16, 0))
        # a past month/day means next year
        self.assertEqual(self.p("remind me on Jan 3 renew")["when"], datetime.datetime(2027, 1, 3, 9, 0))

    def test_clock_forms(self):
        self.assertEqual(self.p("remind me 17:45 call")["when"], datetime.datetime(2026, 11, 29, 17, 45))
        self.assertEqual(self.p("remind me at 5 call X")["when"], datetime.datetime(2026, 11, 29, 17, 0))  # bare 5 at 3 pm = 5 pm
        self.assertEqual(self.p("remind me tomorrow at 5 call X")["when"], datetime.datetime(2026, 11, 30, 17, 0))
        self.assertEqual(self.p("remind me tomorrow noon lunch")["when"], datetime.datetime(2026, 11, 30, 12, 0))
        self.assertEqual(self.p("remind me tonight water plants")["when"], datetime.datetime(2026, 11, 29, 20, 0))
        self.assertEqual(self.p("remind me tomorrow morning gym")["when"], datetime.datetime(2026, 11, 30, 9, 0))
        # an earlier clock time today rolls to tomorrow
        self.assertEqual(self.p("remind me 2pm call X")["when"], datetime.datetime(2026, 11, 30, 14, 0))

    def test_what_is_clean(self):
        self.assertEqual(self.p("Remind me to call <b>Rahul</b> %% at 6pm")["what"], "call bRahul/b %")
        self.assertEqual(self.p("remind me at 6pm to call Rahul")["what"], "call Rahul")
        self.assertEqual(self.p("remind 7pm: send quote")["what"], "send quote")

    def test_errors(self):
        for bad, frag in (("remind me to call mom", "time"), ("remind me 5pm", "What"), ("", "Type"),
                          ("remind me in 0 minutes x", "passed"), ("remind me on Feb 31 x", "exist"),
                          ("remind me 13pm call", "hour"), ("remind me 2025-01-01 3pm x", "passed"),
                          ("remind me 2030-01-01 3pm x", "far"), ("x" * 500, "Too long")):
            with self.assertRaises(O.RemindError) as cm:
                self.p(bad)
            self.assertIn(frag, str(cm.exception), bad)

    def test_create_makes_one_plain_script_and_one_job(self):
        n = len(hermes_calls())
        out = O.create_reminder("remind me 5pm call 'Rahul' $(touch /tmp/pwn); `id`", NOW)
        self.assertEqual(len(hermes_calls()), n + 1)
        call = hermes_calls()[-1]
        self.assertIn("-p default cron create 2026-11-29T17:00:00", call)
        self.assertIn("--deliver telegram --no-agent --script thoth-remind-", call)
        self.assertEqual(out["id"], "abc123def456"); self.assertEqual(out["human"], "Today 5:00 PM")
        name = call.split("--script ")[1].strip()
        p = os.path.join(O.SCRIPTS_DIR, name)
        body = open(p).read()
        self.assertEqual(stat.S_IMODE(os.stat(p).st_mode), 0o700)
        # the text is shell-quoted: it can only ever be an argument of echo
        import subprocess
        printed = subprocess.run(["/bin/bash", p], capture_output=True, text=True).stdout
        self.assertEqual(printed.strip(), "Reminder: call 'Rahul' $(touch /tmp/pwn); `id`")
        self.assertFalse(os.path.exists("/tmp/pwn"))

    def test_create_failure_removes_script(self):
        before = set(os.listdir(O.SCRIPTS_DIR)) if os.path.isdir(O.SCRIPTS_DIR) else set()
        os.environ["FAKE_FAIL"] = "1"
        try:
            with self.assertRaises(Exception):
                O.create_reminder("remind me 6pm x", NOW)
        finally:
            del os.environ["FAKE_FAIL"]
        self.assertEqual(set(os.listdir(O.SCRIPTS_DIR)), before)

    def test_create_rejects_bad_text_without_calling_hermes(self):
        n = len(hermes_calls())
        with self.assertRaises(O.RemindError):
            O.create_reminder("remind me call mom", NOW)
        self.assertEqual(len(hermes_calls()), n)


class Capture(unittest.TestCase):
    def test_tags_and_frontmatter(self):
        out = O.capture("Try a gift box in blue #Idea #buy-list <script>x</script> %% end", ["task", "#idea", "bad tag!", "9x"], NOW)
        self.assertEqual(out["tags"], ["task", "idea", "badtag", "buy-list"])
        body = open(os.path.join(O.capture_dir(), out["file"])).read()
        self.assertIn("tags: [task, idea, badtag, buy-list]", body)
        self.assertIn("status: inbox", body)
        self.assertNotIn("<", body); self.assertNotIn(">", body); self.assertNotIn("%%", body)
        self.assertTrue(out["file"].startswith("2026-11-29 150000 "))

    def test_never_overwrites(self):
        a = O.capture("same second", [], NOW); b = O.capture("same second", [], NOW)
        self.assertNotEqual(a["file"], b["file"])
        self.assertEqual(len([f for f in os.listdir(O.capture_dir()) if "same-second" in f]), 2)

    def test_limits(self):
        with self.assertRaises(ValueError): O.capture("   ", [], NOW)
        with self.assertRaises(ValueError): O.capture("x" * (M.MAX_TEXT + 1), [], NOW)
        self.assertEqual(len(O.clean_tags(["a1", "b2", "c3", "d4", "e5", "f6", "g7", "h8"])), O.MAX_TAGS)
        self.assertEqual(O.clean_tags("notalist"), [])

    def test_only_writes_inside_inbox(self):
        before = {os.path.join(dp, f) for dp, _, fs in os.walk(VAULT) for f in fs}
        O.capture("hello ../../etc/passwd #x", ["../../evil"], NOW)
        new = {os.path.join(dp, f) for dp, _, fs in os.walk(VAULT) for f in fs} - before
        self.assertEqual(len(new), 1)
        self.assertTrue(list(new)[0].startswith(os.path.realpath(O.capture_dir()) + os.sep) or list(new)[0].startswith(O.capture_dir() + os.sep))


PROJ_PAGE = "# Film Lab\n\nSome text\n\n## Next\n- one\n"
w("Projects/_Projects.md", """---
title: Projects
---
| Project | Status | Page |
| :--- | :--- | :--- |
| **Film Lab** (AI short-film workflow) | live | [[Projects/Film Lab]] |
| **Mon Fragrance** (flagship) | audit | [[Projects/Mon Fragrance]] |
| **Ghost** | none | [[Projects/Ghost Page]] |
| **Evil** | x | [[Projects/../Secret]] |
| **Evil2** | x | [[Projects/sub/Deep]] |
| **Dup** | x | [[Projects/Film Lab|again]] |
""")
w("Projects/Film Lab.md", PROJ_PAGE)
w("Projects/Mon Fragrance.md", "# Mon\n\n## From keyboard\n- 2026-11-01 10:00 - old line\n")
w("Projects/NotListed.md", "# Not listed\n")
w("Secret.md", "top secret\n")
w("Projects/sub/Deep.md", "deep\n")


class Projects(unittest.TestCase):
    def setUp(self):
        w("Projects/Film Lab.md", PROJ_PAGE)
        w("Projects/Mon Fragrance.md", "# Mon\n\n## From keyboard\n- 2026-11-01 10:00 - old line\n")

    def test_list_only_real_listed_safe_pages(self):
        got = O.project_list()
        self.assertEqual([p["id"] for p in got], ["Film Lab", "Mon Fragrance"])
        self.assertEqual(got[0]["name"], "Film Lab")

    def test_append_adds_heading_when_last_heading_is_other(self):
        before = r("Projects/Film Lab.md")
        O.project_note("Film Lab", "Check <b>lens</b> list", NOW)
        after = r("Projects/Film Lab.md")
        self.assertTrue(after.startswith(before))  # every earlier byte untouched
        self.assertEqual(after[len(before):], "\n## From keyboard\n- 2026-11-29 15:00 - Check blens/b list\n")

    def test_append_under_existing_trailing_heading(self):
        before = r("Projects/Mon Fragrance.md")
        O.project_note("Mon Fragrance", "second line", NOW)
        after = r("Projects/Mon Fragrance.md")
        self.assertTrue(after.startswith(before))
        self.assertEqual(after[len(before):], "- 2026-11-29 15:00 - second line\n")
        self.assertEqual(after.count("## From keyboard"), 1)

    def test_no_trailing_newline_page(self):
        w("Projects/Mon Fragrance.md", "# Mon\n\nlast line without newline")
        O.project_note("Mon Fragrance", "x1", NOW)
        self.assertIn("last line without newline\n\n## From keyboard\n- 2026-11-29 15:00 - x1\n", r("Projects/Mon Fragrance.md"))

    def test_rejects_unlisted_traversal_and_weird_ids(self):
        sec = r("Secret.md"); nl = r("Projects/NotListed.md")
        for bad in ("NotListed", "../Secret", "Film Lab/../../Secret", "Projects/Film Lab", "_Projects", "/etc/passwd",
                    "Ghost Page", "sub/Deep", "..", "", ".hidden", "Film Lab\0", "Film%20Lab", None, 5):
            with self.assertRaises(ValueError, msg=repr(bad)):
                O.project_note(bad, "x", NOW)
        self.assertEqual(r("Secret.md"), sec); self.assertEqual(r("Projects/NotListed.md"), nl)
        self.assertEqual(r("Projects/_Projects.md").count("From keyboard"), 0)

    def test_symlinked_page_refused(self):
        outside = os.path.join(ROOT, "outside.md"); open(outside, "w").write("outside\n")
        link = os.path.join(VAULT, "Projects", "Linked.md")
        if not os.path.lexists(link): os.symlink(outside, link)
        w("Projects/_Projects.md", r("Projects/_Projects.md") + "| **Linked** | x | [[Projects/Linked]] |\n")
        with self.assertRaises(ValueError): O.project_note("Linked", "x", NOW)
        self.assertEqual(open(outside).read(), "outside\n")

    def test_empty_text(self):
        with self.assertRaises(ValueError): O.project_note("Film Lab", "  ", NOW)


w("Projects/Film Lab Files/Plan.md", "---\nsensitivity: internal\n---\n# Plan\n\nThe lens kit and lighting plan live here.\n")
w("Notes/Lens Kit.md", "# Lens Kit\n\nFour prime lenses for the film.\n")
w("Notes/Cool.md", "alpha\n")
w("Other/Cool.md", "beta\n")
w("MainSync/Hidden Lens.md", "lens secrets\n")
w("Bot Notes/Deva/Queue.md", "lens queue line\n")
w("Notes/Confidential Lens.md", "---\nsensitivity: confidential\n---\nlens confidential\n")
w("Notes/Keys.md", "# Keys\n\nThe lens vendor password is hunter2\n")
w("Notes/Long.md", "# Long\n\n" + "lorem " * 400 + "lensword " + "ipsum " * 400 + "\nsecond paragraph line\n")
w(".obsidian/plugins/x.md", "lens config\n")


class Search(unittest.TestCase):
    def test_title_then_content(self):
        res = O.vault_search("lens")["items"]
        titles = [x["title"] for x in res]
        self.assertEqual(titles[0], "Lens Kit")  # title match first
        self.assertIn("Plan", titles)             # content match
        self.assertEqual(res[0]["link"], "[[Lens Kit]]")
        self.assertEqual(res[0]["path"], "Notes/Lens Kit.md")

    def test_excluded_areas_and_private_notes(self):
        paths = " ".join(x["path"] for x in O.vault_search("lens")["items"])
        for bad in ("MainSync", "Bot Notes", ".obsidian", "Confidential"):
            self.assertNotIn(bad, paths)

    def test_secret_looking_line_hidden_and_snippet_is_one_short_line(self):
        res = O.vault_search("vendor")["items"]
        self.assertEqual(res[0]["snippet"], "(hidden)")
        for x in O.vault_search("lensword")["items"] + O.vault_search("lens")["items"]:
            self.assertLessEqual(len(x["snippet"]), O.SNIPPET_MAX); self.assertNotIn("\n", x["snippet"])
            self.assertEqual(set(x), {"title", "path", "link", "snippet"})  # never note contents

    def test_duplicate_titles_get_a_path_link(self):
        res = O.vault_search("cool")["items"]
        self.assertEqual(sorted(x["link"] for x in res), ["[[Notes/Cool]]", "[[Other/Cool]]"])

    def test_query_rules(self):
        for bad in ("", "a", "  ", None):
            with self.assertRaises(ValueError): O.vault_search(bad)
        self.assertEqual(O.clean_query("[[Film]]  Lab\n\x00x"), "Film Lab x")
        self.assertEqual(len(O.clean_query("z" * 500)), O.Q_MAX)

    def test_flag_like_queries_are_plain_text(self):
        for q in ("--files", "-e foo", "--pre=/bin/sh", "$(id)", "((", "[a-z]+", "**zz"):
            self.assertEqual(O.vault_search(q)["items"], [], q)  # never an error, never an option to ripgrep

    def test_limit(self):
        for i in range(15): w(f"Many/zzmany {i}.md", "zzmany\n")
        self.assertEqual(len(O.vault_search("zzmany")["items"]), O.MAX_RESULTS)

    def test_read_only(self):
        snap = {os.path.join(dp, f): os.path.getmtime(os.path.join(dp, f)) for dp, _, fs in os.walk(VAULT) for f in fs}
        O.vault_search("lens"); O.project_list()
        snap2 = {os.path.join(dp, f): os.path.getmtime(os.path.join(dp, f)) for dp, _, fs in os.walk(VAULT) for f in fs}
        self.assertEqual(snap, snap2)


class Ocr(unittest.TestCase):
    def test_magic_and_caps(self):
        self.assertEqual(O.image_kind(b"\xff\xd8\xff\xe0abc"), "jpeg")
        self.assertEqual(O.image_kind(b"\x89PNG\r\n\x1a\nrest"), "png")
        self.assertIsNone(O.image_kind(b"GIF89a"))
        with self.assertRaises(ValueError): O.ocr_text(b"")
        with self.assertRaises(ValueError): O.ocr_text(b"not an image")
        with self.assertRaises(ValueError): O.ocr_text(b"\xff\xd8\xff" + b"0" * O.OCR_MAX_BODY)

    def test_with_fake_binary_and_devanagari_guard(self):
        fake = os.path.join(ROOT, "fake-ocr.sh")
        open(fake, "w").write("#!/bin/bash\ncat >/dev/null\nprintf 'Invoice 12\\n\\xe0\\xa4\\x95\\xe0\\xa4\\xb2 shaam'\n"); os.chmod(fake, 0o755)
        old = O.OCR_BIN; O.OCR_BIN = fake
        try:
            t = O.ocr_text(b"\xff\xd8\xff\xe0" + b"0" * 50)
        finally:
            O.OCR_BIN = old
        self.assertIn("Invoice 12", t)
        self.assertFalse(any("\u0900" <= c <= "\u097f" for c in t))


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

    def call(self, method, path, body=None, token=TOKEN, ctype="application/json"):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20)
        h = {"Content-Type": ctype}
        if token: h["Authorization"] = f"Bearer {token}"
        if isinstance(body, (dict, list)): body = json.dumps(body)
        c.request(method, path, body, h)
        resp = c.getresponse()
        raw = resp.read()
        return resp.status, json.loads(raw) if raw else {}

    def test_every_route_needs_the_token(self):
        n = len(hermes_calls()); files = len(os.listdir(O.capture_dir()))
        for path in ("/v1/capture", "/v1/remind", "/v1/project_note", "/v1/vault_search", "/v1/ocr"):
            for tok in (None, "nope"):
                self.assertEqual(self.call("POST", path, {"text": "x", "q": "lens", "confirm": True, "id": "Film Lab"}, token=tok)[0], 401, path)
        for tok in (None, "nope"):
            self.assertEqual(self.call("GET", "/v1/projects", token=tok)[0], 401)
        self.assertEqual(len(hermes_calls()), n); self.assertEqual(len(os.listdir(O.capture_dir())), files)

    def test_remind_parse_creates_nothing_confirm_creates_once(self):
        n = len(hermes_calls())
        st, js = self.call("POST", "/v1/remind", {"text": "remind me tomorrow 9am call Rahul"})
        self.assertEqual(st, 200); self.assertEqual(js["what"], "call Rahul"); self.assertFalse(js["created"])
        self.assertEqual(len(hermes_calls()), n)  # parse step is side-effect free
        self.assertEqual(self.call("POST", "/v1/remind", {"text": "remind me tomorrow 9am call Rahul", "confirm": "true"})[0], 200)  # truthy string is NOT confirm
        self.assertEqual(len(hermes_calls()), n)
        st, js = self.call("POST", "/v1/remind", {"text": "remind me tomorrow 9am call Rahul", "confirm": True})
        self.assertEqual(st, 200); self.assertEqual(js["id"], "abc123def456"); self.assertIn("Reminder set", js["result"])
        self.assertEqual(len(hermes_calls()), n + 1)
        self.assertEqual(self.call("POST", "/v1/remind", {"text": "remind me call mom", "confirm": True})[0], 400)
        self.assertEqual(len(hermes_calls()), n + 1)

    def test_capture_search_projects_over_http(self):
        st, js = self.call("POST", "/v1/capture", {"text": "buy ribbon #buy", "tags": ["task"]})
        self.assertEqual((st, js["tags"]), (200, ["task", "buy"]))
        st, js = self.call("POST", "/v1/vault_search", {"q": "lens"})
        self.assertEqual(st, 200); self.assertGreaterEqual(js["count"], 1)
        st, js = self.call("GET", "/v1/projects")
        self.assertEqual(st, 200); self.assertEqual(js["items"][0]["id"], "Film Lab")
        st, js = self.call("POST", "/v1/project_note", {"id": "../Secret", "text": "x"})
        self.assertEqual(st, 400)

    def test_bad_bodies(self):
        self.assertEqual(self.call("POST", "/v1/capture", "not json")[0], 400)  # parse error is generic, never echoes
        self.assertEqual(self.call("POST", "/v1/capture", [1, 2])[0], 400)
        self.assertEqual(self.call("POST", "/v1/capture", {"text": ""})[0], 400)
        self.assertEqual(self.call("POST", "/v1/vault_search", {"q": "a"})[0], 400)
        s = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        s.sendall(f"POST /v1/capture HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\nContent-Length: 50000\r\n\r\n".encode())
        self.assertIn(b" 400 ", s.recv(4096).split(b"\r\n")[0]); s.close()

    def test_ocr_route(self):
        fake = os.path.join(ROOT, "fake-ocr2.sh")
        open(fake, "w").write("#!/bin/bash\ncat >/dev/null\nprintf 'Hello text'\n"); os.chmod(fake, 0o755)
        old = O.OCR_BIN; O.OCR_BIN = fake
        try:
            self.assertEqual(self.call("POST", "/v1/ocr", b"\xff\xd8\xff\xe0" + b"1" * 100, ctype="image/jpeg"), (200, {"text": "Hello text"}))
            self.assertEqual(self.call("POST", "/v1/ocr", b"GIF89a" + b"1" * 100, ctype="image/gif")[0], 400)
            self.assertEqual(self.call("POST", "/v1/ocr", b"", ctype="image/jpeg")[0], 400)
        finally:
            O.OCR_BIN = old
        s = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        s.sendall((f"POST /v1/ocr HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\nContent-Length: {O.OCR_MAX_BODY + 1}\r\n\r\n").encode() + b"\xff\xd8\xff")
        self.assertIn(b" 413 ", s.recv(4096).split(b"\r\n")[0]); s.close()

    def test_nothing_logged_from_text(self):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            self.call("POST", "/v1/capture", {"text": "supplier price secret-banana-123"})
            self.call("POST", "/v1/vault_search", {"q": "secret-banana-123"})
            self.call("POST", "/v1/remind", {"text": "remind me 5pm secret-banana-123"})
            self.call("POST", "/v1/project_note", {"id": "Film Lab", "text": "secret-banana-123"})
        out = buf.getvalue()
        self.assertNotIn("banana", out); self.assertNotIn("supplier", out)
        for line in out.strip().splitlines():
            self.assertRegex(line, r"^(capture|vault_search|remind|project_note) (200|ERR \w+)$")

    def test_ocr_writes_no_image_file(self):
        before = set(os.listdir(os.environ.get("TMPDIR", "/tmp")))
        fake = os.path.join(ROOT, "fake-ocr3.sh")
        open(fake, "w").write("#!/bin/bash\ncat >/dev/null\nprintf 'x'\n"); os.chmod(fake, 0o755)
        old = O.OCR_BIN; O.OCR_BIN = fake
        try: self.call("POST", "/v1/ocr", b"\xff\xd8\xff\xe0" + b"1" * 100, ctype="image/jpeg")
        finally: O.OCR_BIN = old
        after = set(os.listdir(os.environ.get("TMPDIR", "/tmp")))
        self.assertEqual({f for f in after - before if f.endswith((".jpg", ".jpeg", ".png", ".img"))}, set())


if __name__ == "__main__":
    unittest.main()
