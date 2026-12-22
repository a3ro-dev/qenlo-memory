# qenlo-memory

**[a3ro-dev.github.io/qenlo-memory](https://a3ro-dev.github.io/qenlo-memory/)** has the interactive walkthrough with live 3D, by Akshat Singh Kushwaha ([a3ro-dev](https://github.com/a3ro-dev)). The retrieval benchmark is written up in a [short paper](https://a3ro-dev.github.io/qenlo-memory/paper/) ([PDF](https://a3ro-dev.github.io/qenlo-memory/paper/qenlo-memory-benchmark-paper.pdf)).

![One memory, every agent: agent names in ASCII streaming into one shaded sphere](docs/img/one-memory.png)

I use Claude Code, Codex, Cursor, Antigravity, Gemini CLI and Copilot. Each one starts every session blank, and none of them knows what the others figured out an hour ago. You end up re-explaining the same release steps, preferences and dead ends to each one.

`qenlo-memory` gives all of them one local store to share. It runs as a CLI from each agent's shell, links one brain folder across every agent on the machine, and installs hooks where supported. An MCP server is included for agents without a shell. Every agent can read everything, and every memory records which agent wrote it, so `recall` can hand Claude Code a fix Codex found yesterday, labeled `by codex`.

`qenlo-memory` and [qenlo](https://github.com/a3ro-dev/qenlo) are separate projects. qenlo is the underlying embedded vector database I am building in Rust. `qenlo-memory` sits on top of it through its Python SDK (`qenlo==0.1.0b2`), with its own releases and its own benchmark. Building a real product on qenlo was also a way to find where the database broke.

## Install

Mac and Linux:

```bash
curl -fsSL https://raw.githubusercontent.com/a3ro-dev/qenlo-memory/main/install.sh | sh
```

Windows (PowerShell):

```powershell
irm https://raw.githubusercontent.com/a3ro-dev/qenlo-memory/main/install.ps1 | iex
```

What the installer does:

1. Installs [uv](https://docs.astral.sh/uv/) if missing, installs the `qenlo-memory` CLI (its only Python dependencies are `qenlo` and `mcp`), and runs `qenlo-memory install`.
2. Installs [Ollama](https://ollama.com) if missing (via winget or the official installer on Windows, Homebrew or the app on macOS, or the official script on Linux), starts it, and pulls the default embedding model with a progress bar so embeddings run on your GPU when available.
3. Writes `~/.qenlo-memory/brain/`, finds every coding agent already present on the machine, and links the skill and always-on instruction into each one. Where supported, it adds `qenlo-memory` to the shell allowlist and installs hooks.

Pass `--mcp` (`qenlo-memory install --mcp`) to wire the MCP server into every supported client too. Each file it edits is backed up once to `<file>.bak`, and re-running `install` only replaces its own entries. Run `qenlo-memory install --dry-run` to inspect what it would touch without writing anything.

Wheels are published for Windows x64, Linux x86_64 and Apple Silicon Macs. Intel Macs and Linux ARM are not covered yet.

Restart your agents after installing. To upgrade an older install, run the same installer once per machine. On Windows, it stops running MCP servers first so files can be replaced.

### Updates from 0.6.0

From 0.6.0 onward, the CLI can check and stage published stable releases from GitHub:

- `qenlo-memory update --check --json` checks the latest stable release without modifying your install.
- `qenlo-memory update --enable` opts into daily wheel downloads while the daemon runs (`--disable` turns them off).
- `qenlo-memory update --apply` rechecks the release and updates the desktop `uv` tool; close active MCP clients first and follow the printed steps.

See [desktop and Android updates](docs/updates.md) for verification, Windows steps and signed release details.

## Quick start

### Pick up another agent's work

```sh
qenlo-memory context "finish the release" --project . --budget 2000
qenlo-memory facets
qenlo-memory recall "release checks" --project . --json
qenlo-memory lookup release.branch --project . --json
```

Run these from anywhere in the checkout; `--project .` resolves the Git root, including linked worktrees. `context` puts task matches first, includes recent work and preferences, and keeps tentative or disputed notes out for review. `lookup` returns `null` if a key is missing. Pass the returned ID to `remember --key release.branch --expect <id>` in the same project, or `0` to create the key. If the ID changed before your write landed, read it again before retrying.

Agents without a shell can call the MCP tools `context`, `facets`, `recall` and `lookup` directly (pass the repository name on a remote server). See the [agent guide](skills/qenlo-memory/SKILL.md), [integration index](docs/integration.md) and [Android app](android/README.md).

### Everyday commands

```bash
qenlo-memory recall "how do we release qenlo"
qenlo-memory recent -n 10 --agent codex
qenlo-memory remember "the user's laptop has an rtx 4050" --kind semantic
qenlo-memory remember "staging moved to port 6543" --replaces 31
qenlo-memory history 31
qenlo-memory forget 12
qenlo-memory remember "staging db port is 6543" --key staging.db.port --expect 31
qenlo-memory remember "maybe the cache is the cause" --tentative
qenlo-memory pending
qenlo-memory confirm 44
qenlo-memory confirm 12 --expect 52      # 0.5.1: refused if a newer disagreement landed during review
qenlo-memory changes --days 7
git diff | qenlo-memory check            # exit 1 on a contradiction hit
qenlo-memory export > memories.jsonl
qenlo-memory stats
qenlo-memory models
qenlo-memory stop
```

Running plain `qenlo-memory` opens a welcome screen. In a terminal, memories print as cards showing the kind, agent and project on top, and `stats` charts who wrote what. Piped (which is how agents run it), it prints the standard one-line-per-memory format. `NO_COLOR` disables styling and `FORCE_COLOR` forces it on.

### Four kinds of memory

| Kind | What goes in it | Example |
| --- | --- | --- |
| `episodic` | Things that happened, timestamped: decisions, fixes, how a session ended | `"fixed the windows npm dll path, 2026-09-26"` |
| `semantic` | Facts about you, a project or a tool | `"the qenlo python sdk needs ==0.1.0a11, plain pip skips pre-releases"` |
| `procedural` | How to do something | `"release: tag, run sdk-release.yml, verify SHA256SUMS"` |
| `long_term` | Durable facts about you, loaded into every session | `"prefers the smallest diff that works"` |

Each kind is stored in qenlo's `user_id` field. qenlo filters natively on `user_id` and `timestamp`, so kind and time filters run inside the vector search itself. Agent and project filters over-fetch and then trim.

## What it wires up

```
~/.qenlo-memory/brain/
  RULES.md        always-on instruction
  skill/SKILL.md  agent skill
  profile.md      long-term memories, rewritten whenever one changes
```

| Agent | Skill (link to `brain/skill`) | Instructions | Hooks |
| --- | --- | --- | --- |
| Claude Code | `~/.claude/skills` | `~/.claude/rules/qenlo-memory.md` (link) | SessionStart, UserPromptSubmit |
| Codex (CLI, app, IDE) | `~/.agents/skills`, `~/.codex/skills` | `~/.codex/AGENTS.md` | `~/.codex/hooks.json` |
| Cursor (IDE, cursor-agent) | `~/.agents/skills` | `~/.cursor/rules/qenlo-memory.mdc` | `~/.cursor/hooks.json` |
| Antigravity (app, IDE, `agy`) | `~/.gemini/config/skills` | `~/.gemini/config/rules/qenlo-memory.md` (link) | no |
| Gemini CLI | `~/.agents/skills` | `~/.gemini/GEMINI.md` | SessionStart, BeforeAgent |
| OpenCode | `~/.agents/skills` | `~/.config/opencode/AGENTS.md` | no |
| Copilot CLI | `~/.copilot/skills` | `~/.copilot/copilot-instructions.md` | no |
| Amp | `~/.agents/skills` | `~/.config/amp/AGENTS.md` | no |
| Factory Droid | `~/.factory/skills` | `~/.factory/AGENTS.md` | no |
| Auggie | `~/.augment/skills` | `~/.augment/rules/qenlo-memory.md` (link) | no |
| Goose | `~/.config/goose/skills` | `~/.config/goose/.goosehints` | no |
| Roo Code, Continue, Cline | `~/.agents/skills` where read | `~/.roo/rules`, `~/.continue/rules`, `~/Documents/Cline/Rules` (links) | no |
| Kiro, Qwen, Qoder, Windsurf, Crush, Kilo, Junie, Trae | where supported | where supported | no |
| VS Code, Zed, Claude Desktop | MCP only, with `install --mcp` | | |

Files owned solely by `qenlo-memory` are linked straight into the brain folder. Shared instruction files (`AGENTS.md`, `GEMINI.md` and so on) get a short marked block pointing to the brain instead, so your own rules stay untouched. Directory links are symlinks, or junctions on Windows (which need no admin rights). File links need Developer Mode on Windows; without it, you get a copy that the next `install` refreshes.

Claude Code and Gemini CLI get `qenlo-memory` added to their shell allowlists so recalls don't ask for permission. Codex keeps the MCP server even without `--mcp` because its sandbox blocks localhost network calls by default. Running `install` without `--mcp` preserves existing MCP entries, including custom servers.

Only agents whose config directory already exists are touched.

At session start, hooks load your long-term profile and recent memories for the current project into context. Agents without hooks get the same behavior from the skill and instruction, provided they follow them. Codex asks you to trust new hooks once before running them, so open Codex after installing and approve the `qenlo-memory` hook.

Logging every user prompt too turned out to be a mistake: in three days that produced 175 of my 288 memories—things like "push to gh" and pasted chat transcripts, some with passwords in them—burying useful notes in recall. Now hooks only store the conclusions an agent writes after finishing work as `episodic` memories.

## How it works

```
claude code ─┐ shell   qenlo-memory recall/remember   (thin client)
cursor ──────┤ ─────>        │
gemini ──────┤               │
codex ───────┤ stdio   qenlo-memory mcp          (codex, and anything wired with --mcp)
antigravity ─┘ ─────>        │ http, 127.0.0.1:7437, token in ~/.qenlo-memory/token
hooks ────────────>          v
                     qenlo-memory serve          (one daemon, started on first use)
                       ├─ ollama                 embeddings, on the GPU
                       ├─ qenlo collection       vectors + search
                       └─ sqlite                 text, kind, agent, project, time
```

The daemon exists because qenlo takes an exclusive process lock on a collection. If every agent launched its own server against the same store, the first would win and the rest would fail with `collection is already open by another handle or process`. One daemon owns the collection; everything else is a thin client that starts the daemon if it isn't running yet.

Shell attribution reads environment variables set by each harness (`AI_AGENT`, which Claude Code sets as `claude-code_<version>_agent`, plus harness-specific variables such as `CLAUDECODE` and `GEMINI_CLI`). When none match, memories are saved `by cli` unless the agent passes `--agent`. Over MCP, attribution comes from the client handshake (`codex-mcp-client`, `cursor-vscode` and so on), mapped to a short label.

### Recall: meaning, words and time

![Recall adds three scores: meaning, exact words and time](docs/img/recall.png)

A 22M-parameter embedding model is small enough to run anywhere, which also means it blurs the exact strings agents care about: names, ports, versions and paths. Since 0.3, `Store.recall` combines three signals instead of relying on meaning alone:

- Meaning: the query's embedding against every current memory, exact search in qenlo.
- Words: BM25 over SQLite's FTS5 index, scaled by the best hit and weighted by how strong that hit is—in a small store almost every word looks common, so raw BM25 turns into noise.
- Time: when the query names a date or window ("yesterday", "last week", "in September", "3 days ago"), a second dense search restricted to that timestamp range in qenlo.

The base score is `0.5 * meaning + 0.5 * words + 0.4 * time` (normalized per query).

**New in 0.7.0** — When you ask about deployment and rollback, the best match stays first. If it only covers deployment, a close match about rollback can move ahead of another deployment note. The bonus is capped at 12% of the original score. It uses the existing candidates and needs no extra model calls.

In `context`, task matches still come first. The recent section gives each writer a turn before showing a second note from the same writer. Tentative and disputed notes stay available through `recall` and `pending`. Overlapping requests for identical Ollama inputs share the embedding work, and every caller searches the live store.

See the [design notes and 27 papers](research/multi-agent-0.7.md) for the tradeoffs. The numbers below predate 0.7.0. The [original fusion study](research/findings.md) used LoCoMo and LongMemEval with the default model.

| Ranker | LoCoMo facts R@5 | LoCoMo turns R@5 | LongMemEval-S recall@5 |
| --- | ---: | ---: | ---: |
| 0.2 (meaning only) | 51.3 | 45.1 | 83.1 |
| 0.3 | **58.7** | **57.6** | **87.7** |

On LoCoMo questions that mention a time, the time channel alone adds 6 points. A recency bonus, the obvious alternative, made accuracy worse.

### When a fact changes

![Port 5432 struck through and replaced by port 6543; the old fact stays in history](docs/img/replaced.png)

An old port or a reversed decision that keeps showing up is worse than no memory. In a test with 20 changing facts and 200 distractors, plain append-only memory returned the stale value first 60% of the time.

`remember` prints related memories when saving a new fact (cosine >= 0.82, tuned on my own memories), and `--replaces <id>` chains them: the old entry leaves search while `history <id>` keeps it marked "replaced by #new". With `--replaces`, the current value ranked first 20 out of 20 times, and the candidate list surfaced every old version. The store never guesses what counts as an update; the agent calling it is already an LLM, so the store hands it candidates and preserves the chain (the same invalidate-don't-delete model as Zep, Engram and TEPA).

```bash
qenlo-memory remember "the daemon listens on 7438" --kind semantic
#   remembered #52
#   related memories. if #52 updates one of them, run the same remember again with --replaces <id> ...
#   #12 semantic | by codex | ... | the daemon listens on 7437
qenlo-memory remember "the daemon listens on 7438" --kind semantic --replaces 12
qenlo-memory history 12
```

For facts meant to be updated in place, pass a key: `--key staging.db.port`. The next write with that key in the same project replaces the prior one without needing an ID or similarity match. In the update test, keys also kept the latest value on top 20 out of 20 times.

For older append-only memories, `qenlo-memory review` groups notes that look like the same fact written multiple times using qenlo's exact search so an agent can link the stale ones. On my 243 memories, it found 31 groups, starting with a release described in one note as "not merged to prod" and in a later one as "deployed".

`qenlo-memory export` dumps everything as JSON Lines (including replaced versions), and `qenlo-memory import <file>` restores current notes. Disputed notes return as tentative, and key collisions must be resolved before retrying a rejected batch. `import` also reads Mem0, Zep and Letta exports, as well as plain Markdown or text files with one memory per line (such as a pasted ChatGPT or Claude memory list). `--to <url>` imports into a remote server instead ([docs/deploy.md](docs/deploy.md#moving-memories-in)).

### Conflicts, races and unreviewed notes (0.5)

Most of 0.5 came from [a public thread](https://x.com/oanaolt/status/2122721473089642763) where builders stress-tested 0.4 (thanks to 0xEddie, Sandhya, Jonathan Bui, John Martin and Oana Olteanu).

Version 0.4 left it to the writer to notice stale facts, so two unlinked notes that contradicted each other both stayed live without warning. Version 0.5 adds symbolic checks with no model in the loop:

- Write-time conflict flags: related memories go through a slot check (the same symbolic pre-filter LatticeMind and MEMOIR run before an LLM) looking for the same noun with a different value (`port 7437` vs `port 7438`), or a flipped `"not"` in short notes. A match prints `CONFLICT` and labels the older memory `possibly stale: newer #N disagrees` in `recall`, `recent` and `context`. It flags the note without deleting it; resolve it with `--replaces`, `forget` or `confirm`, or pass `--strict` to refuse conflicting writes outright.
- Compare-and-swap: `--key K --expect <id>` saves only if the key still points to that ID (`--expect 0` requires the key to be unset). Otherwise nothing is written and the error names the current value and author. `--replaces` on an already-replaced ID is refused the same way.
- Tentative vs trusted: `--tentative` stores an unverified note that stays searchable but out of session-start context until promoted with `confirm <id>`. Disputed notes require `confirm <id> --expect N` and fail if a newer disagreement landed during review (closing a race 0xEddie found in 0.5.0). `pending` lists everything awaiting review, and session context reports the count.
- Change log and diff check: `changes --days 7` lists recent replacements side by side. `git diff | qenlo-memory check` checks lines of a diff against stored memories using the same slot check and exits 1 on a conflict, though it won't catch contradictions phrased in completely different words.

Measured on my store: across the 49 near-duplicate pairs `review` finds, a naive overlap check flagged 37 pairs (mostly false positives from dates, hashes and counts). The slot check flags 1 borderline pair. I have not measured recall on real contradictions yet, so expect false negatives: the check is tuned to stay quiet.

A concurrency test (8 agents x 25 writes through the daemon store, half racing on one key with `--expect`) caught a 0.4 bug on its first run: request threads shared a SQLite connection outside the lock and failed with `bad parameter or other API misuse`. Every SQLite statement is serialized now. `tests/test_concurrency.py` verifies without Ollama that SQLite, FTS5 and qenlo agree on row counts, no compare-and-swap winner is dropped from history, and the store reopens cleanly.

Next, 100 agents hit the real daemon and real Ollama embeddings simultaneously on a copy of my store (`research/src/load.py`). That exposed two 0.4 bottlenecks fixed in 0.5:

- Python's HTTP server defaulted to a listen backlog of 5 connections, causing Windows to reset 71 of 1,000 simultaneous writes. Raising the backlog to 1,024 delivered 1,000 out of 1,000 across three runs.
- Previously, every write synced SQLite's rollback journal and wrote its own qenlo WAL file (~7.5 ms each), queuing 100 writers for ~0.9 s before embedding. Concurrent writers now share one SQLite WAL transaction (using a savepoint per writer so conflicts roll back individually) and one qenlo batch, lifting the store layer from 109 to 1,865 writes/s across 100 threads. Concurrent Ollama embed requests are pooled into single calls as well.

| 100 agents, real daemon + Ollama | Calls | Failures | Calls/s | p50 |
| --- | ---: | ---: | ---: | ---: |
| Mixed sessions, 0.5 before embed pooling | 3,259 | 0 | 48.9 | 1.9 s |
| Mixed sessions, 0.5 with pooling | 3,259 | 0 | ~70 | ~1.25 s |
| All 100 writing 10 each at once, 0.5 | 1,000 | 0 | ~75 | 1.2 s |
| Mixed, realistic pace (<=5 s between calls) | 1,315 | 0 | | recall 197 ms |

The remaining bottleneck is Ollama itself (~100 embeds/s on my RTX 4050 laptop), because writes must embed their text. After every run, SQLite, FTS5 and qenlo match on row counts, no key holds two current values, and no history chain forks.

### Embedding models and GPU routing

The default model is `snowflake-arctic-embed:33m` via Ollama (33M parameters, 384 dimensions, Apache-2.0, 58 MB VRAM on my RTX 4050). On our memory benchmarks (`research/experiments/E2-embedders`), it beats the older 22M default by +2.0 memscore across every suite at the same query latency. When upgrading from an older default, the daemon pulls the new model and re-embeds memories from SQLite on its next start.

`qenlo-memory models` lists the twelve tested Ollama models from 46 MB to 1.2 GB (Arctic v1 and v2, Nomic, Mixedbread, BGE-M3, EmbeddingGemma, Qwen3-Embedding, Granite and MiniLM), along with their dimensions, sizes and training prefixes. Running `qenlo-memory models use nomic-embed-text` pulls the model, sets it as the default, and restarts the daemon so it re-embeds all memories from SQLite into a fresh collection. Any other Ollama tag works too (without prefixes), and `QENLO_MEMORY_MODEL` overrides the model for a single shell.

Earlier prototypes bundled PyTorch and `sentence-transformers` inside the daemon, requiring a 2 GB CUDA download just to run a 22M-parameter model when Ollama was already running on the GPU. Calling Ollama over local HTTP leaves this package with zero ML dependencies.

Ollama runs embeddings on the GPU when available. qenlo searches on the CPU until a store crosses 4,096 memories, then switches to `automatic` mode on the next daemon start, offloading to the GPU via wgpu once at least that many memories match a query. Below 4,096 rows, transferring a small matrix and initializing wgpu (~200 MB RAM) costs more than scanning on the CPU. `qenlo-memory stats` reports where both ran.

## Numbers

Measured on my laptop (RTX 4050, Ollama 0.34.4) on a copy of my own store containing 243 real memories written by my agents (`research/src/footprint.py`):

| Metric | p50 | p95 |
| --- | --- | --- |
| `recall`, end to end (query embed + dense/BM25/time search + SQLite join) | 37 ms | 51 ms |
| `remember` (embed + SQLite + qenlo WAL + related-memory check) | 43 ms | 57 ms |
| Process RAM with store open | 43 MB | (Python alone: 35 MB) |
| Store size on disk | 0.9 MB | |
| Installed size | 52 MB | |

Most of a recall is the Ollama embedding call; exact vector search at this size is a rounding error. These timings are in-process; an MCP call from an agent adds one local HTTP hop.

### Retrieval on CPU without an LLM (Dec 2026)

I re-ran both retrieval benchmarks on a 4-vCPU Xeon with no GPU, computing embeddings locally on CPU with ONNX Runtime and using the version of `recall_prod` available at the time. These runs score retrieval only (whether the supporting sessions come back near the top), with no answer generation and no LLM judge.

![qenlo-memory against the best published LLM-free number on each metric](docs/img/llm-free-retrieval.png)

On the cleaned LongMemEval-S release (470 questions) with `bge-small-en-v1.5`, the December 12 ranker scored **92.34 R_all@5** and **97.23 R_all@10**, ahead of every published LLM-free score I found (alirng/recall reports 90.6 and 95.5). It trails mnemoteca slightly on `R_any@5` (98.94 vs 99.2, roughly one question) and `NDCG@10` (94.81 vs 94.9). On LoCoMo with `bge-base-en-v1.5`, it ties dig and sits 0.76 points behind alirng/recall on `hit@5` (91.34 vs 92.1). Treating gaps under 0.5 points as ties, it leads on two of seven metrics by ~1.7 points, ties on four, and trails on one.

Those headline runs use different embedders on each dataset. With the store's default weights (`snowflake-arctic-embed-s`), LoCoMo scores **91.80 hit@5**, **85.77 recall@5** and **80.38 NDCG@10**, level on the first two and 1.48 ahead on NDCG@10. LongMemEval-S has not been re-run with `snowflake-arctic-embed-s` and `recall_prod`; the 0.4 ranker with it trails alirng/recall and mnemoteca by 0.6 to 1.1 points on three of four metrics. Using `bge-small-en-v1.5` on both datasets gives two ahead, three level and two behind.

Caveats: competing projects used their own embedders and mostly the original 500-question LongMemEval file, our ranker weights were tuned on the same questions they are scored on, and the headline runs used `bge` embedders whereas the store defaults to `arctic-33m` in Ollama. Full tables and rerun commands are in [research/RESULTS-2026-12-12.md](research/RESULTS-2026-12-12.md), `research/src/charts_2026_12_12.py` plots the chart, and the [benchmark paper](https://a3ro-dev.github.io/qenlo-memory/paper/) covers the ablation, misses by question type and limitations (source in `paper/`).

### Against EdgeMem and MemGAS (0.4)

EdgeMem (arXiv:2609.05553, Sep 2026) is the strongest published memory system that runs without an LLM. On its LongMemEval-S setup (470 questions, every turn indexed, cleaned release, byte-identical file), with no LLM anywhere:

| System | R@3 | NDCG@3 | R@10 | NDCG@10 |
| --- | ---: | ---: | ---: | ---: |
| EdgeMem (paper) | 81.49 | 90.49 | 93.83 | 92.80 |
| MemGAS (from EdgeMem's table) | 78.51 | 86.83 | 94.47 | 89.96 |
| **qenlo-memory 0.4** (`arctic-33m`) | **82.77** | **91.44** | **94.89** | **93.81** |

`R` is strict session recall (every gold session in the top k). Retrieval takes 0.6 ms after the query embedding (`research/src/lme_retrieval.py`).

For end-to-end QA across all 500 LongMemEval-S questions, judged with LongMemEval's per-type prompts: **71.6%** overall (task average 76.9%, abstention 76.7%). Per type: single-session user 95.7%, assistant 98.2%, knowledge update 85.9%, preference 70.0%, temporal 62.4%, multi-session 48.9%. Memory stays LLM-free; LLMs were only the reader (`nemotron-3-ultra`, thinking off) and judge (`nemotron-3.5-lightning`) via NVIDIA's free API. EdgeMem reports 60.0% with `gpt-4o-mini` and Supermemory reports ~85% with `gpt-4o`, so neither is a same-reader comparison. Readout pulled the top whole sessions scoring within 0.8x of the best (2 to 6 sessions); on a 195-question stratified subset, a plain top-10-turn readout scored higher (79.5% vs 71.3%), making readout the next priority, especially for multi-session questions (`research/src/qa.py dynamic --cot`).

### Against Mem0

![Dot-matrix comparison with Mem0: recall@5, search latency, peak RAM and install size](docs/img/vs-mem0.png)

Tested with the same embedding model in the same Ollama instance across 2,541 LoCoMo facts and 1,982 questions, using each system's own add and search code with Mem0 2.2.1 on its LLM-free path (`infer=False`, local Qdrant, run via `research/src/vs_mem0.py`):

| System | recall@5 | Search p50 / p95 | Add (mean) | Peak RAM | Installed |
| --- | ---: | ---: | ---: | ---: | ---: |
| Mem0 | 46.6 | 48 / 56 ms | 34 ms | 122 MB | |
| Mem0 with `[extras]` (BM25) | 54.3 | 50 / 60 ms | 50 ms | 154 MB | 1.0 GB |
| **qenlo-memory** | **58.1** | **34 / 53 ms** | 59 ms | **47 MB** | **52 MB** |

Writes are slower in `qenlo-memory` because every save searches for older memories it might replace. Published 67% to 97% scores from Mem0, Zep and Supermemory measure LLM-graded answer accuracy with an LLM and server in the loop, so they are not comparable to retrieval recall here.

## Run it as a server

For clients that cannot run local commands (`claude.ai`, ChatGPT, mobile apps, CI) or teams sharing one memory store, `qenlo-memory-server` exposes the same store and tools over HTTPS with API keys, per-tenant isolation, and a small CPU ONNX embedding model baked into the Docker image (no Ollama or GPU required). It runs in 512 MB of RAM (roughly $4/month on Fly.io) or can embed via OpenAI, Voyage, Jina, Mistral, Cohere or Gemini with a single environment setting. Move local notes up with `qenlo-memory export | qenlo-memory import - --to <url>`. See [docs/deploy.md](docs/deploy.md) for hosting instructions and client setup.

## Android app

A companion [Android app](android/README.md) ports the memory engine (`store.py`, three-channel recall, FTS5 BM25, conflict detection and ONNX `bge-small-en-v1.5` embeddings) to Kotlin with no internet permission. It connects to mobile AI apps through Share, text selection, an opt-in accessibility bubble and a one-tap profile copy. See [docs/updates.md](docs/updates.md#android) for signed APK releases and Obtainium updates.

## What building it on qenlo taught me

When I started this, qenlo was in alpha, and building `qenlo-memory` exposed four things (two design choices and two bugs):

- Records in qenlo store only an ID, `user_id`, timestamp and vector, with no arbitrary payload. Text and provenance live in SQLite alongside the collection, matched by ID.
- Deleted IDs in qenlo are never reused. SQLite's `AUTOINCREMENT` enforces the same rule, so the two stay aligned automatically.
- Every write creates its own WAL file and `open` replays them. In `alpha.10`, `flush()` returned early after each commit instead of compacting into a snapshot, causing the WAL to grow without bound. Building this surfaced the bug, and [alpha.11](https://github.com/a3ro-dev/qenlo/releases/tag/sdk-v0.1.0-alpha.11) fixed it. `qenlo-memory` calls `flush()` at startup and every 256 writes, and still rebuilds the collection from SQLite if a crash leaves the two out of sync.
- Agent memory follows a "write one note, then search" pattern. Up through `alpha.11`, every write invalidated qenlo's search matrix, forcing the next search to copy the full collection. [beta.1](https://github.com/a3ro-dev/qenlo/releases/tag/sdk-v0.1.0-beta.1) keeps vectors once in the buffer search reads, making add-then-search 13x faster at 2,000 rows while cutting memory per row by 40%.

## Limits

- It is local and single-user. The daemon binds to `127.0.0.1` and checks a token in your home directory, so any process running as your user can read your memories.
- The Antigravity app and Antigravity IDE send the same client name; `agy` is distinguished via its parent process, while the other two both appear as `antigravity`.
- Commands run from a shell whose harness sets none of the recognized environment variables are recorded as `by cli` unless `--agent` is passed.
- Secret redaction is a regex for common key formats; it will miss custom formats or unusual tokens.
- There is no automatic consolidation or LLM in the loop. Updates rely on the calling agent passing `--replaces` or `--key`. The slot check catches conflicting values and flipped negations, not contradictions stated in different words or hedged wording like `"always"` changing to `"usually"`, and it never resolves conflicts on its own.
- `qenlo-memory check` flags contradictions; it does not block anything. Nothing stops an agent from ignoring a stored decision unless you wire `check` into CI or a hook.
- A `possibly stale` label names only the newest disagreeing note. If a third note contradicts it later, the pointer moves to the newest one; earlier disagreements remain live memories but are no longer linked on the label.
- The 100-agent load tests ran on one RTX 4050 laptop with Ollama and have not been reproduced on other hardware (`research/src/load.py`).
- The 0.4 reader struggled with multi-session (48.9%) and temporal (62.4%) answers (`research/findings.md`). Retrieval and answer quality on 0.7.0 have yet to be benchmarked.

## Site, paper and tests

`site/` holds the launch site, built with Vite + Solid. Its dithered 3D memory sphere, charts and consoles are rendered by [dither-ui](https://github.com/drvova/dither-ui) (MIT, by Sasha Fortel), vendored in `site/src/dither-kit` with its license. Run `cd site && npm ci && npm run dev` locally; pushing to `main` deploys to GitHub Pages. The benchmark paper, figures and PDF live in `site/public/paper/`, and `python3 paper/build.py` rebuilds them from `research/data/results.jsonl`.

To run the Python test suite locally without Ollama:

```bash
uv sync --locked --extra server
uv run --locked --extra server pytest -q tests --ignore=tests/test_smoke.py
```

Run `uv run --locked --extra server pytest -q tests` if Ollama is running with the default model.

## License

Apache-2.0, same as qenlo. Made by Akshat Singh Kushwaha.
