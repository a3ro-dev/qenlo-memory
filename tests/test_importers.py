"""reading other tools' exports into remember_many items."""

from qenlo_memory.importers import read


def test_mem0_zep_and_letta_shapes():
    assert read('{"results": [{"memory": "likes tea", "created_at": "2026-01-02T03:04:05Z"}]}') == [
        {"text": "likes tea", "kind": "semantic", "created": 1767323045000}]
    assert read('{"facts": [{"fact": "works at Qenlo", "valid_at": 1767323045}]}') == [
        {"text": "works at Qenlo", "kind": "semantic", "created": 1767323045000}]
    assert [m["text"] for m in read('[{"label": "human", "value": "Name is Aero"}, {"label": "persona", "value": ""}]')] == [
        "Name is Aero"]


def test_our_own_export_keeps_what_is_current():
    raw = "\n".join([
        '{"id": 1, "text": "port 5432", "kind": "semantic", "agent": "codex", "project": "api", "key": "db.port", "created": 1767323045000, "superseded_by": 2}',
        '{"id": 2, "text": "port 6543", "kind": "semantic", "agent": "codex", "project": "api", "key": "db.port", "created": 1767323046000}',
        '{"id": 3, "text": "ran the migration", "kind": "made_up"}',
    ])
    assert read(raw) == [
        {"text": "port 6543", "kind": "semantic", "agent": "codex", "project": "api", "key": "db.port", "created": 1767323046000},
        {"text": "ran the migration", "kind": "semantic"},
    ]


def test_markdown_and_pasted_lists():
    raw = """# Memory

Prefers dark mode
- Uses uv for Python
  and pins every dependency
* [x] Ships on Fridays
1. Lives in Lucknow
```
not a memory
```
| table | row |
---
"""
    assert [m["text"] for m in read(raw)] == [
        "Prefers dark mode", "Uses uv for Python and pins every dependency", "Ships on Fridays", "Lives in Lucknow"]
    assert [m["text"] for m in read("[docs](https://x) are in the wiki")] == ["[docs](https://x) are in the wiki"]


def test_broken_json_is_an_error_not_text():
    import pytest

    with pytest.raises(ValueError, match="line 2"):
        read('{"text": "fine"}\n{"text": broken}')
    with pytest.raises(ValueError):
        read('[\n  {"text": "fine"},\n]')  # a trailing comma in a pretty-printed export
    assert read('{"text": "bad date", "created": NaN}') == [{"text": "bad date", "kind": "semantic"}]


def test_kinds_match_the_store():
    from qenlo_memory import importers, store

    assert set(importers.KINDS) == set(store.KINDS)
