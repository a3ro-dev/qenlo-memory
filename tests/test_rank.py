from datetime import datetime
from pathlib import Path
from types import SimpleNamespace

import pytest

from qenlo_memory.store import Store, rank, time_window

from test_concurrency import HashEmbed


def ms(day, hour=0):
    return int(datetime(2026, 12, day, hour).timestamp() * 1000)


@pytest.mark.parametrize(("query", "now", "expected"), [
    ("what happened last Friday?", ms(16, 12), (ms(11), ms(12) - 1)),
    ("notes from Friday", ms(18, 12), (ms(18), ms(19) - 1)),
    ("last Friday", ms(18, 12), (ms(11), ms(12) - 1)),
    ("what happened last weekend?", ms(16, 12), (ms(12), ms(14) - 1)),
    ("last weekend", ms(13, 12), (ms(5), ms(7) - 1)),
    ("this weekend", ms(16, 12), (ms(19), ms(21) - 1)),
    ("on the weekend", ms(16, 12), (ms(12), ms(14) - 1)),
    ("weekend plans", ms(16, 12), None),
    ("fridayish", ms(16, 12), None),
    ("last week", ms(16, 12), (ms(16, 12) - 16 * 86_400_000, ms(16, 12))),
])
def test_time_window(query, now, expected):
    assert time_window(query, now) == expected


def test_rank_preserves_production_fusion():
    assert rank([], []) == []
    assert rank([(1, -0.5), (2, -0.5)], [(3, 0.0)]) == [(1, 0.5), (2, 0.5)]
    fused = rank([(4, 0.2), (1, 0.8), (2, 0.56)],
                 [(3, 0.4), (1, 0.001)], [(2, 0.1), (4, 0.5)])
    assert [i for i, _ in fused] == [1, 4, 2, 3]
    assert [score for _, score in fused] == pytest.approx([0.5005, 0.4, 0.3, 0.2])
    assert rank([], [(1, 4.0), (2, 2.0)]) == [(1, 0.5), (2, 0.25)]


@pytest.fixture
def store(tmp_path):
    s = Store(tmp_path, HashEmbed())
    try:
        yield s
    finally:
        s.close()


def test_facets_count_live_rows(store):
    assert store.facets() == {"kinds": {}, "agents": {}, "projects": {}}
    old = store.remember("Prefer muted colors", agent="codex", project="website")["id"]
    store.remember("Prefer vivid colors", kind="procedural", agent="claude", project="website", replaces=old)
    other = store.remember("Coffee arrives on Monday", kind="episodic", agent="codex")["id"]
    store.remember("Normalize URLs", kind="procedural", agent="claude", project="website")
    assert store.facets() == {
        "kinds": {"procedural": 2, "episodic": 1},
        "agents": {"claude": 2, "codex": 1},
        "projects": {"website": 2},
    }
    store.forget(other)
    assert store.facets()["agents"] == {"claude": 2}


def test_scoped_keyword_pool(store, monkeypatch):
    store.remember_many([
        {"text": f"quartz quartz quartz {i}", "agent": "other", "project": "elsewhere"}
        for i in range(65)
    ] + [
        {"text": "quartz scoped", "agent": "codex", "project": "target"},
        {"text": "quartz other agent", "agent": "other", "project": "target"},
        {"text": "quartz other project", "agent": "codex", "project": "elsewhere"},
        {"text": "quartz other kind", "agent": "codex", "project": "target", "kind": "episodic"},
    ])
    assert all(i <= 65 for i, _ in store._words("quartz", "", 64))
    # A scope outside the global vector pool can still produce a keyword hit.
    monkeypatch.setattr(store, "_dense", lambda *args: [(i, 1.0) for i in range(1, 65)])
    assert [m["id"] for m in store.recall("quartz", "semantic", "codex", "target")] == [66]
    assert {m["id"] for m in store.recall("quartz", project="target")} == {66, 67, 69}
    assert store.recall("quartz", agent="' OR 1 = 1 --") == []


@pytest.mark.parametrize(("name", "pool"), [("recall_prod", 64), ("recall_prod_50", 50)])
def test_research_ranker_uses_store_fusion(store, name, pool, monkeypatch):
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[1]))
    from research.src import rankers

    ranker = getattr(rankers, name)
    store.remember_many([
        {"text": "A Friday quartz demo", "created": ms(11, 18)},
        {"text": "Quartz is a mineral", "created": ms(10)},
        {"text": "We held a practice demo", "created": ms(15)},
        {"text": "Friday notes", "created": ms(12)},
    ])
    query = "the quartz demo last Friday"
    when = ms(16, 12)
    qv = store.embed([query], query=True)[0]
    calls = []

    def dense(vector, k, lo=None, hi=None):
        calls.append((k, lo, hi))
        return store._dense(vector, "", k, lo, hi)

    index = SimpleNamespace(dense=dense, lexical=lambda text, k: store._words(text, "", k),
                            text={r["id"]: r["text"] for r in store.recent()})
    assert ranker(index, SimpleNamespace(text=query, when=when), qv) == [
        m["id"] for m in store.recall(query, now=when)
    ]
    assert calls == [(pool, None, None), (20, ms(11), ms(12) - 1)]
    assert [i for i, _ in store._dense(qv, "", 20, ms(11), ms(12) - 1)] == [1]


def test_cover_unseen_terms_only_once():
    words = [(1, 1.0), (2, .94), (3, .88), (4, .87)]
    texts = {1: "deploy", 2: "deploy info", 3: "rollback", 4: "rollback info"}
    hits = rank([], words, query="deploy and rollback", texts=texts)
    assert [i for i, _ in hits] == [1, 3, 2, 4]
    assert [score for _, score in hits] == pytest.approx([.5, .4928, .47, .435])
    assert rank([], words, query="deploy", texts=texts) == rank([], words)
    assert rank([], words, query="deploy and rollback", texts={**texts, 1: "deploy rollback"}) == rank([], words)


def test_retired_and_out_of_scope_hits_cannot_set_score_range(store, monkeypatch):
    old = store.remember("obsolete", project="p")["id"]
    current = store.remember("current", project="p", replaces=old)["id"]
    other = store.remember("other", project="q")["id"]
    monkeypatch.setattr(store, "_dense", lambda *args: [(old, 1.), (other, .9), (current, .8)])
    assert [(r["id"], r["score"]) for r in store.recall("topic", project="p")] == [(current, .5)]
