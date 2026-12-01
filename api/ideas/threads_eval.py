"""Measure each thread similarity signal (graph, keyword, local model, combined) on a labelled mini-set (Phase 6).

Labels: threads_labels.json, built by the builder from titles + summaries (NOT by Amit), 10 obvious pairs + 15 negatives.
Thresholds are fixed up front (graph >= 0.30, keyword >= 0.25, model rel >= 2, combined >= LINK_T), not tuned on this set.
"""
from __future__ import annotations

import json
import os

from . import store as S
from . import threads as TH


def _find_by_prefix(reg: dict, prefix: str) -> dict:
    hit = [e for e in S.visible(reg) if os.path.basename(str(e.get("path", ""))).startswith(prefix)]
    if len(hit) != 1:
        raise TH.ThreadError("label '%s' matches %d notes" % (prefix, len(hit)))
    return hit[0]


def _auc(pos: list, neg: list) -> float:
    """Chance that a random positive pair outranks a random negative pair (0.5 = coin flip, 1.0 = perfect)."""
    if not pos or not neg:
        return 0.0
    w = sum(1.0 if p > n else 0.5 if p == n else 0.0 for p in pos for n in neg)
    return w / (len(pos) * len(neg))


def score_rows(reg: dict, lab: dict, llm=None, use_model: bool = True, gi=None) -> list:
    gi = gi or TH.GraphIndex()
    rows = []
    for kind in ("positives", "negatives_easy", "negatives_hard"):
        for pa, pb in lab[kind]:
            a, b = _find_by_prefix(reg, pa), _find_by_prefix(reg, pb)
            g = gi.score(a["path"], b["path"])["g"] if gi.ok else 0.0
            kw = TH.keyword_score(a, b)
            rel = None
            if use_model:
                try:
                    rel = TH.model_pairs(a, [b], llm)[1]["rel"]
                except Exception:
                    rel = None
            rows.append({"kind": kind, "name": "%s ~ %s" % (S.one_line(S.title_of(a), 28), S.one_line(S.title_of(b), 28)), "g": g, "kw": kw, "rel": rel})
    return rows


def _comb(r: dict) -> float:
    rec = {"g": r["g"], "kw": r["kw"]}
    if r["rel"] is not None:
        rec["rel"] = r["rel"]
    return TH.combined(rec)


def summarize(rows: list, use_model: bool = True) -> list:
    sigs = [("graph (g>=0.30)", lambda r: r["g"] >= 0.30, lambda r: r["g"]),
            ("keyword (>=0.25)", lambda r: r["kw"] >= 0.25, lambda r: r["kw"])]
    if use_model:
        sigs += [("model (rel>=2)", lambda r: r["rel"] is not None and r["rel"] >= 2, lambda r: r["rel"] or 0),
                 ("combined (>=%.2f)" % TH.LINK_T, lambda r: _comb(r) >= TH.LINK_T, _comb)]
    pos = [r for r in rows if r["kind"] == "positives"]
    neg = [r for r in rows if r["kind"] != "positives"]
    out = ["Labelled mini-set (labels by the builder, not by Amit): %d positive, %d easy negative, %d hard negative pairs" % (
        len(pos), sum(1 for r in rows if r["kind"] == "negatives_easy"), sum(1 for r in rows if r["kind"] == "negatives_hard"))]
    for name, pred, val in sigs:
        tp = sum(1 for r in pos if pred(r))
        fp = sum(1 for r in neg if pred(r))
        fph = sum(1 for r in neg if r["kind"] == "negatives_hard" and pred(r))
        prec = tp / (tp + fp) if tp + fp else 0.0
        out.append("%-20s precision %.2f (TP %d, FP %d, of which hard %d)  recall %.2f  rank-AUC %.2f" % (
            name, prec, tp, fp, fph, tp / len(pos) if pos else 0.0, _auc([val(r) for r in pos], [val(r) for r in neg])))
    return out


def evaluate(llm=None, use_model: bool = True, labels_path: str = None, gi=None) -> list:
    reg = S.read()
    lp = labels_path or os.path.join(os.path.dirname(os.path.abspath(__file__)), "threads_labels.json")
    with open(lp, encoding="utf-8") as f:
        lab = json.load(f)
    rows = score_rows(reg, lab, llm, use_model, gi)
    out = summarize(rows, use_model)
    out.append("--- per pair: kind / pair / graph / keyword / model rel")
    for r in rows:
        out.append("%-15s %-60s %.2f %.2f %s" % (r["kind"], r["name"], r["g"], r["kw"], r["rel"] if r["rel"] is not None else "-"))
    return out
