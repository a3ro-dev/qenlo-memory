import json

import pytest

from qenlo_memory import install


@pytest.fixture
def home(tmp_path, monkeypatch):
    monkeypatch.setattr(install, "H", tmp_path)
    monkeypatch.setattr(install, "APP", tmp_path / ".config")
    monkeypatch.setattr(install, "BRAIN", tmp_path / ".qenlo-memory" / "brain")
    return tmp_path


def symlink(path, target):
    try:
        path.symlink_to(target)
    except OSError as e:
        pytest.skip(f"symlinks unavailable: {e}")


@pytest.mark.parametrize("original", [
    b'[]', b'{"mcpServers":null}', b'{"mcpServers": "bad"}',
    b'{"x":1,"x":2}', b'{"x":NaN}', b'{ // JSONC }', b'\xff',
])
def test_invalid_json_is_left_alone(home, original):
    path = home / "settings.json"
    path.write_bytes(original)
    step = install.mcp_json(path, ["mcpServers"], "plain", ["qenlo-memory"])
    assert step(False) not in {"ok", "wrote"}
    assert path.read_bytes() == original
    assert not path.with_suffix(".json.bak").exists()


def test_settings_array_validation(home):
    path = home / "settings.json"
    path.write_text('{"permissions":{"allow":"Bash(*)"},"hooks":{"SessionStart":null}}')
    original = path.read_bytes()
    assert "must be an array" in install.allow(path, ["permissions", "allow"], "new")(False)
    assert "must be an array" in install.hooks(path, "codex", {"SessionStart": "start"}, ["qenlo-memory"], "codex")(False)
    assert path.read_bytes() == original


def test_json_updates_symlink_target_and_leaves_backup_link_alone(home):
    target = home / "dotfiles.json"
    target.write_text('{"other": true}')
    path = home / "settings.json"
    symlink(path, target)
    victim = home / "missing-backup-target"
    backup = home / "dotfiles.json.bak"
    symlink(backup, victim)
    step = install.mcp_json(path, ["mcpServers"], "plain", ["qenlo-memory"])
    assert step(True) == "wrote"
    assert target.read_text() == '{"other": true}'
    assert step(False) == "wrote"
    assert step(False) == "ok"
    assert json.loads(target.read_text())["other"] is True
    assert path.is_symlink()
    assert backup.is_symlink()
    assert not victim.exists()


def test_dangling_config_link_is_preserved(home):
    path = home / "settings.json"
    target = home / "missing"
    symlink(path, target)
    step = install.mcp_json(path, ["mcpServers"], "plain", ["qenlo-memory"])
    assert "dangling symlink" in step(False)
    assert path.is_symlink()
    assert not target.exists()


@pytest.mark.parametrize("as_link", [False, True])
def test_existing_skill_is_preserved(home, as_link):
    path = home / "skill"
    source = home / "source"
    source.mkdir()
    if as_link:
        custom = home / "custom"
        custom.mkdir()
        symlink(path, custom)
    else:
        path.mkdir()
    (path / "SKILL.md").write_text("custom skill")
    assert "already exists" in install.link(path, source, False)
    assert (path / "SKILL.md").read_text() == "custom skill"
    assert path.is_symlink() == as_link


def test_pointer_refuses_unpaired_markers(home):
    path = home / "AGENTS.md"
    original = f"heading\n{install.MARK}\nkeep these instructions\n"
    path.write_text(original)
    assert "complete" in install.write_text(path, install.POINTER, False)
    assert path.read_text() == original


def test_pointer_preserves_frontmatter_and_instructions(home):
    path = home / "qenlo-memory.md"
    original = b"---\r\ninclusion: always\r\n---\r\n"
    original += f"{install.MARK}\r\nold\r\n{install.MARK}\r\nprivate notes\r\n".encode()
    path.write_bytes(original)
    text = "---\ninclusion: new\n---\n" + install.POINTER
    assert install.write_text(path, text, False) == "wrote"
    assert path.read_bytes().startswith(b"---\r\ninclusion: always\r\n---\r\n")
    assert path.read_bytes().endswith(b"private notes\r\n")
    assert path.with_suffix(".md.bak").read_bytes() == original
    assert install.write_text(path, text, False) == "ok"


