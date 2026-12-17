"""Held-out check of the shipped ranker: tune fusion weights on a dev half, score on the other half.

usage: python3 research/src/heldout.py <lme|locomo|joint>
Reads research/data/heldout/cands_<suite>.jsonl from dump_cands.py and writes split_<suite>.json and
result_<suite>.json next to it. The split is stratified by question type (LongMemEval-S) or category (LoCoMo),
50/50 with seed 0. The grid fuses the dense, BM25 and time-window lists with min-max, the shipped BM25 scaling or
reciprocal rank fusion; the dev-best variant is chosen on R_all@5 (LongMemEval-S) or hit@5 (LoCoMo), ties broken by
NDCG@10. "joint" reuses both splits and picks the variant with the best mean R_all@5 over the two dev halves (ties by
mean NDCG@10), then tests it on both held-out halves. On the held-out half, binary metrics get an exact two-sided McNemar test and NDCG@10 and recall@5 a paired
bootstrap 95% interval (10,000 resamples)."""
import json, math, random, statistics, sys
from pathlib import Path

DIR = Path(__file__).resolve().parents[1] / "data/heldout"


def minmax(pairs):
    if not pairs:
        return {}
    hi, lo = max(s for _, s in pairs), min(s for _, s in pairs)
    return {i: (s - lo) / (hi - lo) if hi > lo else 1.0 for i, s in pairs}


def lexcap(pairs):  # the shipped BM25 scaling, Store._lexical
    hi = max((s for _, s in pairs), default=0)
    return {i: s / hi * min(1.0, hi) for i, s in pairs} if hi > 0 else {}


def rrf(pairs, k=60):
    return {i: 1.0 / (k + r + 1) for r, (i, _) in enumerate(pairs)}


NORM = {"minmax": minmax, "lexcap": lexcap, "rrf": rrf}
SHIPPED = {"dn": "minmax", "ln": "lexcap", "tn": "minmax", "wd": 0.5, "wl": 0.5, "wt": 0.25}


def fuse(r, v):
    d, l, t = NORM[v["dn"]](r["d"]), NORM[v["ln"]](r["l"]), NORM[v["tn"]](r["t"])
    s = {i: v["wd"] * d.get(i, 0) + v["wl"] * l.get(i, 0) + v["wt"] * t.get(i, 0) for i in d.keys() | l.keys() | t.keys()}
    return [int(i) for i in sorted(s, key=s.get, reverse=True)]


def ndcg(ranked, gold, k):
    dcg = sum(1 / math.log2(i + 2) for i, s in enumerate(ranked[:k]) if s in gold)
    ideal = sum(1 / math.log2(i + 2) for i in range(min(len(gold), k)))
    return dcg / ideal if ideal else 0.0


def per_question(r, v, suite):
    s = []
    for d in fuse(r, v):
        for u in r["unit"][str(d)]:
            if u not in s:
                s.append(u)
    gold = set(r["gold"])
    if suite == "locomo":  # sessions, not dialogue turns
        gold = {g.split(":")[0] for g in gold}
        s = list(dict.fromkeys(x.split(":")[0] for x in s))
    top = set(s[:5])
    return {"R_any@5": float(bool(gold & top)), "R_all@5": float(gold <= top),
            "recall@5": len(gold & top) / len(gold), "NDCG@10": ndcg(s, gold, 10)}


def evaluate(rows, v, suite):
    pq = [per_question(r, v, suite) for r in rows]
    return {k: 100 * statistics.mean(p[k] for p in pq) for k in pq[0]}, pq


def grid():
    for dn, ln in (("minmax", "lexcap"), ("minmax", "minmax"), ("rrf", "rrf")):
        for wd in ((0.3, 0.4, 0.5, 0.6, 0.7) if dn != "rrf" else (0.5,)):
            for wl in ((round(1 - wd, 2),) if dn != "rrf" else (0.3, 0.5, 0.7)):
                for wt in (0.0, 0.1, 0.25, 0.4):
                    yield {"dn": dn, "ln": ln, "tn": "minmax" if dn != "rrf" else "rrf", "wd": wd, "wl": wl, "wt": wt}


