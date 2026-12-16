"""one daemon owns the store (qenlo allows a single process per collection). everything else talks to it."""

import argparse
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOME = Path(os.environ.get("QENLO_MEMORY_HOME", Path.home() / ".qenlo-memory"))
PORT = int(os.environ.get("QENLO_MEMORY_PORT", "7437"))
URL = f"http://127.0.0.1:{PORT}"
OPS = {"remember", "remember_many", "recall", "recent", "history", "review", "forget", "export", "stats", "context",
       "confirm", "pending", "changes", "check", "facets", "lookup"}
# a hidden console instead of none: children of a console-less process get a fresh, visible window.
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def token() -> str:
    """shared secret in the user's home, so a web page can't talk to the daemon on localhost."""
    path = HOME / "token"
    HOME.mkdir(parents=True, exist_ok=True)
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        os.write(fd, secrets.token_hex(24).encode())
        os.close(fd)
    except FileExistsError:
        pass
    for _ in range(50):  # another process may have created it a moment ago and not written yet
        value = path.read_text().strip()
        if value:
            return value
        time.sleep(0.02)
    raise RuntimeError(f"empty token file {path}")


def serve() -> None:
    key = token()
    # bind before opening the store, so a second daemon started by a race fails fast on the port.
    # on windows SO_REUSEADDR would let both bind the same port, so turn it off there.
    ThreadingHTTPServer.allow_reuse_address = sys.platform != "win32"
    # the default backlog is 5: a hundred agents connecting at once got their connections reset (research/src/load.py)
    ThreadingHTTPServer.request_queue_size = 1024
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    from .store import Store

    server.store = Store(HOME)
    server.key = key
    print(f"qenlo-memory listening on {URL}, home {HOME}", flush=True)
    from .updates import background
    background(HOME)
    server.serve_forever()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, code: int, body) -> None:
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.reply(200, {"ok": True, "pid": os.getpid()}) if self.path == "/health" else self.reply(404, {})

    def do_POST(self):
        if not secrets.compare_digest(self.headers.get("Authorization", ""), "Bearer " + self.server.key):
            return self.reply(401, {"error": "bad token"})
        op = self.path.strip("/")
        if op not in OPS:
            return self.reply(404, {"error": f"unknown op {op}"})
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
            self.reply(200, getattr(self.server.store, op)(**body))
        except (ValueError, KeyError, TypeError) as e:
            self.reply(400, {"error": str(e).strip("'\"")})
        except Exception as e:  # keep the daemon up, tell the caller what broke
            from .store import Conflict

            self.reply(409, {"error": str(e)}) if isinstance(e, Conflict) else self.reply(500, {"error": repr(e)})


def alive() -> bool:
    try:
        with urllib.request.urlopen(URL + "/health", timeout=1) as r:
            return json.load(r).get("ok") is True
    except (OSError, ValueError, AttributeError):
        return False


def ensure_daemon(wait: float = 180) -> None:
    if alive():
        return
    HOME.mkdir(parents=True, exist_ok=True)
    log = open(HOME / "daemon.log", "ab")
    windows = sys.platform == "win32"
    flags = NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP if windows else 0
    daemon = subprocess.Popen(
        [sys.executable, "-m", "qenlo_memory.cli", "serve"],
        stdin=subprocess.DEVNULL, stdout=log, stderr=log,
        creationflags=flags, start_new_session=not windows, close_fds=True,
    )
    deadline = time.time() + wait  # first start downloads the model, later starts take seconds
    while time.time() < deadline:
        if alive():
            return
        if daemon.poll() is not None:  # it died (ollama down, store locked...), no point waiting
            break
        time.sleep(0.3)
    raise RuntimeError(f"daemon did not come up, see {HOME / 'daemon.log'}")


def call(op: str, **body):
    # Session hooks must give control back even when the model is cold or stalled.
    hook = op == "context" and not body.get("query")
    ensure_daemon(wait=2 if hook else 180)
    request = urllib.request.Request(
        f"{URL}/{op}", json.dumps(body).encode(),
        {"Content-Type": "application/json", "Authorization": "Bearer " + token()},
    )
    try:
        with urllib.request.urlopen(request, timeout=2 if hook else 300) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        if e.code == 401:
            raise RuntimeError("daemon token mismatch. Check QENLO_MEMORY_HOME and QENLO_MEMORY_PORT.") from None
        if e.code == 404:
            raise RuntimeError(f"daemon lacks {op}. Restart it with qenlo-memory stop, then retry.") from None
        raise RuntimeError(json.load(e).get("error", str(e))) from None


