"""Dump each question's candidate lists (dense 64, BM25 64, time-window dense 20) so fusion variants can be scored
offline without rebuilding indexes. Uses the embedder chosen by EMB_MODEL, like run_lme_local.py.
usage: python3 research/src/dump_cands.py <lme|locomo>   (writes research/data/heldout/cands_<suite>.jsonl)"""
import json, sys
from pathlib import Path
REPO = Path(__file__).resolve().parents[2]
suite = sys.argv[1]
out = REPO / f"research/data/heldout/cands_{suite}.jsonl"
sys.path[:0] = [str(REPO / "research/src"), str(REPO / "src")]
import local_embed, bench
bench.Cache = local_embed.LocalCache
import lme_retrieval
from bench import Index
from suites import locomo
from qenlo_memory.store import time_window
emb = local_embed.LocalCache()
hs = lme_retrieval.lme_all() if suite == "lme" else locomo("turns")
with open(out, "w") as f:
    for h in hs:
        idx = Index(h, emb)
        qs = h.queries if suite == "lme" else [q for q in h.queries if q.category != "c5"]
        for qi, (q, qv) in enumerate(zip(qs, emb([q.text for q in qs], query=True))):
            d, l = idx.dense(qv, k=64), idx.lexical(q.text, k=64)
            w = time_window(q.text, q.when)
            t = idx.dense(qv, k=20, lo=w[0], hi=w[1]) if w else []
            ids = {i for i, _ in d + l + t}
            unit = {i: list(idx.h.unit[i]) for i in ids}
            f.write(json.dumps({"id": f"{h.name}:{qi}" if hasattr(h, "name") else f"{h[0]}:{qi}", "type": q.category,
                                "gold": sorted(q.gold), "d": d, "l": l, "t": t, "unit": unit}) + "\n")
        idx.close()
print("done", out)
