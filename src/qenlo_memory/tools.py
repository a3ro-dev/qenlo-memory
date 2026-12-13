"""the MCP tools, shared by the stdio server agents launch (cli.mcp_server) and the remote HTTP server (server.py).

register() takes the three things that differ between them:
  call(op, **body)  runs a store operation: over the local daemon's http api, or on a tenant's Store in-process.
                    it raises RuntimeError with a readable message when the store refuses (a conflict, a bad id).
  who(ctx)          the name a new memory is written under, usually from the client's MCP handshake.
  here              the project a memory defaults to: the stdio server's working folder, '' on a remote server.
"""

from __future__ import annotations

from mcp.server.mcpserver import Context, MCPServer

from .cli import changed, checked, saved, show


def register(app: MCPServer, call, who, here: str = "") -> None:
    @app.tool()
    def remember(text: str, ctx: Context, kind: str = "semantic", project: str = "", replaces: int = 0, key: str = "",
                 expect: int = -1, tentative: bool = False, strict: bool = False) -> str:
        """Save one memory to the user's shared memory (every coding agent they use reads it).
        kind: episodic = something that happened (a decision, a fix, a session outcome),
        semantic = a fact (about the user, a project, a tool), procedural = how to do something
        (commands, workflows, conventions), long_term = a durable core fact about the user that
        every session should start with. project = repo/folder name, '' if it applies everywhere.
        One self-contained fact per call. Never store secrets. replaces = the id of a memory this one
        updates (a changed value, a reversed decision): the old one leaves search and stays in history.
        key = a short stable name for what the fact is about, like 'staging.db.port' or 'release.steps':
        saving a new memory with the same key (in the same project) replaces the old one automatically.
        expect = with key: the id you read as current for that key (0 if it had none); if another agent changed
        it since, nothing is saved and you are told what it is now. tentative = a guess or unverified finding:
        searchable, but kept out of session-start context until confirmed. strict = refuse to save if it seems
        to contradict a current memory. The reply lists related memories and flags CONFLICTs; if the new one
        updates one of them, call again with replaces."""
        try:
            r = call("remember", text=text, kind=kind, agent=who(ctx), project=project or here, replaces=replaces or None,
                     key=key, expect=None if expect < 0 else expect, tentative=tentative, strict=strict)
        except RuntimeError as e:
            return f"not saved: {e}"
        return saved(r)

    @app.tool()
    def recall(query: str, kind: str = "", agent: str = "", project: str = "", k: int = 8) -> str:
        """Search the user's shared memory by meaning. Returns lines like
        '#id kind | by <agent that wrote it> | time | project | score | text'. Leave filters empty
        to search everything every agent has saved; set agent (e.g. 'codex', 'claude-code') or
        kind or project to narrow it."""
        return show(call("recall", query=query, kind=kind, agent=agent, project=project, k=k))

    @app.tool()
    def recent(n: int = 20, kind: str = "", agent: str = "", project: str = "") -> str:
        """Newest memories first, from every agent unless filtered. Good for 'what was i doing'."""
        return show(call("recent", n=n, kind=kind, agent=agent, project=project))

    @app.tool()
    def history(id: int) -> str:
        """Every version of memory #id, oldest first: what it replaced and what replaced it."""
        return show(call("history", id=id))

    @app.tool()
    def review(project: str = "") -> str:
        """Groups of current memories that are probably about the same thing, oldest first. For each group,
        if a later memory updates an earlier one, remember the later text again with replaces=<earlier id>."""
        return "\n\n".join(show(g) for g in call("review", project=project)) or "nothing looks duplicated."

    @app.tool()
    def confirm(id: int) -> str:
        """Memory #id was checked and holds: promote it from tentative and clear any 'possibly stale' label."""
        return f"confirmed #{call('confirm', id=id)['id']}"

    @app.tool()
    def pending(project: str = "") -> str:
        """Memories waiting on a decision: tentative ones and ones a newer memory seems to contradict.
        For each: replace it, forget it, or confirm it."""
        return show(p) if (p := call("pending", project=project)) else "nothing waits on a decision."

    @app.tool()
    def changes(days: float = 7, project: str = "") -> str:
        """What changed in the last `days`: each old memory and the one that replaced it."""
        return changed(call("changes", days=days, project=project))

    @app.tool()
    def check(text: str, project: str = "") -> str:
        """Check a diff, plan or answer against stored memories before acting on it. Flags lines that seem to
        contradict a current memory (a changed value, a flipped 'not'). A flag, not a verdict."""
        return checked(call("check", text=text, project=project or here))

    @app.tool()
    def forget(id: int) -> str:
        """Delete memory #id for good (text and vector). Use when a memory is wrong or stale."""
        r = call("forget", id=id)
        return f"forgot #{r['id']}: {r['text'][:80]}"