def project_of(cwd: str | os.PathLike | None) -> str:
    path = Path(cwd or os.getcwd()).resolve()
    boring = {Path.home().resolve(), Path(path.anchor)}
    for parent in (path, *path.parents):
        if parent in boring:
            break
        git = parent / ".git"
        if git.is_dir():
            return parent.name
        if git.is_file():
            # A linked worktree's folder often includes the feature branch.
            try:
                pointer = git.read_text(encoding="utf-8").strip()
                target = parent / pointer.removeprefix("gitdir: ").strip()
                if pointer.startswith("gitdir: ") and target.parent.name == "worktrees" and target.is_dir():
                    return target.resolve().parents[2].name
            except (OSError, UnicodeError):
                pass
            return parent.name
    return "" if path in boring or path.name.lower() == "system32" else path.name


# what each client calls itself in the MCP handshake, mapped to the name you'd use.
# several agents share one config file (cursor ide + cursor-agent, codex cli + app), so the handshake
# is the only reliable way to tell who wrote a memory.
CLIENTS = {
    "claude-code": "claude-code", "codex-mcp-client": "codex", "cursor-vscode": "cursor",
    "gemini-cli-mcp-client": "gemini-cli", "antigravity-client": "antigravity", "opencode": "opencode",
    "qwen-code-mcp-client": "qwen", "Visual Studio Code": "vscode-copilot", "Kiro": "kiro", "claude-ai": "claude-desktop",
}


def shell_agent() -> str:
    """which harness's shell is running us. AI_AGENT is the shared convention ("claude-code_2-1-281_agent"),
    the rest are what each harness sets for its own commands."""
    if os.environ.get("QENLO_MEMORY_AGENT"):
        return os.environ["QENLO_MEMORY_AGENT"]
    if os.environ.get("AI_AGENT"):
        return os.environ["AI_AGENT"].split("_")[0]
    known = {"CLAUDECODE": "claude-code", "GEMINI_CLI": "gemini-cli", "CODEX_SANDBOX": "codex", "CURSOR_AGENT": "cursor",
             "CODEX_THREAD_ID": "codex", "OPENCODE": "opencode", "PI_CODING_AGENT_DIR": "pi"}
    return next((name for var, name in known.items() if os.environ.get(var)), "cli")


def parent_name() -> str:
    """antigravity's app, ide and agy cli all send the same client name. the parent process tells them apart."""
    if sys.platform != "win32":
        return ""
    out = subprocess.run(["tasklist", "/FI", f"PID eq {os.getppid()}", "/FO", "CSV", "/NH"], capture_output=True, text=True, creationflags=NO_WINDOW)
    return out.stdout.lower()


def show(rows: list[dict]) -> str:
    from .store import line

    return "\n".join(map(line, rows)) or "no memories matched."


def saved(r: dict, *, mcp: bool = False) -> str:
    """the plain reply to a remember, for agents: what happened, then anything it may have made stale."""
    from .store import line

    head = f"already remembered as #{r['id']} (by {r['agent']})" if r.get("duplicate") else f"remembered #{r['id']}"
    mid = r["id"]
    history = f"history(id={mid})" if mcp else f"qenlo-memory history {mid}"
    confirm = f"confirm(id={mid})" if mcp else f"qenlo-memory confirm {mid}"
    replace = "replaces=<id>" if mcp else "--replaces <id>"
    if r.get("replaced"):
        head += f", replacing #{r['replaced']} (see {history})"
    if r.get("tentative"):
        head += f" as tentative. Verify before using {confirm}."
    clash = [m for m in r.get("related") or [] if m.get("conflict")]
    if clash:
        verify = f"confirm(id=<older id>, expect={mid})" if mcp else f"qenlo-memory confirm <older id> --expect {mid}"
        head += (f"\nCONFLICT: #{mid} may contradict these older notes. Review both. If this updates one, repeat remember"
                 f" with {replace}. If both hold, use {verify}.\n"
                 + "\n".join(f"{line(m)}  <- {m['conflict']}" for m in clash))
    if rest := [m for m in r.get("related") or [] if not m.get("conflict")]:
        head += f"\nRelated memories. If #{mid} updates one, repeat remember with {replace}.\n" + show(rest)
    return head


def changed(rows: list[dict]) -> str:
    from .store import line

    return "\n\n".join(f"was: {line(c['old'])}\nnow: {line(c['new']) if c['new'] else '(forgotten)'}" for c in rows) or "nothing changed."


def checked(hits: list[dict]) -> str:
    from .store import line

    return "\n\n".join(f"line: {h['line']}\nvs:   {line(h['memory'])}\nwhy:  {h['reason']}" for h in hits) or "no conflicts with stored memories found."


