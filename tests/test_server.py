"""the remote server end to end: a real uvicorn on a free port, the MCP SDK's own client, a hashed bag-of-words
embedder instead of a model. checks keys, tenant isolation, the url-key option and that the tools behave as
they do locally."""

import asyncio
import json
import socket
import threading
import time

import httpx2 as httpx  # the http client the MCP SDK itself uses
import pytest

pytest.importorskip("uvicorn")
from mcp.client.client import Client  # noqa: E402
from mcp.client.streamable_http import streamable_http_client  # noqa: E402

from qenlo_memory.server import KeyRing, build, main  # noqa: E402

from test_concurrency import HashEmbed  # noqa: E402


@pytest.fixture(scope="module")
def server(tmp_path_factory):
    import uvicorn

    data = tmp_path_factory.mktemp("data")
    keys = KeyRing(data / "keys.json", env_token="single-user-token")
    alice, bob = keys.add("alice", agent="phone"), keys.add("bob")
    app, tenants = build(data, HashEmbed(), keys, url_keys=True)
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    srv = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning"))
    t = threading.Thread(target=srv.run, daemon=True)
    t.start()
    for _ in range(100):
        if srv.started:
            break
        time.sleep(0.05)
    yield {"url": f"http://127.0.0.1:{port}", "alice": alice, "bob": bob, "data": data, "keys": keys}
    srv.should_exit = True
    t.join(5)
    tenants.close()


def tool(base: str, name: str, args: dict, key: str | None = None, path: str = "/mcp") -> str:
    async def go():
        headers = {"Authorization": f"Bearer {key}"} if key else {}
        async with httpx.AsyncClient(headers=headers, timeout=30) as http:
            async with Client(streamable_http_client(base + path, http_client=http)) as c:
                r = await c.call_tool(name, args)
                return "\n".join(getattr(x, "text", "") for x in r.content)
    return asyncio.run(go())


