"""Python's vectors for the embedding parity test, computed on this machine with this model.

The 8-bit model's numbers depend a little on the CPU (onnxruntime picks different int8 kernels) and on the exact
quantized file, so the Kotlin embedder is compared with Python on the same machine and model, not with vectors
saved elsewhere.

    python scripts/reference_vectors.py --model app/src/main/assets/model --out build/reference-vectors.json
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import BertWordPieceTokenizer

HERE = Path(__file__).resolve().parents[1]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", type=Path, required=True, help="folder with model.onnx and vocab.txt")
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args()
    texts = json.loads((HERE / "engine/src/test/resources/fixtures/embeddings.json").read_text())["texts"]
    tok = BertWordPieceTokenizer(str(a.model / "vocab.txt"), lowercase=True)  # bge-small's tokenizer settings
    tok.enable_truncation(512)
    sess = ort.InferenceSession(str(a.model / "model.onnx"), providers=["CPUExecutionProvider"])
    vecs = []
    for t in texts:
        ids = np.array([tok.encode(t).ids], dtype=np.int64)
        out = sess.run(None, {"input_ids": ids, "attention_mask": np.ones_like(ids), "token_type_ids": np.zeros_like(ids)})[0]
        v = out[0, 0]  # the [CLS] vector, L2-normalised, as the app uses it
        vecs.append((v / np.linalg.norm(v)).round(6).tolist())
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps({"texts": texts, "vectors": vecs}))
    sha = hashlib.sha256((a.model / "model.onnx").read_bytes()).hexdigest()
    print(f"wrote {len(vecs)} vectors to {a.out} (model.onnx sha256 {sha})")


if __name__ == "__main__":
    main()