def mcp_server(agent: str) -> None:
    from mcp.server.mcpserver import Context, MCPServer

    from .tools import register

    app = MCPServer("qenlo-memory")

    def who(ctx: Context) -> str:
        if agent:
            return agent
        name = client_name(ctx)
        if name == "antigravity" and "agy" in parent_name():
            name = "antigravity-cli"
        return name

    register(app, call, who, project_of(None))
    app.run()


def client_name(ctx) -> str:
    """the short name of the MCP client behind ctx, from its handshake ('codex-mcp-client' -> 'codex')."""
    try:
        name = ctx.session.client_params.client_info.name or "unknown"
    except AttributeError:
        return "unknown"
    return CLIENTS.get(name, name.lower().replace(" ", "-"))


def hook(event: str, agent: str) -> None:
    """agent hooks pass a json payload on stdin. start prints context.
    prompt used to log every prompt as an episode, which buried the real memories. it stays a no-op
    for agents still wired to it until install runs again."""
    raw = sys.stdin.read() if not sys.stdin.isatty() else ""
    try:
        payload = json.loads(raw) if raw.strip() else {}
    except json.JSONDecodeError:
        payload = {}
    cwd = payload.get("cwd") or (payload.get("workspace_roots") or [None])[0]
    project = project_of(cwd)
    if event == "start":
        text = call("context", project=project)
        if text and agent == "gemini-cli":  # gemini only accepts json on stdout
            print(json.dumps({"hookSpecificOutput": {"hookEventName": "SessionStart", "additionalContext": text}}))
        elif text and agent == "cursor":
            print(json.dumps({"additional_context": text}))
        elif text:
            print(text)
    elif event == "prompt":
        if agent == "cursor":
            print(json.dumps({"continue": True}))


def main(argv: list[str] | None = None) -> None:
    try:
        run(argv)
    except (RuntimeError, OSError) as e:
        raise SystemExit(f"qenlo-memory: {e}") from None