def test_health_is_open_and_mcp_needs_a_key(server):
    assert httpx.get(server["url"] + "/health").json() == {"ok": True}
    r = httpx.post(server["url"] + "/mcp", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    assert r.status_code == 401
    r = httpx.post(server["url"] + "/mcp", headers={"Authorization": "Bearer nope"}, json={})
    assert r.status_code == 401


def test_remember_and_recall_over_http(server):
    out = tool(server["url"], "remember", {"text": "the staging database lives in eu-west-1", "kind": "semantic"}, server["alice"])
    assert out.startswith("remembered #"), out
    out = tool(server["url"], "recall", {"query": "where is the staging database"}, server["alice"])
    assert "eu-west-1" in out


def test_tenants_never_see_each_other(server):
    tool(server["url"], "remember", {"text": "bob keeps his deploy notes in the wiki", "kind": "semantic"}, server["bob"])
    assert "eu-west-1" not in tool(server["url"], "recall", {"query": "staging database"}, server["bob"])
    assert "wiki" not in tool(server["url"], "recall", {"query": "deploy notes wiki"}, server["alice"])
    assert (server["data"] / "tenants" / "alice").is_dir() and (server["data"] / "tenants" / "bob").is_dir()


def test_agent_name_comes_from_the_client(server):
    tool(server["url"], "remember", {"text": "agent name probe for the handshake", "kind": "episodic"}, server["alice"])
    out = tool(server["url"], "recent", {"n": 1}, server["alice"])
    assert "by mcp |" in out  # what the SDK's client calls itself; real clients say claude-code, cursor...


def test_env_token_is_tenant_default(server):
    tool(server["url"], "remember", {"text": "single user memory about tea", "kind": "semantic"}, "single-user-token")
    assert (server["data"] / "tenants" / "default").is_dir()


def test_key_in_url_for_clients_without_headers(server):
    out = tool(server["url"], "recall", {"query": "staging database"}, path=f"/k/{server['alice']}/mcp")
    assert "eu-west-1" in out
    r = httpx.post(server["url"] + "/k/wrong/mcp", json={})
    assert r.status_code == 401


def test_errors_come_back_as_text_not_crashes(server):
    out = tool(server["url"], "remember", {"text": "x", "kind": "not-a-kind"}, server["alice"])
    assert "kind must be one of" in out


def test_revoked_key_stops_working(server, capsys):
    key = server["keys"].add("carol")
    assert tool(server["url"], "recent", {}, key) is not None
    h = next(h for h, k in json.loads(server["keys"].path.read_text()).items() if k["tenant"] == "carol")
    main(["--data", str(server["data"]), "key", "revoke", h[:12]])
    assert "revoked 1" in capsys.readouterr().out
    time.sleep(0.05)
    r = httpx.post(server["url"] + "/mcp", headers={"Authorization": f"Bearer {key}"}, json={})
    assert r.status_code == 401


def test_import_from_this_machine_to_the_server(server):
    from qenlo_memory.importers import read, send

    items = read("- carol imports her notes in batches\n- carol imports her notes in batches\n- the second note is about kayaks")
    key = server["keys"].add("carol")
    assert send(server["url"], key, items, batch=2) == {"added": 2, "skipped": 1}
    assert send(server["url"].rstrip("/") + "/", key, items) == {"added": 0, "skipped": 3}  # a rerun adds nothing
    assert "kayaks" in tool(server["url"], "recall", {"query": "kayaks"}, key)
    assert "kayaks" not in tool(server["url"], "recall", {"query": "kayaks"}, server["alice"])
    assert "at most 500" in tool(server["url"], "import_memories", {"items": [{"text": "x"}] * 501}, key)


def test_import_command_sends_a_file(server, tmp_path, capsys):
    from qenlo_memory.cli import main as cli

    key = server["keys"].add("dave")
    notes = tmp_path / "notes.md"
    notes.write_text("# dave\n- dave's boat is called Wren\n", encoding="utf-8")
    cli(["import", str(notes), "--to", server["url"], "--key", key])
    assert "imported 1 memories" in capsys.readouterr().out
    assert "Wren" in tool(server["url"], "recall", {"query": "boat name"}, key)
    empty = tmp_path / "empty.json"
    empty.write_text('[{"title": "a chat, not a memory"}]', encoding="utf-8")
    with pytest.raises(SystemExit, match="found no memories"):
        cli(["import", str(empty), "--to", server["url"], "--key", key])
    with pytest.raises(SystemExit, match="failed: the server refused the key. running it again is safe"):
        cli(["import", str(notes), "--to", server["url"], "--key", "wrong"])


def test_bad_tenant_names_are_refused(tmp_path):
    with pytest.raises(ValueError):
        KeyRing(tmp_path / "keys.json").add("../etc")


def test_idle_stores_are_closed_even_behind_a_busy_one(tmp_path):
    from qenlo_memory.server import Tenants

    t = Tenants(tmp_path, HashEmbed(), max_open=1)
    with t.use("a"):
        with t.use("b"):
            pass
        # a is busy and older; b is idle and over the cap, so b closes and a stays
        assert [n for n, e in t.entries.items() if e["store"] is not None] == ["a"]
    t.close()


def test_key_edits_keep_each_other(tmp_path):
    keys = KeyRing(tmp_path / "keys.json")
    tokens = []
    threads = [threading.Thread(target=lambda: tokens.append(keys.add("t"))) for _ in range(20)]
    for th in threads:
        th.start()
    for th in threads:
        th.join()
    assert all(keys.lookup(tok) for tok in tokens) and len(tokens) == 20


def test_key_lock_uses_msvcrt_without_fcntl(tmp_path, monkeypatch):
    """windows has no fcntl; the key-file lock falls back to msvcrt there. checked here with a stand-in module."""
    import sys
    import types

    from qenlo_memory.server import _lock_file

    calls = []
    fake = types.SimpleNamespace(LK_LOCK=1, LK_UNLCK=0, locking=lambda fd, mode, n: calls.append((mode, n)))
    monkeypatch.setitem(sys.modules, "fcntl", None)  # makes `import fcntl` raise ImportError
    monkeypatch.setitem(sys.modules, "msvcrt", fake)
    with open(tmp_path / "keys.lock", "w+") as f:
        unlock = _lock_file(f)
        assert calls == [(1, 1)]
        unlock()
    assert calls == [(1, 1), (0, 1)]


def test_scoped_lookup_and_facets_over_mcp(server):
    key = server["keys"].add("lookup-test")
    def request(name, **args):
        return tool(server["url"], name, args, key)

    assert "expect=0" in request("lookup", key="branch", project="website")
    assert "remembered #1" in request("remember", key="branch", project="website", text="main branch", expect=0)
    assert "#1 " in request("lookup", key="branch", project="website")
    assert "expect=0" in request("lookup", key="branch")
    assert "website" in request("facets")
    assert "not saved" in request("remember", key="branch", project="website", text="other branch", expect=0)
    assert "remembered #2" in request("remember", text="the staging database listens on port 5432")
    reply = request("remember", text="the staging database listens on port 5433")
    assert "CONFLICT" in reply and "expect=3" in reply and "--replaces" not in reply
    assert "main branch" in request("context", project="website")
    assert "confirmed #2" not in request("confirm", id=2, expect=1)
    assert "confirmed #2" in request("confirm", id=2, expect=3)
