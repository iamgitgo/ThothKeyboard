"""Devanagari -> casual roman Hinglish (Mac side guard for /v1/stt).

Port of the app's ThothRoman.kt (same table, same schwa-deletion rules). Amit's rule: NO Devanagari ever leaves the
Mac. `guard(text)` returns roman-only text: Devanagari words are transliterated ("kal milte hain" style, no
diacritics, ASCII digits); anything that cannot be converted with confidence is DROPPED (never passed through).
Pure functions, no I/O, nothing logged.
"""
from __future__ import annotations

import re

DEV_RANGE = (0x0900, 0x097F)


def is_dev(c: str) -> bool:
    return DEV_RANGE[0] <= ord(c) <= DEV_RANGE[1]


def contains_dev(s: str) -> bool:
    return any(is_dev(c) for c in s or "")


_CONS = {
    0x0915: "k", 0x0916: "kh", 0x0917: "g", 0x0918: "gh", 0x0919: "n", 0x091A: "ch", 0x091B: "chh", 0x091C: "j",
    0x091D: "jh", 0x091E: "n", 0x091F: "t", 0x0920: "th", 0x0921: "d", 0x0922: "dh", 0x0923: "n", 0x0924: "t",
    0x0925: "th", 0x0926: "d", 0x0927: "dh", 0x0928: "n", 0x092A: "p", 0x092B: "ph", 0x092C: "b", 0x092D: "bh",
    0x092E: "m", 0x092F: "y", 0x0930: "r", 0x0932: "l", 0x0933: "l", 0x0935: "v", 0x0936: "sh", 0x0937: "sh",
    0x0938: "s", 0x0939: "h", 0x0958: "q", 0x0959: "kh", 0x095A: "g", 0x095B: "z", 0x095C: "r", 0x095D: "rh",
    0x095E: "f", 0x095F: "y",
}
_NUKTA = {0x0915: "q", 0x0916: "kh", 0x0917: "g", 0x091C: "z", 0x0921: "r", 0x0922: "rh", 0x092B: "f"}
_INDEP = {
    0x0905: "a", 0x0906: "aa", 0x0907: "i", 0x0908: "ee", 0x0909: "u", 0x090A: "oo", 0x090B: "ri", 0x090F: "e",
    0x0910: "ai", 0x0913: "o", 0x0914: "au", 0x0911: "o", 0x090D: "e",
}
_MATRA = {
    0x093E: "aa", 0x093F: "i", 0x0940: "ee", 0x0941: "u", 0x0942: "oo", 0x0943: "ri", 0x0947: "e", 0x0948: "ai",
    0x094B: "o", 0x094C: "au", 0x0949: "o", 0x0945: "e",
}
_VIRAMA, _NUKTA_C = 0x094D, 0x093C
_LABIAL = {"p", "ph", "b", "bh", "m"}
_JNYA = "\u091C\u094D\u091E"


class _U:
    __slots__ = ("cons", "vowel", "tail")

    def __init__(self, cons, vowel):
        self.cons, self.vowel, self.tail = cons, vowel, ""  # vowel: None = inherent a, "" = none (virama)


