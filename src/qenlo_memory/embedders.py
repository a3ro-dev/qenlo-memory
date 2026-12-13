"""embedders for a server that has no ollama next to it.

the local daemon embeds through ollama (store.Embedder). a deployed server usually can't: a container host has no
GPU and no ollama, and running one beside the server doubles the memory bill. so the server picks one of:

- onnx:   a small open model run in-process on the CPU with onnx runtime. no network, no per-call cost.
          the docker image bakes bge-small-en-v1.5 in, the model behind the dec 2026 LongMemEval-S numbers.
- openai: any OpenAI-compatible /v1/embeddings endpoint (openai, together, deepinfra, a self-hosted TEI or vLLM,
          ollama's own /v1). costs per token, needs no RAM for a model.
- voyage, jina, mistral, cohere, gemini: the same, with that provider's url, default model, key variable and
          request fields filled in (PROVIDERS), so switching provider is one setting.
- ollama: the local daemon's embedder, for a server that does run next to ollama.

every embedder has the interface Store uses: .model (written to vectors.model; a different name makes the store
re-embed from sqlite on open), .dim, .device, and __call__(texts, query=False) -> list of unit vectors.
"""

from __future__ import annotations

import hashlib
import json
import math
import os
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

BGE_QUERY = "Represent this sentence for searching relevant passages: "


@dataclass(frozen=True)
class OnnxModel:
    name: str
    repo: str  # hugging face repo
    revision: str  # pinned commit, so a rebuilt image gets the same weights
    dim: int
    files: dict  # path in the repo -> sha256 of that file at `revision`
    query: str = ""  # prefix for search queries
    doc: str = ""  # prefix for stored text
    pool: str = "cls"  # cls or mean
    maxlen: int = 512
    license: str = ""


ONNX = {m.name: m for m in [
    # 33M params, 384d, MIT. the embedder behind research/RESULTS-2026-12-12.md's LongMemEval-S table
    OnnxModel("bge-small-en-v1.5", "BAAI/bge-small-en-v1.5", "5c38ec7c405ec4b44b94cc5a9bb96e735b38267a", 384, {
        "tokenizer.json": "d241a60d5e8f04cc1b2b3e9ef7a4921b27bf526d9f6050ab90f9267a1f9e5c66",
        "onnx/model.onnx": "828e1496d7fabb79cfa4dcd84fa38625c0d3d21da474a00f08db0f559940cf35",
    }, BGE_QUERY, license="MIT"),
    # the same weights as ollama's snowflake-arctic-embed:33m, the local default. 33M params, 384d, Apache-2.0
    OnnxModel("snowflake-arctic-embed-s", "Snowflake/snowflake-arctic-embed-s", "e596f507467533e48a2e17c007f0e1dacc837b33", 384, {
        "tokenizer.json": "91f1def9b9391fdabe028cd3f3fcc4efd34e5d1f08c3bf2de513ebb5911a1854",
        "onnx/model.onnx": "579c1f1778a0993eb0d2a1403340ffb491c769247fb46acc4f5cf8ac5b89c1e1",
    }, BGE_QUERY, license="Apache-2.0"),
]}
DEFAULT_ONNX = "bge-small-en-v1.5"


def _doc_tag(doc: str, default: str) -> str:
    """a suffix for .model when stored text gets a non-default prefix. the store re-embeds when .model changes,
    so changing QENLO_MEMORY_DOC_PREFIX can't leave old and new vectors mixed in one collection."""
    return "" if doc == default else "+doc:" + hashlib.sha256(doc.encode()).hexdigest()[:8]


def _unit(v) -> list[float]:
    n = math.sqrt(sum(x * x for x in v)) or 1.0
    return [x / n for x in v]


