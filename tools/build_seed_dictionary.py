#!/usr/bin/env python3
"""Build the personal seed dictionary for Thoth Keyboard (runs on the Mac, once).

Reads ONLY words (never sentences) from Amit's own typed messages in the Hermes state DB
(sources: telegram / desktop / local / cli, role=user), counts them, adds brand/product names,
writes  app/app/src/main/assets/hermes_seed_words.tsv   (word <TAB> weight 60..250).

The output is vocabulary only, stays on this Mac + inside Amit's own APK, and is git-ignored.
Nothing is uploaded anywhere. Re-run any time to refresh.
"""
import math
import os
import re
import sqlite3
import sys
from collections import Counter

DB = os.path.expanduser("~/.hermes/state.db")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "app", "src", "main", "assets", "hermes_seed_words.tsv")
SOURCES = ("telegram", "desktop", "local", "cli")
MIN_COUNT = 3
MAX_WORDS = 6000

# brand / people / product names always included (typed capitalisation kept)
ALWAYS = ["MON", "Mon", "Fragrance", "Aqua", "Holy", "Astral", "Isha", "Hermes", "Tailscale", "PerfumeLion",
          "Chitragupt", "Kris", "Dhev", "McAllen", "Shopify", "WooCommerce", "Obsidian", "Telegram", "Antigravity",
          "Magnific", "Higgsfield", "Pacdora", "Accio", "Gemini", "Claude", "ChatGPT", "HeliBoard", "Thoth Keyboard",
          "Hinglish", "Synology", "Hostinger", "WordPress", "Stripe", "Samsung", "Raga"]

WORD = re.compile(r"[A-Za-z][A-Za-z'\u2019]{1,23}")
SKIP_PREFIX = ("[", "#", "<", "{", "```", "/", "http", "System", "You are", "Kanban")


def main():
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    q = ("SELECT m.content FROM messages m JOIN sessions s ON s.id=m.session_id "
         f"WHERE m.role='user' AND s.source IN ({','.join('?' * len(SOURCES))}) AND length(m.content) < 2000")
    counts = Counter()
    n_msgs = 0
    for (content,) in con.execute(q, SOURCES):
        if not content or content.lstrip().startswith(SKIP_PREFIX):
            continue
        n_msgs += 1
        text = re.sub(r"https?://\S+|\S+@\S+|`[^`]*`|/[\w./-]+", " ", content)
        words = {w.lower().replace("\u2019", "'") for w in WORD.findall(text)}  # once per message
        counts.update(words)
    items = [(w, c) for w, c in counts.items() if c >= MIN_COUNT]
    items.sort(key=lambda x: -x[1])
    items = items[:MAX_WORDS]
    top = items[0][1] if items else 1
    rows = {}
    for w, c in items:
        rows[w] = 60 + int(190 * math.log(c) / math.log(max(top, 2)))
    for b in ALWAYS:
        rows[b] = 250
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        for w, wt in rows.items():
            f.write(f"{w}\t{min(wt, 250)}\n")
    print(f"messages used: {n_msgs}; words written: {len(rows)} -> {os.path.normpath(OUT)}")


if __name__ == "__main__":
    sys.exit(main())
