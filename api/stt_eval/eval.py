"""Hinglish STT eval (11-29). Run inside api/stt_eval with the Isha venv python:
  bash gen_audio.sh                       # macOS say -> wav/ (TTS, NOT human voices; wav/ is git-ignored)
  python eval.py MODEL_DIR OUT.jsonl [A_en_prompt,B_hi_translit,C_hi_prompt,D_auto_prompt]
  python3 score.py OUT.jsonl ...          # word accuracy per approach / voice + latency
Results files hold transcripts of synthetic test sentences only (no personal speech)."""
import glob, json, os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import stt_roman
from faster_whisper import WhisperModel

model_id, out = sys.argv[1], sys.argv[2]
approaches = sys.argv[3].split(",") if len(sys.argv) > 3 else ["A_en_prompt", "B_hi_translit", "C_hi_prompt", "D_auto_prompt"]
PROMPT = "Haan bhai, main theek hoon. Aap batao, kya haal hai? Order kal tak aa jayega, tension mat lo."
t0 = time.time()
m = WhisperModel(model_id, device="cpu", compute_type="int8", cpu_threads=8)
load_s = time.time() - t0
sents = {}
for line in open("sentences.tsv", encoding="utf-8"):
    p = line.rstrip("\n").split("\t")
    if len(p) >= 2:
        sents[p[0]] = p[1]

def run(path, ap):
    kw = dict(beam_size=5, temperature=0.0, condition_on_previous_text=False, vad_filter=False)
    if ap == "A_en_prompt": kw.update(language="en", initial_prompt=PROMPT)
    elif ap == "B_hi_translit": kw.update(language="hi")
    elif ap == "C_hi_prompt": kw.update(language="hi", initial_prompt=PROMPT)
    elif ap == "D_auto_prompt": kw.update(language=None, initial_prompt=PROMPT)
    t = time.time()
    segs, info = m.transcribe(path, **kw)
    txt = " ".join(s.text.strip() for s in segs).strip()
    dt = time.time() - t
    return txt, dt, info.language

# warm-up
m.transcribe("wav/s01__lekha_dev.wav", language="en")[0].__next__() if False else list(m.transcribe("wav/s01__lekha_dev.wav", language="en")[0])
with open(out, "w") as f:
    for path in sorted(glob.glob("wav/*.wav")):
        sid, voice = os.path.basename(path)[:-4].split("__")
        for ap in approaches:
            raw, dt, lang = run(path, ap)
            guarded = stt_roman.guard(raw)
            f.write(json.dumps(dict(model=model_id, ap=ap, sid=sid, voice=voice, ref=sents[sid], raw_has_dev=stt_roman.contains_dev(raw),
                                    raw=raw, hyp=guarded, sec=round(dt, 3), lang=lang, load_s=round(load_s, 2)), ensure_ascii=False) + "\n")
            f.flush()
print("done", model_id, "load_s", round(load_s, 2))