class OnnxEmbedder:
    """a BERT-style embedding model on the CPU through onnx runtime. the directory holds tokenizer.json and
    onnx/model.onnx, as `qenlo-memory-server fetch-model` writes them."""

    device = "cpu (onnx runtime)"

    def __init__(self, directory: str | os.PathLike, spec: OnnxModel, threads: int = 0):
        import numpy as np
        import onnxruntime as ort
        from tokenizers import Tokenizer

        self.np, self.spec, self.dim = np, spec, spec.dim
        self.model = f"onnx:{spec.name}" + _doc_tag(spec.doc, ONNX[spec.name].doc if spec.name in ONNX else "")
        root = Path(directory)
        self.tok = Tokenizer.from_file(str(root / "tokenizer.json"))
        self.tok.enable_truncation(spec.maxlen)
        self.tok.enable_padding()
        ort.disable_telemetry_events()  # onnx runtime has a usage telemetry channel; a memory server keeps it off
        options = ort.SessionOptions()
        if threads:
            options.intra_op_num_threads = threads
        self.session = ort.InferenceSession(str(root / "onnx" / "model.onnx"), options, providers=["CPUExecutionProvider"])
        self.inputs = {i.name for i in self.session.get_inputs()}

    def __call__(self, texts: list[str], query: bool = False) -> list[list[float]]:
        prefix = self.spec.query if query else self.spec.doc
        out = []
        order = sorted(range(len(texts)), key=lambda i: len(texts[i]))  # similar lengths pad less
        for at in range(0, len(order), 32):
            part = order[at:at + 32]
            out += zip(part, self._run([prefix + texts[i] for i in part]))
        return [v for _, v in sorted(out)]

    def _run(self, texts: list[str]) -> list[list[float]]:
        np = self.np
        enc = self.tok.encode_batch(texts)
        ids = np.array([e.ids for e in enc], dtype=np.int64)
        mask = np.array([e.attention_mask for e in enc], dtype=np.int64)
        feed = {"input_ids": ids, "attention_mask": mask}
        if "token_type_ids" in self.inputs:
            feed["token_type_ids"] = np.zeros_like(ids)
        hidden = self.session.run(None, feed)[0]
        v = hidden[:, 0] if self.spec.pool == "cls" else (hidden * mask[..., None]).sum(1) / mask.sum(1, keepdims=True)
        v = v / np.linalg.norm(v, axis=1, keepdims=True)
        return v.astype(np.float32).tolist()


@dataclass(frozen=True)
class Provider:
    url: str
    model: str  # the default, used when QENLO_MEMORY_EMBED_MODEL is unset
    keys: tuple  # env variables that may hold the api key, first one set wins
    dim_field: str = "dimensions"  # the request field that shortens vectors, "" if the api has none
    query_fields: dict = field(default_factory=dict)  # extra request fields when embedding a search query
    doc_fields: dict = field(default_factory=dict)  # and when embedding stored text


# OpenAI-shaped /embeddings apis, checked against each provider's docs in dec 2026. the query/doc fields tell
# asymmetric models which side they embed, the way bge's query prefix does for the onnx models.
PROVIDERS = {
    "openai": Provider("https://api.openai.com/v1", "text-embedding-3-small", ("OPENAI_API_KEY",)),
    "voyage": Provider("https://api.voyageai.com/v1", "voyage-4-lite", ("VOYAGE_API_KEY",), "output_dimension",
                       {"input_type": "query"}, {"input_type": "document"}),
    "jina": Provider("https://api.jina.ai/v1", "jina-embeddings-v3", ("JINA_API_KEY",), "dimensions",
                     {"task": "retrieval.query"}, {"task": "retrieval.passage"}),
    "mistral": Provider("https://api.mistral.ai/v1", "mistral-embed", ("MISTRAL_API_KEY",), "output_dimension"),
    # cohere's compatibility api takes no dimensions and no input_type
    "cohere": Provider("https://api.cohere.ai/compatibility/v1", "embed-v4.0", ("COHERE_API_KEY", "CO_API_KEY"), ""),
    # gemini's compatibility api documents no dimensions field
    "gemini": Provider("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-embedding-001",
                       ("GEMINI_API_KEY", "GOOGLE_API_KEY"), ""),
}