def _word_to_roman(word: str):
    w = word.replace(_JNYA, "\ue000")
    units: list[_U] = []
    k = 0
    while k < len(w):
        c = w[k]
        o = ord(c)
        if c == "\ue000":
            units.append(_U("gy", None))
        elif o in _CONS:
            cons = _CONS[o]
            if k + 1 < len(w) and ord(w[k + 1]) == _NUKTA_C:
                cons = _NUKTA.get(o, cons)
                k += 1
            units.append(_U(cons, None))
        elif o in _INDEP:
            units.append(_U("", _INDEP[o]))
        elif o in _MATRA:
            if not units:
                return None
            units[-1].vowel = _MATRA[o]
        elif o == _VIRAMA:
            if not units:
                return None
            units[-1].vowel = ""
        elif o in (0x0902, 0x0901):
            if not units:
                return None
            units[-1].tail = "N"
        elif o == 0x0903:
            if not units:
                return None
            units[-1].tail = "h"
        elif o == _NUKTA_C:
            pass
        else:
            return None
        k += 1
    if not units:
        return None
    keeps = [False] * len(units)
    for idx in range(len(units) - 1, -1, -1):
        u = units[idx]
        if u.vowel is not None:
            keeps[idx] = u.vowel != ""
            continue
        if idx == len(units) - 1:
            u.vowel = ""
            keeps[idx] = False
            continue
        prev_ok = idx > 0 and (units[idx - 1].vowel is None or units[idx - 1].vowel != "")
        if idx != 0 and prev_ok and keeps[idx + 1] and units[idx + 1].cons:
            u.vowel = ""
            keeps[idx] = False
        else:
            keeps[idx] = True
    out = []
    last = len(units) - 1
    for n, u in enumerate(units):
        if u.vowel is None:
            v = "a"
        elif u.vowel == "aa" and n == last and not u.tail:
            v = "a"
        elif u.vowel == "ee" and n == last and not u.tail:
            v = "i"
        elif u.vowel == "oo" and n == last and not u.tail and u.cons:
            v = "u"
        else:
            v = u.vowel
        out.append(u.cons + v)
        if u.tail == "N":
            nxt = units[n + 1].cons if n + 1 < len(units) else ""
            out.append("m" if nxt in _LABIAL else "n")
        elif u.tail == "h":
            out.append("h")
    return "".join(out)


_PUNCT = {0x0964, 0x0965}
_DIGITS = range(0x0966, 0x0970)


def to_roman(s: str):
    """Roman text for s, or None when it cannot be converted with confidence."""
    if not contains_dev(s):
        return s
    out = []
    dev_words = dict_hits = algo_words = 0
    i = 0

    def wordch(ch):
        return is_dev(ch) and ord(ch) not in _PUNCT and ord(ch) not in _DIGITS

    while i < len(s):
        if wordch(s[i]):
            j = i
            while j < len(s) and wordch(s[j]):
                j += 1
            word = s[i:j]
            dev_words += 1
            known = DICT.get(word)
            if known is not None:
                dict_hits += 1
                out.append(known)
            else:
                r = _word_to_roman(word)
                if r is None:
                    return None
                algo_words += 1
                out.append(r)
            i = j
        else:
            c = s[i]
            o = ord(c)
            if o in _DIGITS:
                out.append(str(o - 0x0966))
            elif o in _PUNCT:
                out.append(".")
            else:
                out.append(c)
            i += 1
    text = "".join(out)
    if contains_dev(text):
        return None
    if dev_words > 0 and dict_hits / dev_words < 0.4 and algo_words > 2:
        return None
    return text


def guard(text: str) -> str:
    """Hard guard before text leaves the Mac: roman only. Devanagari is transliterated, else the segment is dropped."""
    text = text or ""
    if not contains_dev(text):
        return strip_non_roman(text)
    r = to_roman(text)
    if r is not None and not contains_dev(r):
        return strip_non_roman(r)
    # whole-text conversion refused: keep only roman words, convert what converts word by word, drop the rest
    kept = []
    for tok in re.split(r"(\s+)", text):
        if not contains_dev(tok):
            kept.append(tok)
            continue
        rr = to_roman(tok)
        if rr is not None and not contains_dev(rr):
            kept.append(rr)
    out = "".join(kept)
    out = "".join(ch for ch in out if not is_dev(ch))  # last line of defence
    return strip_non_roman(out)