def mcnemar(a, b):
    gained = sum(1 for x, y in zip(a, b) if x == 0 and y == 1)
    lost = sum(1 for x, y in zip(a, b) if x == 1 and y == 0)
    n = gained + lost
    p = 1.0 if n == 0 else min(1.0, 2 * sum(math.comb(n, i) for i in range(min(gained, lost) + 1)) / 2 ** n)
    return gained, lost, p


def boot(a, b, n=10000, seed=0):
    rng = random.Random(seed)
    d = [y - x for x, y in zip(a, b)]
    m = len(d)
    means = sorted(sum(d[rng.randrange(m)] for _ in range(m)) / m for _ in range(n))
    return 100 * statistics.mean(d), 100 * means[int(0.025 * n)], 100 * means[int(0.975 * n)]


def split(suite):
    rows = [json.loads(line) for line in open(DIR / f"cands_{suite}.jsonl")]
    rng, by = random.Random(0), {}
    for r in rows:
        by.setdefault(r["type"], []).append(r["id"])
    dev, test = [], []
    for t in sorted(by):
        ids = sorted(by[t])
        rng.shuffle(ids)
        dev += ids[:len(ids) // 2]
        test += ids[len(ids) // 2:]
    json.dump({"seed": 0, "dev": dev, "test": test}, open(DIR / f"split_{suite}.json", "w"))
    return [r for r in rows if r["id"] in set(dev)], [r for r in rows if r["id"] in set(test)]


def compare(test_rows, best, suite):
    ms, ps = evaluate(test_rows, SHIPPED, suite)
    mb, pb = evaluate(test_rows, best, suite)
    tests = {}
    for k in ("R_any@5", "R_all@5", "recall@5", "NDCG@10"):
        a, b = [p[k] for p in ps], [p[k] for p in pb]
        if k in ("R_any@5", "R_all@5"):
            g, lo, p = mcnemar(a, b)
            tests[k] = {"gained": g, "lost": lo, "p": p}
        else:
            d, lo, hi = boot(a, b)
            tests[k] = {"diff": d, "lo": lo, "hi": hi}
    return {"shipped": ms, "dev_best": mb}, tests


def joint():
    halves = {s: split(s) for s in ("lme", "locomo")}
    scored = []
    for v in grid():
        m = [evaluate(halves[s][0], v, s)[0] for s in halves]
        scored.append(((sum(x["R_all@5"] for x in m) / 2, sum(x["NDCG@10"] for x in m) / 2), v))
    best = max(scored, key=lambda sv: sv[0])[1]
    out = {"shipped": SHIPPED, "dev_best": best}
    for s, (_, test_rows) in halves.items():
        res, tests = compare(test_rows, best, s)
        out[s] = {"n_test": len(test_rows), "test": res, "tests": tests}
    json.dump(out, open(DIR / "result_joint.json", "w"), indent=1)
    print(json.dumps({"dev_best": best, **{s: out[s]["tests"] for s in halves}}, indent=1))


def main(suite):
    dev_rows, test_rows = split(suite)
    main_metric = "R_all@5" if suite == "lme" else "R_any@5"
    scored = sorted(((evaluate(dev_rows, v, suite)[0], v) for v in grid()),
                    key=lambda mv: (mv[0][main_metric], mv[0]["NDCG@10"]), reverse=True)
    best = scored[0][1]
    res, tests = compare(test_rows, best, suite)
    out = {"suite": suite, "n_dev": len(dev_rows), "n_test": len(test_rows), "shipped": SHIPPED, "dev_best": best,
           "dev": {"shipped": evaluate(dev_rows, SHIPPED, suite)[0], "dev_best": scored[0][0]},
           "test": res, "tests": tests}
    json.dump(out, open(DIR / f"result_{suite}.json", "w"), indent=1)
    print(json.dumps({"dev_best": best, "tests": tests}, indent=1))


if __name__ == "__main__":
    joint() if sys.argv[1] == "joint" else main(sys.argv[1])