def run(argv: list[str] | None = None) -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    p = argparse.ArgumentParser(prog="qenlo-memory", description="one memory for all your coding agents")
    sub = p.add_subparsers(dest="cmd")
    sub.add_parser("serve", help="run the daemon in the foreground")
    sub.add_parser("mcp", help="stdio MCP server (what agents launch)").add_argument("--agent", default="")
    h = sub.add_parser("hook", help="called by agent hooks")
    h.add_argument("event", choices=["start", "prompt"])
    h.add_argument("--agent", required=True)
    r = sub.add_parser("remember", help="save or update one fact")
    r.add_argument("text")
    r.add_argument("--kind", default="semantic")
    r.add_argument("--project", default="")
    r.add_argument("--agent", default=shell_agent())
    r.add_argument("--replaces", type=int, default=None, help="id of the memory this one updates")
    r.add_argument("--key", default="", help="stable name for what this is about (staging.db.port); same key replaces")
    r.add_argument("--expect", type=int, default=None, help="with --key: the id you read as current (0 = none); refuse if it changed")
    r.add_argument("--tentative", action="store_true", help="unverified: keep it out of session context until confirmed")
    r.add_argument("--strict", action="store_true", help="refuse to save if it seems to contradict a current memory")
    cf = sub.add_parser("confirm", help="promote a tentative memory, clear a possibly-stale label")
    cf.add_argument("id", type=int)
    cf.add_argument("--expect", type=int, default=None, help="for a possibly-stale memory: the disagreeing #N you reviewed")
    sub.add_parser("pending", help="memories waiting on a decision (tentative or contradicted)").add_argument("--project", default="")
    ch = sub.add_parser("changes", help="what was replaced lately, old and new")
    ch.add_argument("--days", type=float, default=7)
    ch.add_argument("--project", default="")
    ck = sub.add_parser("check", help="flag lines of a diff/plan/answer (file or - for stdin) that contradict memories; exit 1 if any")
    ck.add_argument("file", nargs="?", default="-")
    ck.add_argument("--project", default=None)
    q = sub.add_parser("recall", help="search by meaning and exact words")
    q.add_argument("query")
    q.add_argument("-k", type=int, default=8)
    n = sub.add_parser("recent", help="show the latest memories")
    n.add_argument("-n", type=int, default=20)
    for s in (q, n):
        s.add_argument("--kind", default="")
        s.add_argument("--agent", default="")
        s.add_argument("--project", default="")
    sub.add_parser("forget").add_argument("id", type=int)
    sub.add_parser("history", help="every version of a memory").add_argument("id", type=int)
    rv = sub.add_parser("review", help="groups of memories that are probably about the same thing")
    rv.add_argument("--project", default="")
    sub.add_parser("export", help="every memory as json lines, superseded ones too")
    im = sub.add_parser("import", help="add memories from an export: json or json lines (ours, mem0, zep, letta), "
                        "or markdown and text with one memory per line. FILE - reads stdin")
    im.add_argument("file")
    im.add_argument("--agent", default="import")
    im.add_argument("--to", metavar="URL", help="a deployed qenlo-memory-server instead of this machine, like https://you.fly.dev/mcp")
    im.add_argument("--key", help="the server's key (default: QENLO_MEMORY_KEY)")
    sub.add_parser("stats", help="store and embedding diagnostics")
    sub.add_parser("facets", help="list project, agent and kind names with counts")
    brief = sub.add_parser("context", help="get a bounded briefing for this repo and task")
    brief.add_argument("query", nargs="?", default="")
    brief.add_argument("--project", default=".")
    brief.add_argument("--budget", type=int, default=6000, help="maximum characters (500–20000)")
    lk = sub.add_parser("lookup", help="read a current key before using remember --expect")
    lk.add_argument("key")
    lk.add_argument("--project", default="")
    from . import __version__
    p.add_argument("--version", action="version", version=__version__)
    updater = sub.add_parser("update", help="check GitHub and download a verified stable release")
    updater.add_argument("--json", action="store_true", help="check only and print JSON")
    modes = updater.add_mutually_exclusive_group()
    modes.add_argument("--check", action="store_const", dest="mode", const="check", help="check without downloading")
    modes.add_argument("--enable", action="store_const", dest="mode", const="enable", help="download updates daily")
    modes.add_argument("--disable", action="store_const", dest="mode", const="disable", help="turn off daily checks")
    modes.add_argument("--apply", action="store_const", dest="mode", const="apply", help="install the verified uv tool update")
    sub.add_parser("stop", help="stop the daemon")
    m = sub.add_parser("models", help="embedding models; `models use <name>` switches and re-embeds")
    m.add_argument("action", nargs="?", choices=["use"])
    m.add_argument("name", nargs="?")
    i = sub.add_parser("install", help="link the brain, rules, skill and hooks into every agent found")
    i.add_argument("--dry-run", action="store_true")
    i.add_argument("--mcp", action="store_true", help="also wire the MCP server")
    for name in ("remember", "recall", "recent", "lookup", "history", "pending", "changes", "check",
                 "review", "confirm", "forget", "stats", "facets"):
        parser = sub.choices[name]
        parser.add_argument("--json", action="store_true", help="emit the result as JSON on stdout")
        parser.epilog = "Use --project . for the current repository." if name in {
            "remember", "recall", "recent", "lookup", "pending", "changes", "check", "review"} else None
    a = p.parse_args(argv)
    if getattr(a, "project", None) == ".":
        a.project = project_of(None)
        if not a.project:
            p.error("no current project here. Pass an explicit --project name.")
    from . import look

    # a terminal gets the pretty version. agents pipe us, and they get the plain lines they parse.
    rows = look.memories if look.COLOR else show

    if a.cmd == "update":
        from .updates import update
        if a.json and a.mode not in (None, "check"):
            p.error("update --json is read-only")
        return update(HOME, "check" if a.json else a.mode, stop, a.json)
    if sys.stderr.isatty() and a.cmd not in ("serve", "hook", "mcp") and not getattr(a, "json", False):
        from .updates import notice
        notice(HOME)
    if a.cmd is None:
        print(look.welcome(call("stats")) if look.COLOR else p.format_help())
    elif a.cmd == "serve":
        serve()
    elif a.cmd == "mcp":
        mcp_server(a.agent)
    elif a.cmd == "hook":
        try:
            hook(a.event, a.agent)
        except Exception as e:  # a memory hiccup must never block the user's prompt
            print(f"qenlo-memory hook skipped: {e}", file=sys.stderr)
    elif a.cmd == "context":
        print(call("context", project=a.project, query=a.query, budget=a.budget) or "no verified context yet.")
    elif a.cmd in OPS - {"export", "remember_many", "context"}:
        body = vars(a).copy()
        op, as_json = body.pop("cmd"), body.pop("json")
        if op == "check":
            file = body.pop("file")
            body["text"] = sys.stdin.read() if file == "-" else Path(file).read_text(encoding="utf-8", errors="replace")
            if body["project"] is None:
                body["project"] = project_of(None)
        try:
            result = call(op, **body)
        except RuntimeError as e:
            if op == "remember":
                raise SystemExit(f"not saved: {e}") from None
            raise
        if as_json:
            print(json.dumps(result, ensure_ascii=False))
        elif op == "remember":
            r = result
            if not look.COLOR:
                print(saved(r))
            else:
                what = f"already remembered as #{r['id']}" if r.get("duplicate") else f"remembered #{r['id']}"
                detail = f"{r['kind'].replace('_', ' ')} · by {r['agent']}" + (f" · replaces #{r['replaced']}" if r.get("replaced") else "")
                print(look.done(what, detail))
                if r.get("related"):
                    print(look.related(r))
        elif op == "lookup":
            print(rows([result]) if result else "key is empty. Use --expect 0 to create it.")
        elif op == "review":
            tip = 'if a later one updates an earlier one: qenlo-memory remember "<later text>" --replaces <earlier id>'
            print("\n\n".join(f"group {n} (oldest first). {tip}\n{rows(g)}" for n, g in enumerate(result, 1))
                  or "nothing looks duplicated.")
        elif op == "confirm":
            print(f"confirmed #{result['id']}")
        elif op == "pending":
            print(rows(result) if result else "nothing waits on a decision.")
        elif op == "changes":
            print(changed(result))
        elif op == "check":
            print(checked(result))
        elif op == "forget":
            print(look.done(f"forgot #{result['id']}", result["text"][:70]) if look.COLOR else f"forgot #{result['id']}")
        elif op in ("stats", "facets"):
            print(look.stats(result) if look.COLOR and op == "stats" else json.dumps(result, indent=2, ensure_ascii=False))
        else:
            print(rows(result))
        if op == "check":
            raise SystemExit(1 if result else 0)
    elif a.cmd == "export":
        for m in call("export"):
            print(json.dumps(m, ensure_ascii=False))
    elif a.cmd == "import":
        from .importers import read, send

        raw = sys.stdin.read() if a.file == "-" else Path(a.file).read_text(encoding="utf-8")
        try:
            items = [m if "agent" in m else {**m, "agent": a.agent} for m in read(raw)]
        except ValueError as e:
            raise SystemExit(f"can't read {a.file}: {e}") from None
        if not items:
            raise SystemExit(f"found no memories in {a.file}. docs/deploy.md lists the formats import reads")
        if a.to:
            try:
                r = send(a.to, a.key or os.environ.get("QENLO_MEMORY_KEY", ""), items)
            except Exception as e:  # a refused key, a wrong url, a server that went away mid-import
                while getattr(e, "exceptions", None):  # the MCP client wraps the cause in task group errors
                    e = e.exceptions[0]
                raise SystemExit(f"import to {a.to} failed: {e}. running it again is safe: duplicates are skipped") from None
        else:
            r = call("remember_many", items=items, agent=a.agent)
        print(f"imported {r['added']} memories, skipped {r['skipped']} already there")
    elif a.cmd == "stop":
        stop()
    elif a.cmd == "models":
        use_model(a.name) if a.action == "use" else print(look.models_table())
    elif a.cmd == "install":
        from .install import install

        install(dry_run=a.dry_run, mcp=a.mcp)


