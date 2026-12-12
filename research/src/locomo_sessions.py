"""LoCoMo session-level retrieval, LLM-free: every turn indexed, sessions ranked by their best turn, questions of
categories 1-4 that have evidence (category 5 is adversarial, with no answer in the conversation). a gold session is
one that holds an evidence turn (dia_id "D3:5" -> session 3). reports hit@k (any gold session in the top k),
recall@k (share of gold sessions in the top k, averaged) and NDCG@10. no LLM anywhere.
usage: python locomo_sessions.py <ranker> [...]   (run_lme_local.py style: set bench.Cache first for local embeddings)"""
from __future__ import annotations

import argparse
import json
import math
import statistics
import time

import rankers
from bench import DATA, Cache, Index
from suites import locomo


def sess(dia: str) -> str:
    return dia.split(":")[0]


def ndcg(ranked, gold, k):
    dcg = sum(1 / math.log2(i + 2) for i, s in enumerate(ranked[:k]) if s in gold)
    ideal = sum(1 / math.log2(i + 2) for i in range(min(len(gold), k)))
    return dcg / ideal if ideal else 0.0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("rankers", nargs="+")
    a = ap.parse_args()
    embed, hs = Cache(), locomo("turns")
    for r in a.rankers:
        fn, m, per = getattr(rankers, r.replace("-", "_")), {}, {}
        for h in hs:
            idx = Index(h, embed)
            qs = [q for q in h.queries if q.category != "c5"]
            for q, qv in zip(qs, embed([q.text for q in qs], query=True)):
                order = []
                for d in fn(idx, q, qv):
                    for u in idx.h.unit[d]:
                        if sess(u) not in order:
                            order.append(sess(u))
                gold = {sess(g) for g in q.gold}
                for k in (5, 10):
                    m.setdefault(f"hit@{k}", []).append(float(bool(gold & set(order[:k]))))
                    m.setdefault(f"recall@{k}", []).append(len(gold & set(order[:k])) / len(gold))
                m.setdefault("NDCG@10", []).append(ndcg(order, gold, 10))
                per.setdefault(q.category, []).append(float(bool(gold & set(order[:5]))))
            idx.close()
        row = {"ranker": r, "suite": "locomo-sessions-c1-4", "model": embed.spec.name, "n": len(m["hit@5"]),
               **{k: round(100 * statistics.mean(v), 2) for k, v in m.items()},
               "hit@5_by_cat": {c: round(100 * statistics.mean(v), 1) for c, v in sorted(per.items())},
               "at": time.strftime("%Y-%m-%d %H:%M")}
        print(json.dumps(row), flush=True)
        with (DATA / "results.jsonl").open("a", encoding="utf-8") as f:
            f.write(json.dumps(row) + "\n")


if __name__ == "__main__":
    main()
