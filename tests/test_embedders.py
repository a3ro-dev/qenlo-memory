"""the server's embedders. the openai-shaped one runs against a stub endpoint; the onnx one only when the model
files are on disk (QENLO_MEMORY_ONNX_DIR), which the docker build and the server CI job provide."""

import json
import math
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

from qenlo_memory.embedders import ONNX, OpenAIEmbedder, from_env


@pytest.fixture
def stub():
    seen = []

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            seen.append({"auth": self.headers.get("Authorization"), **body})
            if body["model"] == "flaky" and len(seen) == 1:
                self.send_response(429)
                self.end_headers()
                return
            dim = body.get("dimensions", 8)
            data = [{"index": i, "embedding": [float(len(t) + j) for j in range(dim)]} for i, t in enumerate(body["input"])]
            out = json.dumps({"data": data[::-1]}).encode()  # out of order on purpose: sorting by index is our job
            self.send_response(200)
            self.send_header("Content-Length", str(len(out)))
            self.end_headers()
            self.wfile.write(out)

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_port}/v1", seen
    srv.shutdown()


def test_openai_shape(stub):
    url, seen = stub
    e = OpenAIEmbedder(url, "some-model", key="sk-test", dim=4, query="q: ", doc="d: ")
    assert e.model.startswith("openai:some-model@4+doc:") and e.dim == 4
    vs = e(["a", "bbb"], query=True)
    assert seen[-1]["input"] == ["q: a", "q: bbb"] and seen[-1]["dimensions"] == 4 and seen[-1]["auth"] == "Bearer sk-test"
    assert all(abs(math.hypot(*v) - 1) < 1e-6 for v in vs)
    for text, v in zip(["q: a", "q: bbb"], vs):  # the stub answers in reverse, so this checks we put them back in order
        raw = [float(len(text) + j) for j in range(4)]
        assert v == pytest.approx([x / math.hypot(*raw) for x in raw])


def test_openai_retries_rate_limits(stub):
    url, seen = stub
    assert OpenAIEmbedder(url, "flaky").dim == 8 and len(seen) == 2


def test_openai_reports_bad_endpoint():
    with pytest.raises(RuntimeError, match="isn't reachable"):
        OpenAIEmbedder("http://127.0.0.1:9/v1", "m")


def test_from_env_explains_a_missing_model(tmp_path):
    with pytest.raises(ValueError, match="fetch-model"):
        from_env({"QENLO_MEMORY_ONNX_DIR": str(tmp_path)})
    with pytest.raises(ValueError, match="must be one of"):
        from_env({"QENLO_MEMORY_ONNX_MODEL": "nope"})


ONNX_DIR = os.environ.get("QENLO_MEMORY_ONNX_DIR", "")


@pytest.mark.skipif(not (Path(ONNX_DIR) / "onnx" / "model.onnx").exists(), reason="no onnx model on disk")
def test_onnx_ranks_the_right_passage():
    pytest.importorskip("onnxruntime")
    e = from_env({"QENLO_MEMORY_ONNX_DIR": ONNX_DIR, "QENLO_MEMORY_ONNX_MODEL": os.environ.get("QENLO_MEMORY_ONNX_MODEL", "bge-small-en-v1.5")})
    assert e.dim == 384 and e.model.startswith("onnx:")
    docs = e(["The staging database listens on port 5433.", "Aero likes pnpm.", "Never deploy on Fridays."])
    q = e(["which port is staging on"], query=True)[0]
    scores = [sum(a * b for a, b in zip(q, d)) for d in docs]
    assert scores.index(max(scores)) == 0


def test_catalog_is_pinned():
    for spec in ONNX.values():
        assert len(spec.revision) == 40 and all(len(h) == 64 for h in spec.files.values())


def test_a_new_doc_prefix_changes_the_model_name(stub):
    url, _ = stub
    plain, prefixed = OpenAIEmbedder(url, "m"), OpenAIEmbedder(url, "m", doc="passage: ")
    assert plain.model == "openai:m" and prefixed.model.startswith("openai:m+doc:")
