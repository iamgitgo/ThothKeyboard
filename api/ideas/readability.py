"""Readability CHECK for the generated idea notes (Phase 9). Stdlib only, deterministic.

Reports for one note: average sentence length, longest sentence, the share of words that are NOT in the common-word list
(common_words.txt = the 3000 most frequent English web words; a few words of our own vocabulary are allowed), the list of those
words (for review), Devanagari characters (must be none) and empty sections (must be none).
Skipped on purpose: front matter, code spans, link targets and link TEXT (those are Amit's own note titles), the small technical
footer lines `_(...)_`, and emoji. Plain bracket explanations count like any other text.
"""
from __future__ import annotations

import os
import re
from collections import Counter

_HERE = os.path.dirname(os.path.abspath(__file__))
OWN_VOCAB = {"constellation", "constellations", "galaxy", "galaxies", "starline", "starlines", "brightness", "hermes", "ai", "obsidian",
             "boss", "twin", "maker", "makers", "bright", "rename", "split"}      # our own approved words (role names, Hermes answers)
DEVA = re.compile(r"[\u0900-\u097F]")
_WORDS = None


def common_words() -> set:
    global _WORDS
    if _WORDS is None:
        with open(os.path.join(_HERE, "common_words.txt"), encoding="utf-8") as f:
            _WORDS = {w.strip() for w in f if w.strip()}
    return _WORDS


def _known(w: str) -> bool:
    cw = common_words()
    if w in cw or w in OWN_VOCAB:
        return True
    for suf, rep in (("ies", "y"), ("es", ""), ("s", ""), ("ed", ""), ("ed", "e"), ("ing", ""), ("ing", "e"), ("ly", ""), ("er", ""), ("est", ""), ("ness", "")):
        if w.endswith(suf) and len(w) > len(suf) + 2:
            base = w[:-len(suf)] + rep
            if base in cw:
                return True
    if len(w) > 3 and w[-1] == "s" and w[-2] == w[-3] and w[:-2] in cw:
        return True
    return False


def prose(text: str, skip_footer: bool = True) -> str:
    """The text a reader has to understand: no front matter, code, links, footers, urls, emoji."""
    t = re.sub(r"\A---\n.*?\n---\n", "", text, flags=re.S)
    t = re.sub(r"```.*?```", " ", t, flags=re.S)
    out = []
    for ln in t.split("\n"):
        s = ln.strip()
        if skip_footer and s.startswith("_(") and s.endswith(")_"):
            continue                                   # small technical footer
        s = re.sub(r"^[>\s]*(\[![\w-]+\][+-]?)?", "", s)          # callout markers
        s = re.sub(r"!?\[\[[^\]]*\]\]", " ", s)
        s = re.sub(r"\[([^\]]*)\]\([^)]*\)", " ", s)             # link text = a note title: not ours to simplify
        s = re.sub(r"`[^`]*`", " ", s)
        s = re.sub(r"https?://\S+|obsidian://\S+", " ", s)
        s = re.sub(r"^\s*(#+|\d+\.|[-*]|\|)\s*", "", s)
        s = s.replace("|", " ").replace("*", "").replace("_", " ")
        out.append(s)
    return "\n".join(out)


def sentences(text: str, skip_footer: bool = True) -> list:
    res = []
    for ln in prose(text, skip_footer).split("\n"):
        for p in re.split(r"(?<=[.!?])\s+|\s[:·—]\s|\s-\s", ln):
            words = re.findall(r"[A-Za-z][A-Za-z'’-]*|\d+", p)
            if words:
                res.append(" ".join(words))
    return res


def empty_sections(text: str) -> list:
    body = re.sub(r"\A---\n.*?\n---\n", "", text, flags=re.S)
    heads = list(re.finditer(r"(?m)^(#{2,4})\s+(.*)$", body))
    bad = []
    for i, h in enumerate(heads):
        end = next((x.start() for x in heads[i + 1:] if len(x.group(1)) <= len(h.group(1))), len(body))      # sub-headings belong to their section
        chunk = body[h.end():end].strip()
        if not chunk:
            bad.append(h.group(2).strip())
    return bad


def check(text: str, skip_footer: bool = True) -> dict:
    sents = sentences(text, skip_footer)
    lens = [len(s.split()) for s in sents]
    words = [w.lower() for s in sents for w in re.findall(r"[A-Za-z]+", re.sub(r"['’][A-Za-z]+", "", s))]    # hyphen splits, 's dropped
    words = [w for w in words if w]
    rare = Counter(w for w in words if not _known(w))
    longest = max(sents, key=lambda s: len(s.split())) if sents else ""
    return {"sentences": len(sents), "words": len(words), "avg_sentence": round(sum(lens) / len(lens), 1) if lens else 0.0,
            "longest": max(lens) if lens else 0, "longest_text": longest,
            "uncommon_share": round(len(list(w for w in words if not _known(w))) / len(words), 3) if words else 0.0,
            "uncommon": sorted(rare), "devanagari": bool(DEVA.search(text)), "empty_sections": empty_sections(text)}


def summary_line(name: str, r: dict) -> str:
    return "%-34s avg sentence %4.1f words | longest %2d | rare words %4.1f%% (%d of %d) | devanagari %s | empty sections %s" % (
        name[:34], r["avg_sentence"], r["longest"], 100 * r["uncommon_share"], round(r["uncommon_share"] * r["words"]), r["words"],
        "YES" if r["devanagari"] else "none", ", ".join(r["empty_sections"]) or "none")


def check_files(paths: list) -> list:
    out = []
    for p in paths:
        with open(p, encoding="utf-8") as f:
            r = check(f.read())
        r["file"] = p
        out.append(r)
    return out
