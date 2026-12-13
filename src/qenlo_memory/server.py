"""qenlo-memory as a remote MCP server: streamable HTTP, API keys, one memory store per tenant.

the local install is one daemon per machine that agents reach through a stdio MCP server or the CLI. this is the
same store behind an HTTP endpoint, for agents that can't run anything on your machine (ChatGPT, claude.ai, a
phone app, a CI job) or for a team that wants one shared memory.

    agent ──https──> /mcp ──> auth: Bearer key -> tenant ──> Tenants: one Store per tenant, opened lazily
                                                                 └─ embedder shared by all tenants (onnx, openai or ollama)

- tenants are directories, data/tenants/<name>/, each a normal store (sqlite + qenlo collection). nothing is
  shared between them, so one tenant can never see another's memories. inside a tenant, agent and project
  work as they do locally.
- keys are random tokens; keys.json keeps only their sha256. QENLO_MEMORY_TOKEN adds one key for tenant
  "default", which is all a single-user deploy needs.
- the server is stateless streamable HTTP: no MCP session survives between requests, so restarts and proxies
  don't break clients. qenlo still holds one process lock per collection, so run ONE replica per data volume.

docs/deploy.md has the plan behind this, every setting, and how to connect each client.
"""

from __future__ import annotations

import argparse
import contextlib
import contextvars
import hashlib
import json
import os
import re
import secrets
import sys
import threading
import time
from collections import OrderedDict
from pathlib import Path

TENANT = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}")
IMPORT_BATCH = 500  # memories per import_memories call: one call embeds them all, so this bounds how long it takes
# the caller of the current request, set by the auth middleware and read by the tools. anyio copies context
# into the worker thread that runs a sync tool, and the stateless transport runs each request inside the
# request's own task, so the value set in the middleware is the one the tool sees.
caller: contextvars.ContextVar[dict | None] = contextvars.ContextVar("caller", default=None)


