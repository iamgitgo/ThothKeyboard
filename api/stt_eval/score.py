"""python score.py res_*.jsonl -> word accuracy table per model x approach x voice group, plus latency."""
import json, re, sys, collections

def norm(s):
    s = s.lower().replace("’", "'")
    s = re.sub(r"[^a-z0-9\s]", " ", s)
    return s.split()

def key(w):
    """lenient roman-Hinglish spelling key: accha~acha, hain~hai~hein, ee~i, oo~u, v~w, ph~f, aa~a"""
    w = re.sub(r"(.)\1+", r"\1", w)
    for a, b in (("aa", "a"), ("ee", "i"), ("oo", "u"), ("ei", "ai"), ("ph", "f"), ("w", "v"), ("z", "j"), ("kh", "k"), ("ch", "c"), ("ck", "k")):
        w = w.replace(a, b)
    w = re.sub(r"[aeiou]+$", lambda m: "a" if m.group(0) else "", w) if len(w) > 3 else w
    w = re.sub(r"n$", "", w) if len(w) > 3 else w
    w = re.sub(r"h$", "", w) if len(w) > 2 else w
    return w

def lev(a, b, eq):
    d = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        p, d[0] = d[0], i
        for j in range(1, len(b) + 1):
            c = d[j]
            d[j] = min(d[j] + 1, d[j - 1] + 1, p + (0 if eq(a[i - 1], b[j - 1]) else 1))
            p = c
    return d[len(b)]

rows = []
for f in sys.argv[1:]:
    rows += [json.loads(l) for l in open(f)]
agg = collections.defaultdict(lambda: [0, 0, 0, 0.0, 0, 0])  # words, strict errs, lenient errs, sec, n, exact-lenient sentences
for r in rows:
    ref, hyp = norm(r["ref"]), norm(r["hyp"])
    e1 = lev(ref, hyp, lambda x, y: x == y)
    e2 = lev(ref, hyp, lambda x, y: key(x) == key(y))
    for grp in (r["voice"], "ALL", "ALL_ROMAN_VOICES" if r["voice"].endswith("_rom") else "LEKHA_HI_VOICE"):
        a = agg[(r["model"].split("/")[-1][-28:], r["ap"], grp)]
        a[0] += len(ref); a[1] += e1; a[2] += e2; a[3] += r["sec"]; a[4] += 1; a[5] += (e2 == 0)
print(f"{'model':28} {'approach':14} {'group':18} {'strictAcc':>9} {'lenientAcc':>10} {'perfect':>8} {'avg s':>6}")
for k in sorted(agg):
    w, e1, e2, sec, n, ex = agg[k]
    print(f"{k[0]:28} {k[1]:14} {k[2]:18} {100*(1-e1/w):8.1f}% {100*(1-e2/w):9.1f}% {ex:3d}/{n:<4d} {sec/n:6.2f}")
dev = sum(1 for r in rows if r["raw_has_dev"])
print("raw outputs containing Devanagari before the guard:", dev, "of", len(rows))
print("after guard Devanagari leaks:", sum(1 for r in rows if re.search("[\u0900-\u097F]", r["hyp"])))