def use_model(name: str | None) -> None:
    """pull the model, make it the default, restart the daemon. the daemon re-embeds everything on start."""
    from . import look, models
    from .install import ensure_ollama, pull

    if not name:
        raise SystemExit("usage: qenlo-memory models use <name>   (see: qenlo-memory models)")
    if os.environ.get("QENLO_MEMORY_MODEL"):
        raise SystemExit("QENLO_MEMORY_MODEL is set in your environment and wins over this. unset it first.")
    if name not in models.LIBRARY:
        print(look.done(f"{name} isn't in the library", "using it as a plain ollama tag, with no query prefix"))
    ensure_ollama()
    pull(name)
    models.save(model=name)
    if alive():
        stop()
    started = time.time()
    s = call("stats")  # starts the daemon, which sees the new model and rebuilds the vectors from sqlite
    print(look.done(f"now on {name}", f"{s['memories']} memories re-embedded at {s['dim']}d in {time.time() - started:.0f}s"))


def stop() -> None:
    if not alive():
        return print("daemon not running")
    with urllib.request.urlopen(URL + "/health", timeout=2) as r:
        pid = json.load(r)["pid"]
    if sys.platform == "win32":
        subprocess.run(["taskkill", "/PID", str(pid), "/F"], capture_output=True, creationflags=NO_WINDOW)
    else:
        os.kill(pid, 15)
    print(f"stopped daemon (pid {pid})")


if __name__ == "__main__":
    main()