def digest(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def _lock_file(f):
    """hold an exclusive lock on an open file until the returned function is called. flock on linux and macos,
    msvcrt on windows (a one-byte lock at offset 0, retried until the other process lets go)."""
    try:
        import fcntl
    except ImportError:
        import msvcrt

        f.seek(0)
        while True:
            try:
                msvcrt.locking(f.fileno(), msvcrt.LK_LOCK, 1)  # blocks about 10 s, then raises; just keep waiting
                break
            except OSError:
                continue

        def unlock():
            f.seek(0)
            msvcrt.locking(f.fileno(), msvcrt.LK_UNLCK, 1)

        return unlock
    fcntl.flock(f, fcntl.LOCK_EX)
    return lambda: fcntl.flock(f, fcntl.LOCK_UN)


class KeyRing:
    """API keys -> tenant. keys.json maps sha256(key) to {"tenant", "agent", "created"}; it's re-read when it
    changes, so `qenlo-memory-server key add` on a running server takes effect without a restart."""

    def __init__(self, path: Path, env_token: str = ""):
        self.path, self.env = path, {digest(env_token): {"tenant": "default", "agent": ""}} if env_token else {}
        self.keys, self.seen, self.lock = {}, None, threading.Lock()

    def _load(self) -> dict:
        try:
            mtime = self.path.stat().st_mtime_ns
        except FileNotFoundError:
            return self.env
        with self.lock:
            if mtime != self.seen:
                try:
                    self.keys, self.seen = json.loads(self.path.read_text(encoding="utf-8") or "{}"), mtime
                except (OSError, ValueError) as e:  # unreadable or half-edited by hand: keep the last good keys
                    print(f"can't read {self.path}, keeping the keys loaded before: {e}", file=sys.stderr, flush=True)
            return self.env | self.keys

    def lookup(self, token: str) -> dict | None:
        return self._load().get(digest(token)) if token else None

    def add(self, tenant: str, agent: str = "") -> str:
        if not TENANT.fullmatch(tenant):
            raise ValueError("tenant: lowercase letters, digits, - and _, up to 64, starting with a letter or digit")
        token = "qm_" + secrets.token_urlsafe(32)
        with self._editing() as keys:
            keys[digest(token)] = {"tenant": tenant, "agent": agent, "created": int(time.time())}
        return token

    def revoke(self, prefix: str) -> int:
        """drop every key whose sha256 starts with prefix (key list shows the first 12 characters)."""
        with self._editing() as keys:
            gone = [k for k in keys if k.startswith(prefix)] if len(prefix) >= 8 else []
            for k in gone:
                del keys[k]
        return len(gone)

    @contextlib.contextmanager
    def _editing(self):
        """read, change and write keys.json under one lock, so two key commands at once can't undo each other
        (an add that read the file before a revoke would otherwise write the revoked key back)."""
        self.path.parent.mkdir(parents=True, exist_ok=True)
        fd = os.open(self.path.with_suffix(".lock"), os.O_RDWR | os.O_CREAT, 0o600)
        self._give_to_owner(fd)
        with os.fdopen(fd, "r+") as lock:
            unlock = _lock_file(lock)
            try:
                keys = self._load_file()
                yield keys
                self._save(keys)
            finally:
                unlock()

    def _load_file(self) -> dict:
        try:
            return json.loads(self.path.read_text(encoding="utf-8") or "{}")
        except FileNotFoundError:
            return {}

    def _save(self, keys: dict) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(keys, f, indent=2)
            self._give_to_owner(f.fileno())
        tmp.replace(self.path)

    def _give_to_owner(self, fd: int) -> None:
        """run as root (fly ssh console, docker exec), hand a file we write to whoever owns the data directory,
        or the server, which runs as an ordinary user, couldn't read the keys any more."""
        if hasattr(os, "geteuid") and os.geteuid() == 0:
            owner = self.path.parent.stat()
            os.fchown(fd, owner.st_uid, owner.st_gid)


class Tenants:
    """one open Store per tenant, opened on first use. at most max_open stay open; the least recently used idle
    one is closed to make room, and reopened from disk when it's needed again."""

    def __init__(self, root: Path, embed, max_open: int = 64):
        self.root, self.embed, self.max_open = root, embed, max_open
        self.lock, self.entries = threading.Lock(), OrderedDict()

    @contextlib.contextmanager
    def use(self, name: str):
        from .store import Store

        with self.lock:
            entry = self.entries.setdefault(name, {"store": None, "busy": 0, "open": threading.Lock()})
            entry["busy"] += 1
            self.entries.move_to_end(name)
        try:
            with entry["open"]:  # opening can re-embed a whole store; other tenants don't wait for it
                if entry["store"] is None:
                    entry["store"] = Store(self.root / name, self.embed)
            yield entry["store"]
        finally:
            with self.lock:
                entry["busy"] -= 1
                self._evict()

    def _evict(self) -> None:
        excess = sum(e["store"] is not None for e in self.entries.values()) - self.max_open
        for name in list(self.entries):  # least recently used first; busy stores stay open
            if excess <= 0:
                break
            entry = self.entries[name]
            if entry["store"] is not None and entry["busy"] == 0:
                entry["store"].close()
                del self.entries[name]
                excess -= 1

    def close(self) -> None:
        with self.lock:
            for entry in self.entries.values():
                if entry["store"] is not None:
                    entry["store"].close()
            self.entries.clear()


class Auth:
    """ASGI middleware in front of the MCP app. /health is open; everything else needs a key, as
    `Authorization: Bearer <key>`, or, with url_keys on, in the path: /k/<key>/mcp (for clients like ChatGPT
    that can't send a header). the path form puts the key in the URL, so it can land in proxy and access logs."""

    def __init__(self, app, keys: KeyRing, url_keys: bool = False):
        self.app, self.keys, self.url_keys = app, keys, url_keys

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        path = scope["path"]
        if path == "/health":
            return await _json(send, 200, {"ok": True})
        token = ""
        auth = dict(scope["headers"]).get(b"authorization", b"").decode("latin-1")
        if auth[:7].lower() == "bearer ":
            token = auth[7:].strip()
        elif self.url_keys and (m := re.fullmatch(r"/k/([^/]+)(/.*)", path)):
            token, path = m[1], m[2]
            scope = {**scope, "path": path, "raw_path": path.encode()}
        who = self.keys.lookup(token)
        if who is None:
            return await _json(send, 401, {"error": "missing or unknown API key"})
        reset = caller.set(who)
        try:
            await self.app(scope, receive, send)
        finally:
            caller.reset(reset)


async def _json(send, code: int, body: dict) -> None:
    data = json.dumps(body).encode()
    await send({"type": "http.response.start", "status": code,
                "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(data)).encode())]})
    await send({"type": "http.response.body", "body": data})


def build(data: Path, embed, keys: KeyRing, url_keys: bool = False, allowed_hosts: list[str] | None = None,
          max_open: int = 64):
    """the whole server as one ASGI app, plus the Tenants it serves (close them on shutdown)."""
    from mcp.server.mcpserver import Context, MCPServer
    from mcp.server.transport_security import TransportSecuritySettings

    from .cli import OPS, client_name
    from .importers import normalize
    from .store import Conflict
    from .tools import register

    tenants = Tenants(data / "tenants", embed, max_open)

    def call(op: str, **body):
        who = caller.get()
        if who is None:  # only reachable if the app is mounted without Auth in front of it
            raise RuntimeError("no tenant for this request")
        if not TENANT.fullmatch(who["tenant"]):  # keys.json can be edited by hand; never let it point outside tenants/
            raise RuntimeError("this key's tenant name is invalid")
        if op not in OPS:
            raise RuntimeError(f"unknown op {op}")
        try:
            with tenants.use(who["tenant"]) as store:
                return getattr(store, op)(**body)
        except (ValueError, KeyError, TypeError) as e:  # the same messages the local daemon sends back
            raise RuntimeError(str(e).strip("'\"")) from None
        except Conflict as e:
            raise RuntimeError(str(e)) from None

    def who(ctx: Context) -> str:
        name = client_name(ctx)
        if name != "unknown":
            return name
        return (caller.get() or {}).get("agent") or "remote"

    app = MCPServer("qenlo-memory")
    register(app, call, who, "")

    @app.tool()
    def import_memories(items: list[dict]) -> str:
        """Bulk-add memories from an export, up to 500 per call; `qenlo-memory import FILE --to URL` sends a whole
        export this way. To save one memory, use remember instead.
        Each item: {text, kind?, project?, key?, agent?, created?}; mem0, Zep and Letta field names work too.
        Exact duplicates are skipped. Replies with json: {"added": n, "skipped": n}."""
        if len(items) > IMPORT_BATCH:
            return f"not imported: send at most {IMPORT_BATCH} items per call"
        rows = normalize(items)
        r = call("remember_many", items=rows, agent="import") if rows else {"added": 0, "skipped": 0}
        return json.dumps({"added": r["added"], "skipped": r["skipped"] + len(items) - len(rows)})

    # dns rebinding protection only matters for a server a browser on the same machine can reach by name;
    # a public server checks the key instead. allowed_hosts turns the host check on for those who want it.
    security = TransportSecuritySettings(enable_dns_rebinding_protection=bool(allowed_hosts), allowed_hosts=allowed_hosts or [])
    http = app.streamable_http_app(stateless_http=True, json_response=True, transport_security=security, host="0.0.0.0")
    return Auth(http, keys, url_keys), tenants


def run(a) -> None:
    import uvicorn

    from .embedders import from_env

    data = Path(a.data)
    keys = KeyRing(data / "keys.json", os.environ.get("QENLO_MEMORY_TOKEN", ""))
    if not keys._load():
        raise SystemExit(f"no API keys. set QENLO_MEMORY_TOKEN, or run: qenlo-memory-server --data {data} key add <tenant>")
    embed = from_env()
    hosts = [h for h in os.environ.get("QENLO_MEMORY_ALLOWED_HOSTS", "").split(",") if h]
    app, tenants = build(data, embed, keys, os.environ.get("QENLO_MEMORY_URL_KEYS") == "1", hosts,
                         int(os.environ.get("QENLO_MEMORY_MAX_OPEN", "64")))
    print(f"qenlo-memory server on http://{a.host}:{a.port}/mcp, data {data}, embedder {embed.model} ({embed.dim}d)", flush=True)
    try:
        uvicorn.run(app, host=a.host, port=a.port, log_level="warning", proxy_headers=True, forwarded_allow_ips="*")
    finally:
        tenants.close()


def main(argv: list[str] | None = None) -> None:
    p = argparse.ArgumentParser(prog="qenlo-memory-server", description="qenlo-memory as a remote MCP server")
    p.add_argument("--data", default=os.environ.get("QENLO_MEMORY_DATA", "/data"), help="where tenants and keys live")
    sub = p.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run", help="serve MCP over streamable HTTP at /mcp")
    r.add_argument("--host", default=os.environ.get("HOST", "0.0.0.0"))
    r.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8080")))
    k = sub.add_parser("key", help="API keys")
    ks = k.add_subparsers(dest="action", required=True)
    ka = ks.add_parser("add", help="make a key for a tenant (new or existing) and print it once")
    ka.add_argument("tenant")
    ka.add_argument("--agent", default="", help="name memories are written under when the client doesn't say")
    ks.add_parser("list", help="every key's hash prefix, tenant and creation date")
    ks.add_parser("revoke", help="delete keys by hash prefix (8+ characters, from key list)").add_argument("prefix")
    f = sub.add_parser("fetch-model", help="download a catalogued onnx model and check its sha256")
    f.add_argument("name")
    f.add_argument("--to", default="/models")
    a = p.parse_args(argv)

    if a.cmd == "run":
        return run(a)
    if a.cmd == "fetch-model":
        from .embedders import fetch

        return print(f"ok: {fetch(a.name, a.to)}")
    keys = KeyRing(Path(a.data) / "keys.json")
    if a.action == "add":
        print(keys.add(a.tenant, a.agent))
        print(f"that's the only time this key is shown. tenant {a.tenant}, keys in {keys.path}", file=sys.stderr)
    elif a.action == "list":
        for h, k in keys._load_file().items():
            print(f"{h[:12]}  {k['tenant']:<20} {k.get('agent') or '-':<12} {time.strftime('%Y-%m-%d', time.gmtime(k['created']))}")
    elif a.action == "revoke":
        print(f"revoked {keys.revoke(a.prefix)} key(s)")


if __name__ == "__main__":
    main()
