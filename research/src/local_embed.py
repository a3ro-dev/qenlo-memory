"""Local CPU embeddings (ONNX Runtime, no ollama, no GPU) standing in for the ollama Cache in bench.py.
Same interface: spec.{name,query,doc,dim}, __call__(texts, query=False) -> list[list[float]], sqlite cache by sha1."""
from __future__ import annotations
import hashlib, os, sqlite3
from array import array
from dataclasses import dataclass
from pathlib import Path
import numpy as np, onnxruntime as ort
from tokenizers import Tokenizer

@dataclass(frozen=True)
class Spec:
    name: str; repo: str; dim: int; query: str = ""; doc: str = ""; pool: str = "cls"; maxlen: int = 512
HERE = Path(__file__).resolve().parent
M = os.environ.get("MODELS_DIR", str(HERE.parent / "data" / "models"))  # each model: tokenizer.json + onnx/model.onnx
BGE_Q = "Represent this sentence for searching relevant passages: "
SPECS = {s.name: s for s in [
    Spec("all-minilm-l6-v2", f"{M}/all-MiniLM-L6-v2", 384, pool="mean", maxlen=256),
    Spec("bge-small-en-v1.5", f"{M}/bge-small-en-v1.5", 384, BGE_Q),
    Spec("bge-base-en-v1.5", f"{M}/bge-base-en-v1.5", 768, BGE_Q),
    # The same weights as the shipped default, ollama's snowflake-arctic-embed:33m, run through ONNX.
    Spec("snowflake-arctic-embed-s", f"{M}/snowflake-arctic-embed-s", 384, BGE_Q),
]}
CACHE = Path(os.environ.get("EMB_CACHE", str(HERE.parent / "data" / "embcache.sqlite")))

class LocalCache:
    def __init__(self, model=None):
        self.spec = SPECS[model or os.environ.get("EMB_MODEL", "bge-small-en-v1.5")]
        self.tok = Tokenizer.from_file(f"{self.spec.repo}/tokenizer.json")
        self.tok.enable_truncation(self.spec.maxlen)
        self.tok.enable_padding()
        so = ort.SessionOptions(); so.intra_op_num_threads = int(os.environ.get("EMB_THREADS", "4"))
        self.sess = ort.InferenceSession(f"{self.spec.repo}/onnx/model.onnx", so, providers=["CPUExecutionProvider"])
        self.inputs = {i.name for i in self.sess.get_inputs()}
        self.db = sqlite3.connect(CACHE, timeout=600)
        self.db.execute("CREATE TABLE IF NOT EXISTS e(k BLOB PRIMARY KEY, v BLOB)")

    def key(self, text, query):
        p = self.spec.query if query else self.spec.doc
        return hashlib.sha1(f"{self.spec.name}\0{p}{text}".encode()).digest()

    def _run(self, texts):
        enc = self.tok.encode_batch(texts)
        ids = np.array([e.ids for e in enc], dtype=np.int64); mask = np.array([e.attention_mask for e in enc], dtype=np.int64)
        feed = {"input_ids": ids, "attention_mask": mask}
        if "token_type_ids" in self.inputs: feed["token_type_ids"] = np.zeros_like(ids)
        h = self.sess.run(None, feed)[0]
        v = h[:, 0] if self.spec.pool == "cls" else (h * mask[..., None]).sum(1) / mask.sum(1, keepdims=True)
        return v / np.linalg.norm(v, axis=1, keepdims=True)

    def __call__(self, texts, query=False):
        keys = [self.key(t, query) for t in texts]
        have = {}
        for i in range(0, len(keys), 500):
            c = keys[i:i + 500]
            have.update(self.db.execute(f"SELECT k, v FROM e WHERE k IN ({','.join('?' * len(c))})", c).fetchall())
        miss = list({k: t for k, t in zip(keys, texts) if k not in have}.items())
        p = self.spec.query if query else self.spec.doc
        miss.sort(key=lambda kt: len(kt[1]))  # length-sorted batches waste less padding
        for i in range(0, len(miss), 64):
            part = miss[i:i + 64]
            vecs = self._run([p + t for _, t in part])
            rows = [(k, array("f", v.astype(np.float32)).tobytes()) for (k, _), v in zip(part, vecs)]
            self.db.executemany("INSERT OR REPLACE INTO e VALUES (?, ?)", rows); have.update(rows)
            if i % 6400 == 0: self.db.commit()
        self.db.commit()
        return [array("f", have[k]).tolist() for k in keys]
