"""Opt-in release downloads. Only a human-facing command can install a wheel."""
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

from . import __version__

REPO = "a3ro-dev/qenlo-memory"
LATEST = f"https://github.com/{REPO}/releases/latest/download/ota.json"
DAY = 86400
LIMIT = 8 * 1024 * 1024
VERSION = r"(?:0|[1-9][0-9]{0,3})\.(?:0|[1-9][0-9]{0,2})\.(?:0|[1-9][0-9]{0,2})"


def newer(version: str) -> bool:
    return bool(re.fullmatch(VERSION, version)) and tuple(map(int, version.split("."))) > tuple(
        map(int, __version__.split(".")))


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=20) as response:
        if not response.geturl().startswith("https://"):
            raise RuntimeError("insecure update redirect")
        data = response.read(LIMIT + 1)
    if len(data) > LIMIT:
        raise RuntimeError("update exceeded size limit")
    return data


def latest() -> tuple[str, str | None] | None:
    try:
        release = json.loads(fetch(LATEST))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None  # older releases predate OTA
        raise
    except ValueError as e:
        raise RuntimeError("invalid release response") from e
    if not isinstance(release, dict) or release.get("channel") != "stable":
        raise RuntimeError("expected the stable release manifest")
    version = str(release.get("version"))
    if not re.fullmatch(VERSION, version):
        raise RuntimeError("invalid release version")
    if not newer(version):
        return version, None
    digest = release.get("sha256")
    if not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest):
        raise RuntimeError("missing wheel SHA-256 digest")
    return version, digest


def stage(folder: Path, version: str, expected: str) -> Path:
    name = f"qenlo_memory-{version}-py3-none-any.whl"
    tag = f"v{version}"
    folder.mkdir(parents=True, exist_ok=True)
    wheel = folder / name
    if wheel.is_symlink():
        raise RuntimeError("unexpected link in update cache")
    if wheel.exists() and wheel.stat().st_size <= LIMIT and hashlib.sha256(wheel.read_bytes()).hexdigest() == expected:
        return wheel
    # Never run a command or follow a download URL supplied in a release body.
    data = fetch(f"https://github.com/{REPO}/releases/download/{tag}/{name}")
    if hashlib.sha256(data).hexdigest() != expected:
        raise RuntimeError("wheel digest mismatch")
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        partial = Path(tmp) / name
        partial.write_bytes(data)
        partial.replace(wheel)
    return wheel


def check_due(folder: Path) -> None:
    marker = folder / "enabled"
    if not marker.is_file():
        return
    checked = folder / "checked"
    if checked.exists() and 0 <= time.time() - checked.stat().st_mtime < DAY:
        return
    checked.touch()
    result = latest()
    if result and result[1] and marker.is_file():
        stage(folder, *result)


def background(home: Path) -> None:
    def loop():
        while True:
            try:
                check_due(home / "updates")
            except Exception as e:
                print(f"update check failed: {e}", file=sys.stderr)
            time.sleep(3600)

    threading.Thread(target=loop, daemon=True, name="release-check").start()


def notice(home: Path) -> None:
    folder = home / "updates"
    if (folder / "enabled").is_file():
        for wheel in folder.glob("qenlo_memory-*-py3-none-any.whl"):
            if newer(wheel.name.split("-")[1]):
                print("Update downloaded. Run qenlo-memory update --apply to verify and install.", file=sys.stderr)
                break


def update(home: Path, mode: str, stop, as_json: bool = False) -> None:
    folder = home / "updates"
    enabled = folder / "enabled"
    if mode == "disable":
        enabled.unlink(missing_ok=True)
        print("Background downloads disabled.")
        return
    if mode == "enable":
        folder.mkdir(parents=True, exist_ok=True)
        enabled.touch()
        print("Daily GitHub downloads enabled while the daemon runs. Installation requires approval.")
        (folder / "checked").touch()
    result = latest()
    if as_json:
        print(json.dumps({"installed": __version__, "latest": result[0] if result else None,
                          "available": bool(result and result[1]), "automatic_downloads": enabled.is_file()}))
        return
    if not result or not result[1]:
        print(f"Installed {__version__}. No newer stable release available.")
        return
    if mode == "check":
        print(f"Installed {__version__}. Release {result[0]} available. Run qenlo-memory update --apply.")
        return
    wheel = stage(folder, *result)
    print(f"Verified {wheel.name} against the GitHub release digest.")
    if mode != "apply":
        print("Close running MCP clients, then run qenlo-memory update --apply.")
        return
    uv = shutil.which("uv")
    if not uv or not (Path(sys.prefix) / "uv-receipt.toml").is_file():
        raise RuntimeError(f"Use your package manager to install {wheel}. Automatic installation requires a uv tool.")
    if sys.platform == "win32":
        # Windows locks the running executable until this process exits.
        path = str(wheel.resolve()).replace("'", "''")
        print("Close MCP clients and run these lines in PowerShell after this command exits:")
        print(f"qenlo-memory stop\nuv tool install --force '{path}'\nif ($LASTEXITCODE -eq 0) {{ qenlo-memory install }}")
        return
    stop()
    if subprocess.run([uv, "tool", "install", "--force", str(wheel.resolve())]).returncode:
        raise RuntimeError("uv tool install failed. Retry the desktop installer.")
    print("Updated. Run qenlo-memory install to refresh agent instructions, then restart your agents.")
