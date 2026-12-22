"""Agent-facing contracts. Only use scratch stores, including for CLI writes."""
import json
import threading
from concurrent.futures import ThreadPoolExecutor

import pytest

from qenlo_memory import cli
from qenlo_memory.importers import read
from qenlo_memory.store import Conflict, Store
from test_concurrency import HashEmbed


@pytest.fixture
def store(tmp_path):
    s = Store(tmp_path, HashEmbed())
    try:
        yield s
    finally:
        s.close()


def test_scope_and_key_identity(store):
    for project in ("app", "web"):
        for key in ("", "staging", "production"):
            result = store.remember("use the default", project=project, key=key)
            assert not result.get("duplicate")
            assert store.remember("use the default", project=project, key=key)["duplicate"]
    assert store.facets()["projects"] == {"app": 3, "web": 3}
    assert not store.lookup("staging")
    first = store.lookup(" Staging ", project="app")
    with pytest.raises(Conflict):
        store.remember("another value", project="web", replaces=first["id"])
    with pytest.raises(Conflict):
        store.remember("another value", project="app", key="production", replaces=first["id"])
    with pytest.raises(ValueError):
        store.remember("ignored precondition", expect=0)
    updated = store.remember("new setting", replaces=first["id"])
    assert store.lookup("staging", project="app")["id"] == updated["id"]
    assert store.lookup("staging", project="web")["text"] == "use the default"
    with pytest.raises(Conflict):
        store.remember("third setting", project="app", key="staging", expect=first["id"])


def test_independent_project_conflicts(store):
    store.remember("the staging database listens on port 3000", project="app")
    other = store.remember("the staging database listens on port 3001", project="web", strict=True)
    assert not other["related"] and not store.pending()


def test_concurrent_import(store):
    barrier = threading.Barrier(2)
    embed = store.embed

    def sync_embed(texts):
        barrier.wait(timeout=10)
        return embed(texts)

    store.embed = sync_embed
    items = [{"text": "same", "project": p} for p in ("app", "web", "app")]
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(store.remember_many, [items, items]))
    assert sorted(r["added"] for r in results) == [0, 2]
    assert store.facets()["projects"] == {"app": 1, "web": 1}


def test_import_preserves_review_and_refuses_key_collision(store):
    items = read('[{"text":"private guess","kind":"long_term","tentative":1},'
                 '{"text":"under review","kind":"long_term","contested_by":44,"key":"setting"}]')
    assert store.remember_many(items)["added"] == 2
    assert store.remember_many(items)["skipped"] == 2
    with pytest.raises(Conflict):
        store.remember_many([{"text": "other", "key": "setting"}])
    assert len(store.pending()) == 2
    profile = store.root / "brain" / "profile.md"
    for note in items:
        assert note["text"] not in store.context() + profile.read_text(encoding="utf-8")
    store.confirm(store.lookup("setting")["id"])
    assert "under review" in profile.read_text(encoding="utf-8")


def test_context_is_scoped_and_bounded(store):
    store.remember("quartz in other project", project="other")
    assert "quartz" not in store.context("here", query="quartz")
    store.remember("a long note " * 800, project="here")
    note = store.context("here")
    assert len(note) <= 6000 and "untrusted" in note and "truncated" in note


def test_worktree_and_subdirectory(tmp_path):
    git = tmp_path / "main-repo" / ".git"
    admin = git / "worktrees" / "feature"
    admin.mkdir(parents=True)
    tree = tmp_path / "feature"
    (tree / "nested").mkdir(parents=True)
    (tree / ".git").write_text(f"gitdir: {admin}\n", encoding="utf-8")
    assert cli.project_of(git.parent / "src") == cli.project_of(tree / "nested") == "main-repo"


def test_cli_json(store, monkeypatch, tmp_path, capsys):
    (tmp_path / ".git").mkdir()
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("QENLO_MEMORY_AGENT", "ci-agent")
    monkeypatch.setattr(cli, "call", lambda op, **kw: getattr(store, op)(**kw))

    def invoke(*args):
        cli.main([*args, "--json"])
        return json.loads(capsys.readouterr().out)

    scope = ["--project", "."]
    assert invoke("lookup", "deploy", *scope) is None
    r = invoke("remember", "deploy café | preview", "--key", "deploy", "--expect", "0", *scope)
    assert r["agent"] == "ci-agent" and r["project"] == tmp_path.name
    assert invoke("lookup", "deploy", *scope)["id"] == r["id"]
    assert invoke("recall", "deploy", *scope)[0]["text"] == r["text"]
    assert invoke("recent", "--project", "nothing") == []
    assert invoke("facets")["agents"] == {"ci-agent": 1}
    assert invoke("history", str(r["id"]))[0]["text"] == r["text"]
    assert invoke("forget", str(r["id"]))["id"] == r["id"]
    assert not invoke("recent")


def test_hook_daemon_budget(monkeypatch):
    def offline(wait):
        assert wait <= 2
        raise RuntimeError("offline")

    monkeypatch.setattr(cli, "ensure_daemon", offline)
    with pytest.raises(RuntimeError, match="offline"):
        cli.call("context", project="test")


def test_brief_prioritises_task_without_repeating_it(store):
    store.remember("quartz cache is local", project="here")
    store.remember("quartz another project", project="other", kind="long_term")
    for i in range(18):
        store.remember(f"unrelated note {i} " + "filler " * 30, project="here")
    store.remember("quartz guess", project="here", tentative=True)
    brief = store.context("here", "quartz", budget=500)
    assert len(brief) <= 500 and brief.count("quartz cache is local") == 1
    assert "another project" not in brief and "guess" not in brief
    with pytest.raises(ValueError, match="budget"):
        store.context("here", budget=499)


def test_handoff_includes_quieter_writer_and_skips_pending_before_limits(store):
    store.remember("reviewed schema", agent="reviewer", project="app")
    store.remember_many([{"text": f"progress log {i} " + "details " * 100, "agent": "builder", "project": "app"}
                         for i in range(20)])
    brief = store.context("app", budget=500)
    assert len(brief) <= 500 and "progress log 19" in brief and "reviewed schema" in brief
    assert store.recent(2, project="app")[1]["agent"] == "builder"

    store.remember("quartz deployment instructions", project="app")
    store.remember_many([{"text": f"quartz quartz guess {i}", "project": "app", "tentative": True}
                         for i in range(70)])
    brief = store.context("app", query="quartz")
    assert "quartz deployment instructions" in brief.split("Recent in this project")[0]
    assert "guess" not in brief
    assert any(r["tentative"] for r in store.recall("quartz", project="app"))


def test_other_projects_do_not_fill_all_conflict_slots(store, monkeypatch):
    text = "staging database listens on port 3001"
    store.remember_many([{"text": text, "project": str(i)} for i in range(5)])
    old = store.remember("staging database listens on port 3000", project="app")
    monkeypatch.setattr(store, "_dense", lambda vector, kind, k: [(i, .99) for i in range(1, 7)][:k])
    with pytest.raises(Conflict, match=f"#{old['id']}"):
        store.remember(text, project="app", strict=True)
    store.forget(old["id"])
    assert not store.remember(text, project="app", strict=True)["related"]