# High-frequency Hindi words with the spelling Amit would type (same table as ThothRoman.kt DICT)
DICT: dict = {
    "\u092E\u0948\u0902": "main",
    "\u092E\u0947\u0902": "mein",
    "\u0939\u0948": "hai",
    "\u0939\u0948\u0902": "hain",
    "\u0939\u0942\u0901": "hoon",
    "\u0939\u0942\u0902": "hoon",
    "\u0939\u094B": "ho",
    "\u0925\u093E": "tha",
    "\u0925\u0940": "thi",
    "\u0925\u0947": "the",
    "\u0928\u0939\u0940\u0902": "nahi",
    "\u0915\u094D\u092F\u093E": "kya",
    "\u0915\u0948\u0938\u0947": "kaise",
    "\u0915\u0948\u0938\u093E": "kaisa",
    "\u0915\u0948\u0938\u0940": "kaisi",
    "\u0915\u092C": "kab",
    "\u0915\u0939\u093E\u0901": "kahan",
    "\u0915\u0939\u093E\u0902": "kahan",
    "\u0915\u094C\u0928": "kaun",
    "\u0915\u094D\u092F\u094B\u0902": "kyun",
    "\u0915\u093F": "ki",
    "\u0915\u0932": "kal",
    "\u0906\u091C": "aaj",
    "\u0905\u092C": "ab",
    "\u0905\u092D\u0940": "abhi",
    "\u092B\u093F\u0930": "phir",
    "\u0914\u0930": "aur",
    "\u0932\u0947\u0915\u093F\u0928": "lekin",
    "\u092A\u0930": "par",
    "\u0938\u0947": "se",
    "\u0915\u094B": "ko",
    "\u0915\u093E": "ka",
    "\u0915\u0940": "ki",
    "\u0915\u0947": "ke",
    "\u092D\u0940": "bhi",
    "\u0939\u0940": "hi",
    "\u0924\u094B": "to",
    "\u092F\u0939": "yeh",
    "\u092F\u0947": "ye",
    "\u0935\u0939": "woh",
    "\u0935\u094B": "woh",
    "\u0935\u0947": "woh",
    "\u0939\u092E": "hum",
    "\u0924\u0941\u092E": "tum",
    "\u0906\u092A": "aap",
    "\u092E\u0948\u0902\u0928\u0947": "maine",
    "\u0924\u0941\u092E\u0928\u0947": "tumne",
    "\u0909\u0938\u0928\u0947": "usne",
    "\u092E\u0941\u091D\u0947": "mujhe",
    "\u0924\u0941\u092E\u094D\u0939\u0947\u0902": "tumhein",
    "\u0939\u092E\u0947\u0902": "humein",
    "\u092E\u0947\u0930\u093E": "mera",
    "\u092E\u0947\u0930\u0940": "meri",
    "\u092E\u0947\u0930\u0947": "mere",
    "\u0924\u0941\u092E\u094D\u0939\u093E\u0930\u093E": "tumhara",
    "\u0906\u092A\u0915\u093E": "aapka",
    "\u0906\u092A\u0915\u0940": "aapki",
    "\u0939\u092E\u093E\u0930\u093E": "hamara",
    "\u0909\u0938\u0915\u093E": "uska",
    "\u092C\u0939\u0941\u0924": "bahut",
    "\u0925\u094B\u0921\u093C\u093E": "thoda",
    "\u0920\u0940\u0915": "theek",
    "\u0905\u091A\u094D\u091B\u093E": "accha",
    "\u0905\u091A\u094D\u091B\u0940": "achhi",
    "\u0938\u0939\u0940": "sahi",
    "\u0917\u0932\u0924": "galat",
    "\u0939\u093E\u0901": "haan",
    "\u0939\u093E\u0902": "haan",
    "\u091C\u0940": "ji",
    "\u091A\u0932\u094B": "chalo",
    "\u092E\u093F\u0932\u0924\u0947": "milte",
    "\u092E\u093F\u0932\u0947\u0902\u0917\u0947": "milenge",
    "\u092E\u093F\u0932\u0928\u093E": "milna",
    "\u0915\u0930\u0928\u093E": "karna",
    "\u0915\u0930\u094B": "karo",
    "\u0915\u0930\u0924\u093E": "karta",
    "\u0915\u0930\u0924\u0940": "karti",
    "\u0915\u0930\u0924\u0947": "karte",
    "\u0930\u0939\u093E": "raha",
    "\u0930\u0939\u0940": "rahi",
    "\u0930\u0939\u0947": "rahe",
    "\u091C\u093E": "ja",
    "\u091C\u093E\u0928\u093E": "jaana",
    "\u0906\u0928\u093E": "aana",
    "\u0906\u092F\u093E": "aaya",
    "\u0917\u092F\u093E": "gaya",
    "\u0917\u0908": "gayi",
    "\u0917\u090F": "gaye",
    "\u0926\u094B": "do",
    "\u0926\u093F\u0928": "din",
    "\u0930\u093E\u0924": "raat",
    "\u0938\u0941\u092C\u0939": "subah",
    "\u0936\u093E\u092E": "shaam",
    "\u092A\u0948\u0938\u0947": "paise",
    "\u0918\u0930": "ghar",
    "\u0915\u093E\u092E": "kaam",
    "\u092C\u093E\u0924": "baat",
    "\u0932\u094B\u0917": "log",
    "\u0915\u0941\u091B": "kuchh",
    "\u0938\u092C": "sab",
    "\u0915\u094B\u0908": "koi",
    "\u0915\u093F\u0938\u0940": "kisi",
    "\u091C\u092C": "jab",
    "\u0924\u092C": "tab",
    "\u092F\u0939\u093E\u0901": "yahan",
    "\u092F\u0939\u093E\u0902": "yahan",
    "\u0935\u0939\u093E\u0901": "wahan",
    "\u0935\u0939\u093E\u0902": "wahan",
    "\u0907\u0938": "is",
    "\u0909\u0938": "us",
    "\u092C\u093E\u0926": "baad",
    "\u092A\u0939\u0932\u0947": "pehle",
    "\u0938\u093E\u0925": "saath",
    "\u0932\u093F\u090F": "liye",
    "\u0935\u093E\u0932\u093E": "wala",
    "\u0935\u093E\u0932\u0940": "wali",
    "\u091A\u093E\u0939\u093F\u090F": "chahiye",
    "\u0938\u0915\u0924\u093E": "sakta",
    "\u0938\u0915\u0924\u0940": "sakti",
    "\u0938\u0915\u0924\u0947": "sakte",
    "\u0939\u094B\u0917\u093E": "hoga",
    "\u0939\u094B\u0917\u0940": "hogi",
    "\u0939\u094B\u0902\u0917\u0947": "honge",
    "\u092C\u094B\u0932": "bol",
    "\u092C\u094B\u0932\u094B": "bolo",
    "\u092C\u0924\u093E\u0913": "batao",
    "\u0926\u0947\u0916\u094B": "dekho",
    "\u0938\u0941\u0928\u094B": "suno",
    "\u092D\u0947\u091C": "bhej",
    "\u092D\u0947\u091C\u094B": "bhejo",
    "\u0927\u0928\u094D\u092F\u0935\u093E\u0926": "dhanyavaad",
    "\u0928\u092E\u0938\u094D\u0924\u0947": "namaste",
    "\u0936\u0941\u0915\u094D\u0930\u093F\u092F\u093E": "shukriya",
    "\u092D\u093E\u0908": "bhai",
    "\u0926\u094B\u0938\u094D\u0924": "dost",
    "\u0928\u0902\u092C\u0930": "number",
    "\u0938\u092E\u092F": "samay",
    "\u0938\u092C\u0915\u094B": "sabko",
    "\u0915\u093F\u0938": "kis",
    "\u0907\u0928": "in",
    "\u0909\u0928": "un",
}


