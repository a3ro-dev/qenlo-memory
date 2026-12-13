"""Makes the on-device embedding model the app ships: BAAI/bge-small-en-v1.5, int8 dynamic quantization.

    python android/scripts/prepare_model.py [--from DIR] [--out android/app/src/main/assets/model]

Without --from it downloads the two files from Hugging Face. Either way both are checked against the
SHA-256 below before anything is written, so a build can't silently ship a different model.
The quantized file is what the app loads (34 MB instead of 127 MB). Its retrieval cost against the fp32
model is measured in android/engine/README.md, not assumed.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import tempfile
import urllib.request
from pathlib import Path

REPO = "https://huggingface.co/BAAI/bge-small-en-v1.5/resolve/main"  # FILES' sha256 pin the content
FILES = {  # path in the BAAI repo -> sha256 (the same files research/ benchmarks with)
    "onnx/model.onnx": "828e1496d7fabb79cfa4dcd84fa38625c0d3d21da474a00f08db0f559940cf35",
    "vocab.txt": "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3",
}
SPEC = {
    "name": "bge-small-en-v1.5-int8",
    "dim": 384,
    "pooling": "cls",
    "max_tokens": 512,
    "lowercase": True,
    # bge v1.5 wants this prefix on queries only (models.py ARCTIC carries the same string)
    "query_prefix": "Represent this sentence for searching relevant passages: ",
    "doc_prefix": "",
}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(rel: str, src: Path | None, tmp: Path) -> Path:
    if src:
        path = src / rel
    else:
        path = tmp / Path(rel).name
        print(f"downloading {rel}")
        urllib.request.urlretrieve(f"{REPO}/{rel}", path)
    got = sha256(path)
    if got != FILES[rel]:
        raise SystemExit(f"{rel}: sha256 {got}, expected {FILES[rel]}. refusing to build with it")
    return path


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--from", dest="src", type=Path, help="a local copy of the BAAI repo")
    ap.add_argument("--out", type=Path, default=Path(__file__).resolve().parents[1] / "app/src/main/assets/model")
    a = ap.parse_args()
    from onnxruntime.quantization import QuantType, quantize_dynamic

    a.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as t:
        tmp = Path(t)
        model, vocab = fetch("onnx/model.onnx", a.src, tmp), fetch("vocab.txt", a.src, tmp)
        quantize_dynamic(model, a.out / "model.onnx", weight_type=QuantType.QInt8)
        shutil.copyfile(vocab, a.out / "vocab.txt")
    spec = {**SPEC, "model_sha256": sha256(a.out / "model.onnx"), "vocab_sha256": FILES["vocab.txt"]}
    (a.out / "model.json").write_text(json.dumps(spec, indent=2) + "\n")
    print(f"wrote {a.out}: model.onnx {(a.out / 'model.onnx').stat().st_size / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
