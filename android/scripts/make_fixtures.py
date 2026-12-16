"""Write the parity fixtures the engine's tests compare against: what the desktop pieces (python's sqlite FTS5,
huggingface tokenizers, onnxruntime, store.py's own functions) answer for the same inputs.

    python android/scripts/make_fixtures.py --lme longmemeval_s_cleaned.json --model DIR --hf BGE_DIR

--lme:   LongMemEval-S (github.com/xiaowu0162/LongMemEval), for real conversation text
--model: the int8 model prepare_model.py writes (model.onnx, vocab.txt)
--hf:    the original BAAI/bge-small-en-v1.5 folder, for tokenizer.json

Needs: onnxruntime, tokenizers, numpy, and qenlo-memory importable (pip install -e . at the repo root), because
store.py's functions are the reference. Run it again whenever store.py's recall changes.
"""
import argparse
import json
import os
import random
import sqlite3
import sys
from pathlib import Path

os.environ.setdefault("TZ", "Asia/Kolkata")  # time_window reads local time; the fixture records the zone
import time

time.tzset()

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "src"))
from qenlo_memory.store import contradicts, fts_query, redact, time_window  # noqa: E402

OUT = ROOT / "android/engine/src/test/resources/fixtures"

EDGE = [
    "The café's crème brûlée costs €4.50 — naïve résumé coöperation",
    "staging.db.port is 5433, not 5432; see https://example.com/a-b/c_d?x=1",
    "I don't think it's working... can't we try again?!",
    "Running runs runner ran easily happiness relational conditional rationalization",
    "日本語のテキストと English mixed 中文 字符",
    "e-mail co-operate state-of-the-art 3.12 v1.0.0 17:05 30s 8gb",
    "CAPS LOCK and MiXeD case Words",
    "tabs\tand\nnewlines\r\nhere",
    "agreed agreement feed feeding hoping hopping filing filling sky skies flying",
    "generalization generalizations oscillators connected connecting connection electrical electricity",
]


def corpus(lme: Path, n: int) -> tuple[list[str], list[str]]:
    data = json.load(open(lme))
    rnd = random.Random(7)
    rnd.shuffle(data)
    docs, queries = [], []
    for q in data:
        queries.append(q["question"])
        for session in q["haystack_sessions"][:3]:
            for turn in session:
                text = (turn.get("content") or "").strip()
                if text:
                    docs.append(text[:600])
        if len(docs) >= n:
            break
    return EDGE + docs[:n], queries[:60]


def fts(docs: list[str], queries: list[str]) -> dict:
    db = sqlite3.connect(":memory:")
    db.execute("CREATE VIRTUAL TABLE words USING fts5(text, tokenize='porter unicode61')")
    db.execute("CREATE VIRTUAL TABLE vocab USING fts5vocab(words, 'instance')")
    db.executemany("INSERT INTO words(rowid, text) VALUES (?, ?)", [(i + 1, d) for i, d in enumerate(docs)])
    tokens = {}
    for term, doc, _col, off in db.execute("SELECT term, doc, col, offset FROM vocab"):
        tokens.setdefault(doc, {})[off] = term
    extra = ["staging.db.port", "don't stop", "café", "running happily", "the and of", "e-mail state-of-the-art"]
    out = []
    for q in queries + extra:
        match = fts_query(q)
        hits = db.execute("SELECT rowid, bm25(words) FROM words WHERE words MATCH ? ORDER BY bm25(words) LIMIT 64",
                          (match,)).fetchall() if match else []
        out.append({"query": q, "match": match, "hits": [[i, -s] for i, s in hits]})
    return {"docs": docs, "tokens": [" ".join(t for _, t in sorted(tokens.get(i + 1, {}).items())) for i in range(len(docs))],
            "queries": out}