def strip_non_roman(text: str) -> str:
    """Drop every letter that is not Latin (Devanagari, Urdu/Arabic, CJK ...) and fold accents to plain ASCII letters.

    Whisper with language='hi' sometimes answers in Urdu script; Amit's rule is roman letters only, so those words are
    dropped, never passed through."""
    import unicodedata
    out = []
    for ch in unicodedata.normalize("NFKD", text or ""):
        if unicodedata.combining(ch):
            continue
        if ch.isalpha() and not unicodedata.name(ch, "").startswith("LATIN"):
            continue
        if ord(ch) > 127 and not ch.isalpha() and not ch.isspace() and not ch.isdigit():
            if ch in "\u2018\u2019":
                out.append("'")
            elif ch in "\u201c\u201d":
                out.append('"')
            elif ch in "\u2013\u2014":
                out.append("-")
            elif ch == "\u2026":
                out.append("...")
            continue
        out.append(ch)
    return re.sub(r"\s+", " ", "".join(out)).strip()


# English loanwords Whisper writes in Devanagari when it is told the language is Hindi. Spelled the way Amit types them.
DICT.update({
    "सप्लायर": "supplier", "सप्लाइयर": "supplier", "सैंपल": "sample", "सैम्पल": "sample", "ऑफिस": "office", "ऑफ़िस": "office",
    "इनवॉइस": "invoice", "इन्वॉइस": "invoice", "इनवोइस": "invoice", "ऑर्डर": "order", "आर्डर": "order", "फोन": "phone",
    "फ़ोन": "phone", "नोट": "note", "वेट": "wait", "पैकेजिंग": "packaging", "पैकिंग": "packing", "रेट": "rate",
    "मीटिंग": "meeting", "परफ्यूम": "perfume", "परफ़्यूम": "perfume", "कस्टमर": "customer", "ट्रैकिंग": "tracking",
    "ट्रेकिंग": "tracking", "व्हाट्सएप": "whatsapp", "व्हाट्सऐप": "whatsapp", "वॉट्सऐप": "whatsapp", "वाट्सएप": "whatsapp",
    "व्हाट्सअप": "whatsapp", "नंबर": "number", "मैसेज": "message", "मेसेज": "message", "कॉल": "call", "ईमेल": "email",
    "पेमेंट": "payment", "पेमेन्ट": "payment", "डिलीवरी": "delivery", "डिलिवरी": "delivery", "शिपमेंट": "shipment",
    "प्रोडक्ट": "product", "बॉक्स": "box", "बिल": "bill", "प्राइस": "price", "डिस्काउंट": "discount", "स्टॉक": "stock",
    "क्वालिटी": "quality", "टाइम": "time", "प्लीज": "please", "थैंक्स": "thanks", "सॉरी": "sorry", "ओके": "ok",
    "हेलो": "hello", "हैलो": "hello", "बैंक": "bank", "अकाउंट": "account", "ऑनलाइन": "online", "ऑफलाइन": "offline",
    "लिस्ट": "list", "फाइल": "file", "फोटो": "photo", "वीडियो": "video", "लिंक": "link", "टेस्ट": "test", "प्लान": "plan",
    "बजे": "baje", "पहुंचेगा": "pahunchega", "पहुँचेगा": "pahunchega", "पहुंचेगी": "pahunchegi", "कितना": "kitna",
    "कितनी": "kitni", "दुकान": "dukaan", "बंद": "band", "पड़ेगी": "padegi", "पड़ेगा": "padega", "करनी": "karni",
    "रख": "rakh", "लेते": "lete", "लो": "lo", "पसंद": "pasand", "आएगी": "aayegi", "आएगा": "aayega", "दे": "de",
    "आ": "aa", "देना": "dena", "मुझे": "mujhe", "तक": "tak", "को": "ko", "पे": "pe", "नहीं": "nahi", "सकता": "sakta",
    "आता": "aata", "हूं": "hoon", "हूँ": "hoon", "यह": "yeh", "ये": "yeh", "थोड़ा": "thoda", "अच्छा": "accha",
    "अच्छी": "acchi", "हमें": "humein", "भाई": "bhai", "सुबह": "subah",
})
