# qenlo-memory

**[a3ro-dev.github.io/qenlo-memory](https://a3ro-dev.github.io/qenlo-memory/)**, the whole thing explained with live 3D, by Akshat Singh Kushwaha ([a3ro-dev](https://github.com/a3ro-dev)). the retrieval benchmark is written up as a [short paper](https://a3ro-dev.github.io/qenlo-memory/paper/) ([pdf](https://a3ro-dev.github.io/qenlo-memory/paper/qenlo-memory-benchmark-paper.pdf)).

![one memory, every agent: agent names in ascii streaming into one shaded sphere](docs/img/one-memory.png)

i use claude code, codex, cursor, antigravity, gemini cli and copilot. each one starts every session knowing nothing, and none of them knows what the others figured out an hour ago. so the same release steps, the same preferences and the same "no, we tried that" get explained again, once per agent.

qenlo-memory is one local memory that all of them share. it's a CLI your agents run from their shell, one brain folder they all link to, and hooks. an MCP server is still there for agents without a shell. every agent can read everything, and every memory records which agent wrote it, so `recall` might hand claude code a fix that codex found yesterday, labeled `by codex`.

qenlo-memory and [qenlo](https://github.com/a3ro-dev/qenlo) are two separate projects. qenlo is the core: an embedded vector database i'm building, in rust. qenlo-memory is a product built on top of it, through its python sdk (`qenlo==0.1.0b2`), and it has its own releases and its own benchmark. building a real product on qenlo was also a way to find out where it hurts.

## install

mac and linux:

```bash
curl -fsSL https://raw.githubusercontent.com/a3ro-dev/qenlo-memory/main/install.sh | sh
```

windows (powershell):

```powershell
irm https://raw.githubusercontent.com/a3ro-dev/qenlo-memory/main/install.ps1 | iex
```

the script installs [uv](https://docs.astral.sh/uv/) if you don't have it, installs the `qenlo-memory` CLI with it (the only dependencies are `qenlo` and `mcp`), and runs `qenlo-memory install`. that installs [ollama](https://ollama.com) if it's missing (winget or the official installer on windows, brew or the app on a mac, the official script on linux), starts it if it's stopped, and pulls the embedding model with a progress bar. ollama does the embeddings, on your GPU if you have one. that last step writes the brain folder, `~/.qenlo-memory/brain/`, then finds every coding agent on the machine and links the skill and the always-on instruction into it, lets the agent run `qenlo-memory` without asking where it can, and adds hooks where the agent supports them. `install --mcp` also wires the MCP server into every agent. it backs up each file it edits to `<file>.bak` once, and running it again only replaces its own entries. `qenlo-memory install --dry-run` shows what it would touch without writing anything.

qenlo publishes wheels for windows x64, linux x86_64 and apple silicon macs. intel macs and linux arm aren't covered yet.

restart your agents. to upgrade an older install, run the same installer once per machine. on windows it stops running MCP servers so the files can be replaced.

### updates from 0.6.0

`qenlo-memory update --check --json` checks the latest stable release without changing your install. opt into daily downloads with `qenlo-memory update --enable`. close MCP clients before running `qenlo-memory update --apply`, then follow the printed steps. disable downloads with `qenlo-memory update --disable`. see [desktop and Android updates](docs/updates.md) for signing and release instructions.

## pick up another agent’s work

```sh
qenlo-memory context "finish the release" --project . --budget 2000
qenlo-memory facets
qenlo-memory recall "release checks" --project . --json
qenlo-memory lookup release.branch --project . --json
```

Run these from anywhere in the checkout. The briefing puts task matches first, includes recent work and preferences, and leaves tentative or disputed text for review. A missing key returns `null`. Use the current ID with `remember --key release.branch --expect <id>` in the same project, or 0 to create the key. If the ID changed, read it again before writing.

For agents without a shell, use the MCP tools `context`, `facets`, `recall` and `lookup`. Pass the repository name on a remote server. See the [agent guide](skills/qenlo-memory/SKILL.md), [integration index](docs/integration.md) and [Android app](android/README.md).

## what it wires up

```
~/.qenlo-memory/brain/
  RULES.md        the always-on instruction
  skill/SKILL.md  the skill
  profile.md      your long-term memories, rewritten whenever one changes
```

| agent | skill (link to brain/skill) | instructions | hooks |
| --- | --- | --- | --- |
| claude code | `~/.claude/skills` | `~/.claude/rules/qenlo-memory.md` (link) | SessionStart, UserPromptSubmit |
| codex (cli, app, ide) | `~/.agents/skills`, `~/.codex/skills` | `~/.codex/AGENTS.md` | `~/.codex/hooks.json` |
| cursor (ide, cursor-agent) | `~/.agents/skills` | `~/.cursor/rules/qenlo-memory.mdc` | `~/.cursor/hooks.json` |
| antigravity (app, ide, `agy`) | `~/.gemini/config/skills` | `~/.gemini/config/rules/qenlo-memory.md` (link) | no |
| gemini cli | `~/.agents/skills` | `~/.gemini/GEMINI.md` | SessionStart, BeforeAgent |
| opencode | `~/.agents/skills` | `~/.config/opencode/AGENTS.md` | no |
| copilot cli | `~/.copilot/skills` | `~/.copilot/copilot-instructions.md` | no |
| amp | `~/.agents/skills` | `~/.config/amp/AGENTS.md` | no |
| factory droid | `~/.factory/skills` | `~/.factory/AGENTS.md` | no |
| auggie | `~/.augment/skills` | `~/.augment/rules/qenlo-memory.md` (link) | no |
| goose | `~/.config/goose/skills` | `~/.config/goose/.goosehints` | no |
| roo code, continue, cline | `~/.agents/skills` where read | `~/.roo/rules`, `~/.continue/rules`, `~/Documents/Cline/Rules` (links) | no |
| kiro, qwen, qoder, windsurf, crush, kilo, junie, trae | where supported | where supported | no |
| vs code, zed, claude desktop | MCP only, with `install --mcp` | | |

files that are only ours are links into the brain. files you write in too (`AGENTS.md`, `GEMINI.md`...) get a short marked block that points at the brain instead, because a link would take the whole file. directories are symlinks, or junctions on windows, which need no admin. file links need developer mode on windows; without it you get a copy that the next install refreshes.

claude code and gemini cli get `qenlo-memory` added to their shell allowlist, so recalls don't ask for permission. codex keeps the MCP server even without `--mcp`: its sandbox blocks network by default, and the CLI reaches the daemon over localhost. running `install` without `--mcp` preserves existing MCP entries, including custom servers.

it only touches agents whose config directory already exists.

the hook loads your long-term memories and the latest ones for the current project into the agent's context at session start. agents without hooks get the same from the skill and the instruction, as long as they actually follow it. codex asks you to trust new hooks before it runs them, so open codex once after installing and approve the qenlo-memory hook.

it used to log every prompt too. in three days that was 175 of my 288 memories, things like "push to gh" and whole pasted chats, some with passwords in them, and they buried the real ones in recall. a prompt isn't a memory. the conclusion an agent writes down after the work is, so that's what episodic holds now.

## how it works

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

the daemon exists because of how qenlo works. it takes an exclusive process lock on a collection. if every agent launched its own server against the same store, the first one would win and the rest would get `collection is already open by another handle or process`. so there's exactly one owner. everything else is a thin client that starts the daemon if it isn't already running.

attribution comes from the shell. agents set environment variables for the commands they run: `AI_AGENT` is becoming the shared one (claude code sets `claude-code_<version>_agent`), and there are per-harness ones like `CLAUDECODE` and `GEMINI_CLI`. when none match, the memory is written `by cli` and the instruction asks the agent to pass `--agent`. over MCP, the name comes from the handshake instead: every client sends its own name (`codex-mcp-client`, `cursor-vscode`, ...), and the server maps that to a short label.

### recall: meaning, words, and time

![recall adds three scores: meaning, exact words, and time](docs/img/recall.png)

0.2 searched by meaning alone. a 22M-parameter embedding model is small enough to run anywhere, and small enough to blur exactly what agents remember: names, ports, versions, paths. so 0.3 searches three ways and adds the scores:

- **meaning**: the query's embedding against every current memory, exact search in qenlo.
- **words**: bm25 over sqlite's FTS5 index, which ships with python. scaled by its best hit, and trusted only as far as that hit is real evidence, because in a store of a few memories every word is common and bm25 is noise.
- **time**: if the query names one ("yesterday", "last week", "in september", "3 days ago"), a second dense search restricted to that window. qenlo filters timestamps natively, so this costs one more exact search.

`0.5 · meaning + 0.5 · words + 0.25 · time`, each normalised per query. the recipe came out of a [closed-loop study](research/findings.md) of about sixty memory papers, measured on LoCoMo and LongMemEval with the default model:

| | LoCoMo facts R@5 | LoCoMo turns R@5 | LongMemEval-S recall@5 |
| --- | ---: | ---: | ---: |
| 0.2, meaning only | 51.3 | 45.1 | 83.1 |
| 0.3 | **58.7** | **57.6** | **87.7** |

on the LoCoMo questions that name a time, the time channel alone adds 6 points. a recency bonus, the obvious other idea, made things worse.

### when a fact changes

![port 5432 struck through and replaced by port 6543; the old fact stays in history](docs/img/replaced.png)

an old port or a reversed decision that keeps coming back is worse than no memory. in a test with 20 facts that change and 200 distractors, plain append-only memory put the stale value on top 60% of the time.

so `remember` now shows the memories its new fact is probably about (cosine ≥ 0.82, tuned on my real memories), and `--replaces <id>` links them: the old one leaves search, and `history <id>` still shows it as "replaced by #new". with that, the new value was on top 20 out of 20 times, and the related list caught every old version. the store doesn't guess what counts as an update. the agent calling it is the LLM that can tell, so the store gives it the candidates and keeps the chain (the same invalidate-don't-delete idea as zep, engram and tepa).

```bash
qenlo-memory remember "the daemon listens on 7438" --kind semantic
#   remembered #52
#   related memories. if #52 updates one of them, run the same remember again with --replaces <id> ...
#   #12 semantic | by codex | ... | the daemon listens on 7437
qenlo-memory remember "the daemon listens on 7438" --kind semantic --replaces 12
qenlo-memory history 12
```

for facts that are made to change, the agent can name the slot instead: `--key staging.db.port`. the next memory with that key in the same project replaces the old one, with no id and no similarity guess. the agent writing the memory is already an LLM, so it does the structuring at write time and the store never needs one. in the update test, keys alone kept the new value on top 20 out of 20 times.

memories saved before any of this are append-only. `qenlo-memory review` groups the ones that look like the same fact written twice, using qenlo's exact search over every memory, so an agent can link the stale ones. on my own 243 memories it found 31 groups. the first one was a release that one memory called "not merged to prod" and a later one called "deployed".

`qenlo-memory export` writes everything as json lines, replaced versions included, and `qenlo-memory import <file>` restores current notes only. Disputed notes return as tentative. Resolve key collisions before retrying a rejected batch. it also reads mem0, Zep and Letta exports, and markdown or text with one memory per line, like a ChatGPT or Claude memory list pasted into a file. `--to <url>` imports into a deployed server instead ([docs/deploy.md](docs/deploy.md#moving-memories-in)).

### conflicts, races and unreviewed notes (0.5)

most of 0.5 came out of [a public thread](https://x.com/oanaolt/status/2122721473089642763) where builders pushed on 0.4 (thanks 0xEddie, Sandhya, Jonathan Bui, John Martin and Oana Olteanu).

0.4 left one thing to the writer: noticing. two unlinked notes that disagree both stayed live, and nothing told a reader which one was current. 0.5 adds the checks that need no model:

- **contradictions are flagged at write time.** each related memory goes through a slot check, the cheap symbolic step LatticeMind and MEMOIR run before any LLM: the same word followed by a different value (`port 7437` vs `port 7438`), or, in short notes, one saying "not" where the other doesn't. a hit prints as `CONFLICT`, and the older memory stays live labelled `possibly stale: newer #N disagrees`, in recall, recent and session context. it's a flag, not a ruling. the writer settles it with `--replaces`, `forget` or `confirm`. `--strict` refuses the write instead.
- **compare-and-swap.** `--key K --expect <id you read>` saves only if the key still points at that id (`--expect 0` means it was empty). otherwise nothing is saved and the reply names the current value and who wrote it. `--replaces` on a memory someone already replaced is refused the same way. this closes the lost update the lock never did: the lock stopped corruption, not two agents both overwriting what they read.
- **tentative vs trusted.** `--tentative` saves a guess that's searchable but kept out of session-start context. `confirm <id>` promotes it. a memory marked `newer #N disagrees` needs `confirm <id> --expect N`, and it's refused if a newer disagreement landed while you were reviewing (a race 0xEddie found in 0.5.0). review happens at promotion, not on every write. `pending` lists everything waiting on a decision, and session context says how many there are.
- **what changed.** `changes --days 7` lists every replaced memory next to its replacement.
- **checking work against memory.** `git diff | qenlo-memory check` runs every line through the same slot check against the closest memories, and exits 1 on a hit, so CI or a hook can stop on it. it catches changed values and flipped negations. it doesn't catch a decision broken in other words.

measured on my real store: of the 49 near-duplicate pairs `review` finds, the first, naive version of the check flagged 37, almost all false (dates, hashes, counts). the slot version flags 1, and that one is borderline. I haven't measured recall on real contradictions yet, so expect misses: the check is tuned to stay quiet.

a stress test (8 agents × 25 writes against the store the daemon serves, half of them racing on one key with `--expect`) found a real 0.4 bug on its first run: request threads shared one sqlite connection outside the lock, and under concurrent reads and writes sqlite failed with `bad parameter or other API misuse`. every statement is serialised now. the test checks that sqlite, fts5 and qenlo agree on the row count, that no compare-and-swap winner is lost from the history chain, and that the store reopens cleanly. it runs in `tests/test_concurrency.py`, with no ollama needed.

then 100 agents at once, through the real daemon and real embeddings, on a copy of my store (`research/src/load.py`). that found two more 0.4 limits and 0.5 fixes both:

- **100 agents connecting at the same moment got connections reset.** python's http server keeps a backlog of 5 pending connections, and windows resets the rest. 71 of 1,000 simultaneous writes never arrived. the backlog is 1,024 now: 1,000 out of 1,000, three runs out of three.
- **writes queued behind the disk.** each write synced sqlite's rollback journal and wrote its own qenlo WAL file, about 7.5 ms, so 100 writers waited about 0.9 s each before any embedding. now writers that arrive together share one sqlite transaction (a savepoint each, so one writer's conflict undoes only its own write) and one qenlo batch, and sqlite runs in WAL mode. the store itself went from 109 to 1,865 writes/s from 100 threads. ollama also takes embed requests one at a time, so concurrent embeds are pooled into one request.

| 100 agents, real daemon + ollama | calls | failures | calls/s | p50 |
|---|---|---|---|---|
| mixed sessions, 0.5 before embedding requests were pooled | 3,259 | 0 | 48.9 | 1.9 s |
| mixed sessions, 0.5 with pooling | 3,259 | 0 | ~70 | ~1.25 s |
| all 100 writing 10 each at once, 0.5 | 1,000 | 0 | ~75 | 1.2 s |
| mixed, realistic pace (≤5 s between calls) | 1,315 | 0 | | recall 197 ms |

what's left is ollama: about 100 embeds/s on my rtx 4050 laptop, and a write has to embed its text. after every run, sqlite, fts5 and qenlo agree on the row count, no key has two current values, and no history chain forks.

### four kinds of memory

| kind | what goes in it | example |
| --- | --- | --- |
| `episodic` | things that happened, timestamped. decisions, fixes, how a session ended | "fixed the windows npm dll path, 2026-09-26" |
| `semantic` | facts about you, a project, a tool | "the qenlo python sdk needs `==0.1.0a11`, plain pip skips pre-releases" |
| `procedural` | how to do something | "release: tag, run sdk-release.yml, verify SHA256SUMS" |
| `long_term` | durable facts about you, loaded into every session | "prefers the smallest diff that works" |

each kind is stored in qenlo's `user_id` field. qenlo can only filter on `user_id` and `timestamp`, so kind filters and time filters run inside the vector search itself. agent and project filters over-fetch and then trim.

### the model

the default is `snowflake-arctic-embed:33m` through ollama (0.4; it was the 22m before). it has 33M parameters and 384 dimensions, it's Apache-2.0, and it takes 58MB of VRAM on my rtx 4050. on our memory benchmarks it beats the 22m by +2.0 memscore (every suite up) at the same query latency, measured against all twelve models in the library (research/experiments/E2-embedders). if you already use the default, the daemon pulls the new model and re-embeds your memories from sqlite on its next start.

`qenlo-memory models` lists the library: twelve ollama embedding models from 46 MB to 1.2 GB (arctic v1 and v2, nomic, mxbai, bge-m3, embeddinggemma, qwen3-embedding, granite, minilm), with their dimension, size, and the query and document prefixes each one was trained with. `qenlo-memory models use nomic-embed-text` pulls the model, makes it the default, and restarts the daemon, which re-embeds every memory from sqlite into a fresh collection, because two models' vectors don't share a space. any other ollama tag works too, without prefixes. `QENLO_MEMORY_MODEL` still overrides the choice for one shell.

i started with torch and sentence-transformers in the daemon. that meant a 2GB CUDA download to run a 22M-parameter model, while ollama was already sitting on the GPU. so embeddings go through ollama's local http api, and this package has no ML dependencies at all.

on the GPU: ollama runs the embeddings there when it can. qenlo searches on the CPU until the store holds 4,096 memories, and from the next daemon start after that it opens in `automatic` mode, which uses the GPU through wgpu once that many memories match a query. qenlo's router makes the same call below 4,096 rows, because moving a small matrix to the GPU costs more than searching it, and bringing wgpu up at all costs about 200 MB of RAM. `qenlo-memory stats` shows where both actually ran.

## numbers

measured on my laptop (rtx 4050, ollama 0.34.4) on a copy of my own store, 243 real memories written by my agents (`research/src/footprint.py`):

| | p50 | p95 |
| --- | --- | --- |
| `recall`, end to end (embed the query, dense + keyword + time search, sqlite join) | 37 ms | 51 ms |
| `remember` (embed, sqlite, qenlo WAL, related-memory check) | 43 ms | 57 ms |
| process RAM with the store open | 43 MB | (python alone: 35 MB) |
| disk | 0.9 MB | |
| installed | 52 MB | |

most of a recall is the embedding call to ollama. the vector search is exact, not approximate, and at this size it's a rounding error. these are in-process numbers, and the MCP hop from an agent adds a local http request on top.

### retrieval on cpu, no llm anywhere (dec 2026)

i ran both retrieval benchmarks again on a 4-vcpu xeon with no gpu, with embeddings from open models through onnx runtime on the cpu and the same fusion `Store.recall` ships (`recall_prod`). they score retrieval only: did the sessions that hold the answer come back near the top? there's no answer generation and no llm judge.

![qenlo-memory against the best published llm-free number on each metric](docs/img/llm-free-retrieval.png)

on LongMemEval-S (the cleaned release, 470 questions) with bge-small-en-v1.5, the shipped ranker gets 92.34 R_all@5 and 97.23 R_all@10. that's ahead of every published llm-free number i found; alirng/recall has 90.6 and 95.5. it's behind mnemoteca on R_any@5 (98.94 vs 99.2, about one question) and on NDCG@10 (94.81 vs 94.9). on LoCoMo with bge-base-en-v1.5 it ties dig and is 0.76 points behind alirng/recall on hit@5 (91.34 vs 92.1). counting a gap under half a point as a tie, it leads on two of the seven numbers by about 1.7 points, ties on four and trails on one. those use a different embedder on each benchmark. with the store's default, snowflake-arctic-embed-s, LoCoMo comes out at 91.80 hit@5, 85.77 recall@5 and 80.38 NDCG@10, level on the first two and 1.48 ahead on the last. LongMemEval-S hasn't been rerun with the default and this ranker; the 0.4 ranker with it trails by 0.6 to 1.1 points on three of four numbers. with bge-small on both, the count is two ahead, three level and two behind.

the other projects used their own embedders and mostly the original LongMemEval file, the ranker was tuned on the same questions it's scored on, and these runs used bge models where the store defaults to arctic-33m through ollama. `research/RESULTS-2026-12-12.md` has every row and the commands to rerun them, and `research/src/charts_2026_12_12.py` draws the chart. the [benchmark paper](https://a3ro-dev.github.io/qenlo-memory/paper/) has the same numbers with the ablation, the misses by question type and the limits; its source and figure script are in `paper/`.

### against the llm-free field (0.4)

EdgeMem (arXiv:2609.05553, sep 2026) is the strongest published memory that runs without an llm. on its own LongMemEval-S
table (470 questions, every turn indexed, the cleaned release, byte-identical file), with no llm anywhere:

| | R@3 | NDCG@3 | R@10 | NDCG@10 |
| --- | ---: | ---: | ---: | ---: |
| EdgeMem (paper) | 81.49 | 90.49 | 93.83 | 92.80 |
| MemGAS (from EdgeMem's table) | 78.51 | 86.83 | 94.47 | 89.96 |
| **qenlo-memory 0.4** (arctic-33m) | **82.77** | **91.44** | **94.89** | **93.81** |

R is the strict reading (every gold session in the top k). recall takes 0.6 ms after the query embedding. `research/src/lme_retrieval.py` runs it.

answer accuracy on all 500 LongMemEval-S questions, judged with LongMemEval's own per-type prompts: **71.6%** (task
average 76.9%, abstention 76.7%). per type: single-session user 95.7, assistant 98.2, knowledge update 85.9, preference
70.0, temporal 62.4, multi-session 48.9. the memory stays llm-free; the llm is only the benchmark's reader
(nemotron-3-ultra, no thinking) and judge (nemotron-3.5-lightning), both on nvidia's free api. EdgeMem reports 60.0 on
the same questions (gpt-4o-mini reader); supermemory's published ~85% uses gpt-4o, so neither is a same-reader
comparison. readout: the best whole sessions, as many as score within 0.8x of the best (2-6). on a 195-question
stratified subset a plain top-10-turn readout did better (79.5% vs 71.3%), so the readout is the next thing to fix,
especially multi-session. `research/src/qa.py dynamic --cot` reproduces it.

### against mem0

![dot-matrix comparison with mem0: recall@5, search latency, peak RAM and install size](docs/img/vs-mem0.png)

same embedding model in the same ollama, the same 2,541 LoCoMo facts and 1,982 questions, each system's own add and search code, mem0 2.2.1 on its llm-free path (`infer=False`, local qdrant). `research/src/vs_mem0.py` runs both.

| | recall@5 | search p50 / p95 | add (mean) | peak RAM | installed |
| --- | --- | --- | --- | --- | --- |
| mem0 | 46.6 | 48 / 56 ms | 34 ms | 122 MB | |
| mem0 with `[extras]` (its bm25) | 54.3 | 50 / 60 ms | 50 ms | 154 MB | 1.0 GB |
| qenlo-memory | 58.1 | 34 / 53 ms | 59 ms | 47 MB | 52 MB |

qenlo-memory writes are slower because every save looks for a memory it might replace. mem0, zep and supermemory publish 67-97% on these benchmarks, but those are answer accuracy graded by an llm, with an llm and a server in the loop, so they don't compare to the recall numbers here.

## use it yourself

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
git diff | qenlo-memory check            # exit 1 on a hit
qenlo-memory export > memories.jsonl
qenlo-memory stats
qenlo-memory models
qenlo-memory stop
```

run plain `qenlo-memory` for a welcome screen. in a terminal, memories come out as cards with the kind, agent and project on top, and `stats` draws who wrote what. piped, which is how agents run it, it's the same one-line-per-memory text as always. `NO_COLOR` turns the styling off and `FORCE_COLOR` turns it on.

## what building it on qenlo taught me

qenlo was alpha when this started, and this project ran into three of its edges. two are design choices, one was a bug.

- records hold only an id, a `user_id`, a timestamp and a vector. there's no payload, so the text and provenance live in sqlite next to the collection and the ids line up.
- deleted ids can never be reused. sqlite's `AUTOINCREMENT` has the same rule, so the two agree for free.
- every write is its own WAL file, and `open` replays them. in alpha.10, `flush()` was supposed to fold them into a snapshot but returned early after every commit, so the WAL only ever grew. building this is how i found it, and [alpha.11](https://github.com/a3ro-dev/qenlo/releases/tag/sdk-v0.1.0-alpha.11) fixes it. qenlo-memory calls `flush()` at startup and every 256 writes. it still rebuilds the collection from sqlite if the two ever disagree, for example after a crash between the two commits.
- an agent's memory is mostly "write one thing, then search": `remember`, then `recall` a moment later. up to alpha.11, every write threw away qenlo's search matrix, so the next search copied the whole collection first. [beta.1](https://github.com/a3ro-dev/qenlo/releases/tag/sdk-v0.1.0-beta.1) keeps every vector once in the buffer search reads, which made add-then-search 13x faster at 2,000 rows and cut memory per row by 40%.

## limits

- it's local and single-user. the daemon only listens on 127.0.0.1 and wants a token from your home directory, but any process running as you can read your memories.
- the antigravity app and the antigravity ide send the same client name. `agy` is told apart by its parent process. the other two both show up as `antigravity`.
- memories written from a shell whose harness sets none of the known variables show up as `by cli` unless the agent passes `--agent`.
- secret redaction is a regex for common key formats. it's a seatbelt, not a guarantee.
- there's no consolidation, reranker or llm in the loop. updates are linked by the agent. the store flags likely contradictions with a slot check, but it can't tell a contradiction stated in other words, and it never resolves one by itself.
- `check` flags. it doesn't enforce. nothing blocks an agent from acting against a stored decision unless you wire `check` into CI or a hook yourself.
- a possibly-stale label names only the newest note that disagrees. if a third note contradicts it, the label moves to that one; the earlier disagreement is still a live memory but no longer pointed at.
- the conflict check misses softening: "always" quietly becoming "usually" is not flagged.
- the 100-agent numbers come from one laptop (RTX 4050, ollama embeddings) and haven't been reproduced elsewhere. `research/src/load.py` reruns them.
- the 0.5 features don't change recall ranking, so the 0.4 benchmark numbers stand as they are. multi-session (48.9%) and temporal (62.4%) answers are still the weak spots. they're a readout problem, see `research/findings.md`.

## run it as a server

for agents that can't run anything on your machine (claude.ai, ChatGPT, a phone app, CI) or a team that wants one memory, `qenlo-memory-server` serves the same store and tools over HTTPS: API keys, a separate store per person, and a small CPU embedding model baked into the docker image, so it needs no ollama or GPU. it fits a 512 MB machine, about $4 a month on fly.io, or it can embed through OpenAI, Voyage, Jina, Mistral, Cohere or Gemini with one setting. `qenlo-memory export | qenlo-memory import - --to <url>` moves what you have into it. [docs/deploy.md](docs/deploy.md) has the plan, the hosting options and how to connect each client.

## the site

`site/` is the launch site, a Vite + Solid page whose dithered art (the 3D memory sphere, the charts, the consoles) is drawn live by [dither-ui](https://github.com/drvova/dither-ui) (MIT, by Sasha Fortel), copied into `site/src/dither-kit` with its license. `cd site && npm ci && npm run dev` runs it; pushing to main deploys it to GitHub Pages. the benchmark paper's built page, figures and pdf sit in `site/public/paper/`, and `python3 paper/build.py` regenerates the page and figures from `research/data/results.jsonl`.

## license

Apache-2.0, same as qenlo. made by Akshat Singh Kushwaha.