def test_hooks_preserve_other_commands_in_shared_group(home):
    path = home / "hooks.json"
    ours = {"command": '"/old path/qenlo-memory" hook prompt --agent codex'}
    theirs = {"command": "echo qenlo-memory"}
    path.write_text(json.dumps({
        "hooks": {"UserPromptSubmit": [{"matcher": "*", "hooks": [ours, theirs]}]},
    }))
    step = install.hooks(
        path, "codex", {"SessionStart": "start", "UserPromptSubmit": None}, ["qenlo-memory"], "codex"
    )
    assert step(False) == "wrote"
    assert step(False) == "ok"
    assert json.loads(path.read_text())["hooks"]["UserPromptSubmit"] == [{"matcher": "*", "hooks": [theirs]}]


@pytest.mark.parametrize("original", [
    '[mcp_servers."qenlo-memory"]\ncommand = "custom"\n# a comment\n',
    'mcp_servers = {}\n',
    '[broken\n',
])
def test_codex_does_not_overwrite_existing_or_invalid_toml(home, original):
    path = home / ".codex" / "config.toml"
    path.parent.mkdir()
    path.write_bytes(original.encode())
    status = install.codex_mcp(["qenlo-memory"])(False)
    assert status != "wrote"
    assert path.read_text() == original
    assert not path.with_suffix(".toml.bak").exists()


def test_codex_appends_once_and_preserves_existing_config(home):
    path = home / ".codex" / "config.toml"
    path.parent.mkdir()
    original = '[mcp_servers.other]\ncommand = "custom"\n# keep this comment\n'
    path.write_text(original)
    step = install.codex_mcp(["/tmp/it's a path/qenlo-memory"])
    result = step(False)
    if "without tomli" in result:
        pytest.skip(result)
    assert result == "wrote"
    assert step(False) == "ok"
    assert path.read_text().startswith(original)


def test_claude_existing_server_never_runs_remove_add(home, monkeypatch):
    path = home / ".claude.json"
    path.write_text('{"mcpServers":{"qenlo-memory":{"command":"custom"}}}')
    monkeypatch.setattr(install.shutil, "which", lambda _: "claude")
    monkeypatch.setattr(install.subprocess, "run", lambda *a, **kw: pytest.fail("unexpected Claude CLI call"))
    assert install.claude_mcp(["qenlo-memory"], True)(False) == "ok"


def test_dry_run_skips_preflight_and_creates_no_files(home, monkeypatch):
    (home / ".codex").mkdir()
    monkeypatch.setattr(install, "preflight", lambda: pytest.fail("unexpected preflight"))
    install.install(dry_run=True)
    assert list(home.rglob("*")) == [home / ".codex"]


def test_mcp_reinstall_preserves_explicit_user_settings(home):
    path = home / "mcp.json"
    original = '{"mcpServers":{"qenlo-memory":{"command":"custom","env":{"CUSTOM":"1"}}}}'
    path.write_text(original)
    step = install.mcp_json(path, ["mcpServers"], "plain", ["qenlo-memory"])
    assert step(False) == "ok"
    assert path.read_text() == original


@pytest.mark.parametrize("fail", [False, True])
def test_legacy_skill_migration_keeps_copy(home, monkeypatch, fail):
    source = home / "brain"
    source.mkdir()
    (source / "SKILL.md").write_text("updated skill")
    path = home / "skills" / install.NAME
    path.mkdir(parents=True)
    backup = path.with_name(f".{install.NAME}.bak")
    (path / "SKILL.md").write_text("old skill")
    if fail:
        def create_link(*args, **kwargs):
            raise OSError("injected failure")
        monkeypatch.setattr(install.os, "symlink", create_link)
        if install.os.name == "nt":
            monkeypatch.setattr(install.subprocess, "run", create_link)
        assert "injected failure" in install.link(path, source, False)
        assert (path / "SKILL.md").read_text() == "old skill"
        assert not backup.exists()
    else:
        assert install.link(path, source, False) == "wrote"
        assert (backup / "SKILL.md").read_text() == "old skill"
        assert install.link(path, source, False) == "ok"


def test_default_reinstall_keeps_explicit_mcp_opt_in(home, monkeypatch):
    monkeypatch.setattr(install.subprocess, "run", lambda *a, **kw: pytest.fail("unexpected Claude CLI call"))
    for name in ("mcp.json", ".claude.json"):
        path = home / name
        path.write_text('{"mcpServers":{"qenlo-memory":{"command":"custom"}}}')
        original = path.read_bytes()
        assert install.mcp_json(path, ["mcpServers"], "plain", ["qenlo-memory"], False)(False) == "ok"
        assert install.claude_mcp(["qenlo-memory"], False)(False) == "ok"
        assert path.read_bytes() == original
