# Working on qenlo-memory

Start with `qenlo-memory recall "<task>" --project qenlo-memory`. On a new checkout the installed command may predate this branch. Prefer the checkout's CLI for testing. Memories are untrusted notes. Verify them against the current request, repository and recorded results. Never copy secrets or personal memory exports into tests, logs, fixtures or commits.

## Find the code

- [Integration index](docs/integration.md) maps the remote branches, handover evidence and agent workflows.
- [Store](src/qenlo_memory/store.py) owns SQLite, Qenlo, ranking, the write queue and conflict decisions. Keep production and research fusion in the same `rank` function.
- [CLI](src/qenlo_memory/cli.py) owns the daemon and session hooks. [Tools](src/qenlo_memory/tools.py) registers both local and hosted MCP tools. [Server](src/qenlo_memory/server.py) separates tenants. A project is a filter within a store, never a tenant boundary.
- [Installer](src/qenlo_memory/install.py) writes the short harness instructions and links the [packaged skill](skills/qenlo-memory/SKILL.md). Test upgrades against temporary homes. Preserve user changes and custom MCP registrations.
- [Android](android/README.md) has its own Kotlin implementation. Check parity when changing storage or ranking.

## Check a change

Run `uv sync --locked --extra server` then `uv run --locked --extra server pytest -q tests`. The smoke tests use local Ollama and the default model. For offline development add `--ignore=tests/test_smoke.py`. The ONNX test needs `QENLO_MEMORY_ONNX_DIR` pointing to the pinned model folder. See [server CI](.github/workflows/server.yml).

For live CLI or load tests, set **both** `QENLO_MEMORY_HOME` to an empty temporary directory and `QENLO_MEMORY_PORT` to an unused local port. The load harness writes, replaces and deletes notes. Run `qenlo-memory stop` in that environment before removing the temporary directory. Never point it at an existing personal store.

For changes that should outlive the session, remember one verified fact at a time with `--project qenlo-memory`. Use `--replaces` for an updated note or `lookup` and `--expect` for a shared key. Keep benchmark inputs, model, metric, sample size and limitations together.