class OpenAIEmbedder:
    """POST {base}/embeddings in the OpenAI shape. dim is probed once at start, so any model works."""

    device = "remote api"

    def __init__(self, base: str, model: str, key: str = "", dim: int = 0, query: str = "", doc: str = "",
                 provider: str = "openai"):
        spec = PROVIDERS[provider]
        if dim and not spec.dim_field:
            raise ValueError(f"{provider}'s embedding api can't shorten vectors; unset QENLO_MEMORY_EMBED_DIM")
        self.base, self.name, self.key, self.want, self.spec = base.rstrip("/"), model, key, dim, spec
        self.query, self.doc = query, doc
        self.model = f"{provider}:{model}" + (f"@{dim}" if dim else "") + _doc_tag(doc, "")
        self.dim = len(self(["probe"])[0])

    def __call__(self, texts: list[str], query: bool = False) -> list[list[float]]:
        prefix = self.query if query else self.doc
        extra = self.spec.query_fields if query else self.spec.doc_fields
        return [v for at in range(0, len(texts), 128) for v in self._post([prefix + t for t in texts[at:at + 128]], extra)]

    def _post(self, texts: list[str], extra: dict) -> list[list[float]]:
        body = {"model": self.name, "input": texts, **extra} | ({self.spec.dim_field: self.want} if self.want else {})
        headers = {"Content-Type": "application/json"} | ({"Authorization": f"Bearer {self.key}"} if self.key else {})
        request = urllib.request.Request(self.base + "/embeddings", json.dumps(body).encode(), headers)
        for attempt in range(4):
            try:
                with urllib.request.urlopen(request, timeout=60) as r:
                    data = json.load(r)["data"]
                return [_unit(d["embedding"]) for d in sorted(data, key=lambda d: d["index"])]
            except urllib.error.HTTPError as e:
                # rate limits and server hiccups are worth a retry. a bad key or model name isn't.
                if e.code not in (429, 500, 502, 503, 504) or attempt == 3:
                    raise RuntimeError(f"embedding api {self.base} answered {e.code}: {e.read()[:300].decode(errors='replace')}") from None
            except urllib.error.URLError as e:
                if attempt == 3:
                    raise RuntimeError(f"embedding api {self.base} isn't reachable: {e.reason}") from None
            time.sleep(0.5 * 2 ** attempt)
        raise AssertionError("unreachable")


def from_env(env=os.environ):
    """the embedder QENLO_MEMORY_EMBEDDER names: onnx (default), ollama, or an api in PROVIDERS. docs/deploy.md lists
    every variable."""
    kind = env.get("QENLO_MEMORY_EMBEDDER", "onnx")
    query, doc = env.get("QENLO_MEMORY_QUERY_PREFIX"), env.get("QENLO_MEMORY_DOC_PREFIX")
    if kind == "onnx":
        spec = ONNX.get(env.get("QENLO_MEMORY_ONNX_MODEL", DEFAULT_ONNX))
        if spec is None:
            raise ValueError(f"QENLO_MEMORY_ONNX_MODEL must be one of: {', '.join(ONNX)}")
        if query is not None or doc is not None:
            spec = OnnxModel(**{**spec.__dict__, "query": spec.query if query is None else query, "doc": spec.doc if doc is None else doc})
        directory = env.get("QENLO_MEMORY_ONNX_DIR") or str(Path("/models") / spec.name)
        if not (Path(directory) / "onnx" / "model.onnx").exists():
            raise ValueError(f"no onnx model in {directory}. run: qenlo-memory-server fetch-model {spec.name} --to {Path(directory).parent}")
        return OnnxEmbedder(directory, spec, int(env.get("QENLO_MEMORY_ONNX_THREADS", "0")))
    if kind in PROVIDERS:
        spec = PROVIDERS[kind]
        key = env.get("QENLO_MEMORY_EMBED_KEY") or next((env[k] for k in spec.keys if env.get(k)), "")
        return OpenAIEmbedder(env.get("QENLO_MEMORY_EMBED_URL", spec.url), env.get("QENLO_MEMORY_EMBED_MODEL", spec.model), key,
                              int(env.get("QENLO_MEMORY_EMBED_DIM", "0")), query or "", doc or "", kind)
    if kind == "ollama":
        from .store import Embedder

        return Embedder()
    raise ValueError(f"QENLO_MEMORY_EMBEDDER must be onnx, ollama, {', '.join(PROVIDERS)}")


def fetch(name: str, to: str | os.PathLike) -> Path:
    """download a catalogued onnx model at its pinned revision and check every file's sha256."""
    spec = ONNX[name]
    root = Path(to) / spec.name
    for path, want in spec.files.items():
        target = root / path
        if target.exists() and _sha256(target) == want:
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://huggingface.co/{spec.repo}/resolve/{spec.revision}/{path}"
        partial = target.with_suffix(target.suffix + ".part")
        with urllib.request.urlopen(url, timeout=600) as r, open(partial, "wb") as f:
            while chunk := r.read(1 << 20):
                f.write(chunk)
        got = _sha256(partial)
        if got != want:
            partial.unlink()
            raise RuntimeError(f"{url}: sha256 {got}, expected {want}")
        partial.replace(target)
    return root


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()
