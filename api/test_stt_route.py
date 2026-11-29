"""Tests for POST /v1/stt (Hinglish dictation) and the Devanagari guard.
Run: cd api && /usr/bin/python3 -m unittest test_stt_route   (stdlib only; the Whisper worker is replaced by a fake)"""
import contextlib, http.client, io, json, os, socket, struct, sys, threading, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keyboard_api as k
import stt_roman
import stt_route
from http.server import ThreadingHTTPServer

TOKEN = "t0k3n"


def wav(seconds=1.0, rate=16000, channels=1, bits=16, tag=1, amp=3000):
    n = int(seconds * rate)
    pcm = b"".join(struct.pack("<h", amp if (i // 40) % 2 else -amp) for i in range(n))
    fmt = struct.pack("<HHIIHH", tag, channels, rate, rate * channels * bits // 8, channels * bits // 8, bits)
    return (b"RIFF" + struct.pack("<I", 36 + len(pcm)) + b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt +
            b"data" + struct.pack("<I", len(pcm)) + pcm)


class FakeBackend:
    def __init__(self, text="kal shaam ko milte hain"):
        self.text, self.calls = text, 0

    def transcribe(self, pcm):
        self.calls += 1
        return self.text


class Guard(unittest.TestCase):
    def test_transliterates_hindi(self):
        self.assertEqual(stt_roman.guard("कल शाम को मिलते हैं"), "kal shaam ko milte hain")
        self.assertEqual(stt_roman.guard("मुझे पैसे भेज दो"), "mujhe paise bhej do")

    def test_numerals_become_ascii(self):
        out = stt_roman.guard("आज ५ बजे")
        self.assertIn("5", out); self.assertFalse(stt_roman.contains_dev(out))

    def test_danda_becomes_dot(self):
        self.assertEqual(stt_roman.guard("कल मिलते हैं।"), "kal milte hain.")

    def test_mixed_keeps_roman_words(self):
        out = stt_roman.guard("supplier ko बोल do")
        self.assertEqual(out, "supplier ko bol do")

    def test_unconvertible_is_dropped_never_passed(self):
        for s in ("ॐ", "\u0900\u0904", "ऄ ॡ ॠ", "\u0970\u0971 abc"):
            out = stt_roman.guard(s)
            self.assertFalse(any(0x0900 <= ord(c) <= 0x097F for c in out), s)

    def test_every_devanagari_codepoint_is_handled(self):
        for cp in range(0x0900, 0x0980):
            for s in (chr(cp), f"ab {chr(cp)} cd", f"{chr(0x0915)}{chr(cp)}", f"{chr(cp)}{chr(0x0915)}{chr(cp)}"):
                out = stt_roman.guard(s)
                self.assertFalse(stt_roman.contains_dev(out), hex(cp))
                self.assertTrue(all(ord(c) < 0x250 for c in out), hex(cp))  # nothing but Latin-ish

    def test_other_scripts_dropped(self):
        self.assertEqual(stt_roman.guard("سپلائر کو bol do"), "bol do")  # Urdu script
        self.assertEqual(stt_roman.guard("你好 hello"), "hello")

    def test_accents_folded(self):
        self.assertEqual(stt_roman.strip_non_roman("café naïve"), "cafe naive")

    def test_roman_untouched(self):
        self.assertEqual(stt_roman.guard("yeh bahut accha hai"), "yeh bahut accha hai")

    def test_worker_hallucination_filter(self):
        import stt_worker
        for s in ("Thank you.", "thanks for watching!", "", "you", "ha ha ha ha ha ha ha", "Cough, cough, cough."):
            self.assertTrue(stt_worker.is_hallucination(s), s)
        for s in ("kal shaam ko milte hain", "thank you bhai kal milte hain"):
            self.assertFalse(stt_worker.is_hallucination(s), s)


class WavParse(unittest.TestCase):
    def test_good(self):
        self.assertEqual(len(stt_route.parse_wav(wav(1.0))), 32000)

    def test_rejects(self):
        for bad in (b"", b"RIFF" + b"\0" * 60, wav(1.0, rate=44100), wav(1.0, channels=2), wav(1.0, bits=8),
                    wav(0.05), wav(16.0), b"not audio at all" * 10):
            with self.assertRaises(stt_route.BadAudio):
                stt_route.parse_wav(bad)


class Route(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.backend = FakeBackend()
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), k.Handler)
        cls.srv.token = TOKEN
        cls.srv.stt_backend = cls.backend
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.port = cls.srv.server_address[1]

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def post(self, body, token=TOKEN, path="/v1/stt"):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = {"Content-Type": "audio/wav"}
        if token:
            h["Authorization"] = f"Bearer {token}"
        c.request("POST", path, body, h)
        r = c.getresponse()
        return r.status, json.loads(r.read())

    def test_401_without_or_with_wrong_token_and_backend_untouched(self):
        n = self.backend.calls
        self.assertEqual(self.post(wav(), token=None)[0], 401)
        self.assertEqual(self.post(wav(), token="nope")[0], 401)
        self.assertEqual(self.backend.calls, n)

    def test_200_roman_text(self):
        self.backend.text = "kal shaam ko milte hain"
        self.assertEqual(self.post(wav()), (200, {"text": "kal shaam ko milte hain"}))

    def test_devanagari_from_backend_never_leaves(self):
        self.backend.text = "कल शाम को मिलते हैं"
        st, js = self.post(wav())
        self.assertEqual((st, js), (200, {"text": "kal shaam ko milte hain"}))
        self.backend.text = "ॐ \u0904"
        st, js = self.post(wav())
        self.assertEqual(st, 200); self.assertFalse(stt_roman.contains_dev(js["text"]))
        self.backend.text = "kal shaam ko milte hain"

    def test_413_oversize_before_reading(self):
        s = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        s.sendall((f"POST /v1/stt HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
                   f"Content-Type: audio/wav\r\nContent-Length: {stt_route.MAX_BODY + 1}\r\n\r\n").encode() + b"RIFF")
        data = s.recv(4096); s.close()
        self.assertTrue(data.startswith(b"HTTP/1.0 413") or data.startswith(b"HTTP/1.1 413"), data[:40])

    def test_413_needs_token_too(self):
        s = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        s.sendall((f"POST /v1/stt HTTP/1.1\r\nHost: x\r\nContent-Length: {stt_route.MAX_BODY + 1}\r\n\r\n").encode())
        data = s.recv(4096); s.close()
        self.assertIn(b" 401 ", data.split(b"\r\n")[0])

    def test_400_bad_audio(self):
        n = self.backend.calls
        self.assertEqual(self.post(b"hello this is not a wav file" * 5)[0], 400)
        self.assertEqual(self.post(wav(1.0, rate=8000))[0], 400)
        self.assertEqual(self.post(wav(20.0))[0], 400)
        self.assertEqual(self.post(b"")[0], 400)
        self.assertEqual(self.backend.calls, n)

    def test_nothing_logged_from_audio_or_text(self):
        self.backend.text = "supplier ko bol do ki sample kal tak bhej de"
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            self.assertEqual(self.post(wav())[0], 200)
        out = buf.getvalue()
        self.assertNotIn("supplier", out); self.assertNotIn("sample", out)
        self.assertRegex(out.strip(), r"^stt 200 \d+ms$")
        self.backend.text = "kal shaam ko milte hain"

    def test_backend_failure_is_502_without_details(self):
        class Boom:
            def transcribe(self, pcm): raise RuntimeError("secret text kal shaam")
        old, self.srv.stt_backend = self.srv.stt_backend, Boom()
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            st, js = self.post(wav())
        self.srv.stt_backend = old
        self.assertEqual((st, js), (502, {"error": "speech unavailable"}))
        self.assertNotIn("secret", buf.getvalue())

    def test_no_audio_file_written(self):
        before = set(os.listdir(os.environ.get("TMPDIR", "/tmp")))
        self.post(wav())
        after = set(os.listdir(os.environ.get("TMPDIR", "/tmp")))
        self.assertEqual({f for f in after - before if f.endswith((".wav", ".pcm", ".raw"))}, set())


if __name__ == "__main__":
    unittest.main()
