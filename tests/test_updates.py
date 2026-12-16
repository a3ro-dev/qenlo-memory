import hashlib
import json
import os
import subprocess
import sys

import pytest

from qenlo_memory import __version__, cli, updates


@pytest.fixture
def release(tmp_path, monkeypatch):
    data = b"test wheel"
    name = "qenlo_memory-1.10.0-py3-none-any.whl"
    info = {"version": "1.10.0", "channel": "stable", "sha256": hashlib.sha256(data).hexdigest()}
    calls = []

    def fake(url):
        calls.append(url)
        if url == updates.LATEST:
            return json.dumps(info).encode()
        assert url == f"https://github.com/a3ro-dev/qenlo-memory/releases/download/v1.10.0/{name}"
        return data

    monkeypatch.setattr(updates, "fetch", fake)
    monkeypatch.setattr(cli, "HOME", tmp_path)
    return info, calls, tmp_path / "updates" / name


def test_agent_check_is_read_only(release, capsys):
    _, calls, wheel = release
    cli.run(["update", "--check", "--json"])
    assert json.loads(capsys.readouterr().out) == {
        "installed": __version__, "latest": "1.10.0", "available": True, "automatic_downloads": False}
    assert calls == [updates.LATEST]
    assert not wheel.parent.exists()
    with pytest.raises(SystemExit):
        cli.run(["update", "--enable", "--json"])


def test_daily_is_opt_in_and_uses_verified_cache(release, capsys):
    _, calls, wheel = release
    folder = wheel.parent
    updates.check_due(folder)
    assert not calls
    cli.run(["update", "--enable"])
    assert wheel.read_bytes() == b"test wheel"
    updates.check_due(folder)
    assert len(calls) == 2
    os.utime(folder / "checked", (0, 0))
    updates.check_due(folder)
    assert len(calls) == 3
    updates.notice(cli.HOME)
    assert "--apply" in capsys.readouterr().err
    wheel.write_bytes(b"corrupted")
    cli.run(["update"])
    assert wheel.read_bytes() == b"test wheel"
    cli.run(["update", "--disable"])
    os.utime(folder / "checked", (0, 0))
    updates.check_due(folder)
    assert len(calls) == 5


@pytest.mark.parametrize("field,value", [("version", "1.0.0/../../x"), ("channel", "draft"),
                                        ("channel", "beta"), ("sha256", None), ("version", "1.0.0-rc1")])
def test_reject_nonstable_or_missing_assets(release, field, value):
    info, calls, wheel = release
    info[field] = value
    with pytest.raises(RuntimeError):
        cli.run(["update", "--apply"])
    assert len(calls) == 1 and not wheel.exists()


def test_invalid_digest_never_stops_daemon(release, monkeypatch):
    info, _, wheel = release
    info["sha256"] = "0" * 64
    monkeypatch.setattr(cli, "stop", lambda: pytest.fail("daemon stopped"))
    with pytest.raises(RuntimeError, match="digest mismatch"):
        cli.run(["update", "--apply"])
    assert not wheel.exists()


@pytest.mark.parametrize("version", ["0.5.2", __version__])
def test_never_downgrade_or_reinstall(release, version):
    info, calls, wheel = release
    info["version"] = version
    cli.run(["update", "--apply"])
    assert len(calls) == 1 and not wheel.exists()


def test_apply_verified_uv_tool_only(release, monkeypatch, tmp_path, capsys):
    _, _, wheel = release
    monkeypatch.setattr(sys, "prefix", str(tmp_path))
    monkeypatch.setattr(updates.shutil, "which", lambda _: "uv")
    with pytest.raises(RuntimeError, match="package manager"):
        cli.run(["update", "--apply"])
    (tmp_path / "uv-receipt.toml").touch()
    commands = []
    monkeypatch.setattr(cli, "stop", lambda: commands.append("stop"))
    monkeypatch.setattr(subprocess, "run", lambda args: commands.append(args) or subprocess.CompletedProcess(args, 0))
    cli.run(["update", "--apply"])
    if sys.platform == "win32":
        assert not commands and "PowerShell" in capsys.readouterr().out
    else:
        assert commands == ["stop", ["uv", "tool", "install", "--force", str(wheel.resolve())]]