def wordpiece(docs: list[str], hf: Path) -> dict:
    from tokenizers import Tokenizer
    tok = Tokenizer.from_file(str(hf / "tokenizer.json"))
    tok.enable_truncation(512)
    tok.no_padding()
    texts = docs[:300] + ["x" * 150 + " short", "Represent this sentence for searching relevant passages: what is my port?"]
    return {"texts": texts, "ids": [tok.encode(t).ids for t in texts]}


def embeddings(docs: list[str], model: Path, hf: Path) -> dict:
    import numpy as np
    import onnxruntime as ort
    from tokenizers import Tokenizer
    sess = ort.InferenceSession(str(model / "model.onnx"), providers=["CPUExecutionProvider"])
    tok = Tokenizer.from_file(str(hf / "tokenizer.json"))
    tok.enable_truncation(512)
    tok.no_padding()
    texts, vecs = docs[:24], []
    for t in texts:
        a = np.array([tok.encode(t).ids], dtype=np.int64)
        out = sess.run(None, {"input_ids": a, "attention_mask": np.ones_like(a), "token_type_ids": np.zeros_like(a)})[0]
        v = out[0, 0]  # the [CLS] vector, L2-normalised, as the app uses it
        vecs.append((v / np.linalg.norm(v)).round(6).tolist())
    return {"texts": texts, "vectors": vecs}


def times() -> dict:
    now = 1765600000000  # 2025-12-13 04:26:40 UTC, a fixed moment so the fixture never drifts
    qs = ["what did I do two weeks ago", "in the past 3 days", "last month", "this week", "yesterday's lunch",
          "today", "this morning", "in March", "during dec", "since may 2024", "of january, 2023", "a few days ago",
          "several months ago", "last year", "previous 10 days", "nothing about time here", "on sept", "in sep",
          "a couple of weeks ago", "an hour ago", "1 year ago", "tonight", "in december"]
    return {"now": now, "zone": "Asia/Kolkata", "cases": [{"q": q, "window": time_window(q, now)} for q in qs]}


def checks(docs: list[str]) -> dict:
    red = ["my password is hunter2abc", "api_key=sk-abcdefghijklmnopqrstuv", "token: 'abcdef123456'", "ghp_" + "a" * 30,
           "nothing secret here", "PASSWORD as SuperSecret99", "AKIAABCDEFGHIJKLMNOP and xoxb-1234567890-abc",
           "-----BEGIN RSA PRIVATE KEY-----\nMIIabc\n-----END RSA PRIVATE KEY----- after", "passwords are long"]
    pairs = [("the db listens on port 5433", "the db listens on port 5432"),
             ("deploys are not allowed on fridays", "deploys are allowed on fridays"),
             ("we use python 3.12", "we use python 3.11"), ("context is 192k tokens", "context window 402 tokens"),
             ("step 3 runs the tests", "step 4 runs the tests"), ("I like tea", "I like coffee"),
             ("timeout is 30s", "timeout is 45s"), ("version v1.0.0 shipped", "version v1.1.0 shipped")]
    rnd = random.Random(3)
    pairs += [(rnd.choice(docs), rnd.choice(docs)) for _ in range(40)]
    return {"redact": [[t, redact(t)] for t in red], "contradicts": [[a, b, contradicts(a, b)] for a, b in pairs]}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--lme", type=Path, required=True)
    p.add_argument("--model", type=Path, required=True)
    p.add_argument("--hf", type=Path, required=True)
    p.add_argument("--docs", type=int, default=400)
    args = p.parse_args()
    docs, queries = corpus(args.lme, args.docs)
    OUT.mkdir(parents=True, exist_ok=True)
    for name, data in (("fts.json", fts(docs, queries)), ("wordpiece.json", wordpiece(docs, args.hf)),
                       ("embeddings.json", embeddings(docs, args.model, args.hf)), ("time.json", times()),
                       ("checks.json", checks(docs))):
        (OUT / name).write_text(json.dumps(data, ensure_ascii=False))
        print(name, (OUT / name).stat().st_size)


if __name__ == "__main__":
    main()
