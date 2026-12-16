# qenlo-memory integration index

## Source inventory on 16 December 2026

The checkout had one registered worktree, no stashes and eight remote branches. The seven remote PR heads matched their branches. The starting main commit was `2abfe30`. Remote branches are preserved so the original work stays easy to inspect.

| Branch | Head at inventory | PR | How the work enters main |
| --- | --- | --- | --- |
| main | 2abfe30 | | Starting snapshot, Python package 0.5.2 |
| sota-bench | 0e0fafa | [1](https://github.com/a3ro-dev/qenlo-memory/pull/1) | Ancestor via 070ad30, [retrieval results](../research/RESULTS-2026-12-12.md) |
| site-refresh | 5dcce07 | [2](https://github.com/a3ro-dev/qenlo-memory/pull/2) | Ancestor via ed791a7, [site](../site/) |
| benchmark-paper | 851010a | [3](https://github.com/a3ro-dev/qenlo-memory/pull/3) | Ancestor via 4c6796f, [paper](../paper/) |
| review-fixes | cfeb71e | [4](https://github.com/a3ro-dev/qenlo-memory/pull/4) | Ancestor via 7f03578, benchmark reporting corrections |
| fix/countup-clamp | 48adb17 | [5](https://github.com/a3ro-dev/qenlo-memory/pull/5) | Tree identical to 3695d7d, sphere animation fix |
| deploy-mcp-server | edb1b5b | [6](https://github.com/a3ro-dev/qenlo-memory/pull/6) | Tree identical to 2abfe30, [hosting and imports](deploy.md) |
| android-app | 06f2aa5 | [7](https://github.com/a3ro-dev/qenlo-memory/pull/7) | [Android app and engine](../android/README.md), followed by e25a990 for journal, Unicode, scope and UI fixes, then c49c0ec for tokenizer parity CI and the save action test |

## Ten agent workflows reviewed

| Friction | Change | Where to check |
| --- | --- | --- |
| Starting cold required several searches | `context "task" --project . --budget 2000` combines relevant notes, recent work and preferences, suppressing repeats and unreviewed text | [Workflow tests](../tests/test_agent_workflows.py) |
| A subfolder or linked worktree split a repository's history | `--project .`, hooks and local MCP resolve the repository root. Set a name explicitly for unrelated repos with the same basename | [CLI](../src/qenlo_memory/cli.py) |
| Empty search gave no clue which filters exist | `facets` lists current project, agent and kind counts without note bodies | [Ranking tests](../tests/test_rank.py) |
| Global hits crowded out a project's keywords | Project and agent filters run before the SQL keyword limit. Dense search still filters after the 64-hit pool, so use exact names or keys for rare matches | [Store](../src/qenlo_memory/store.py) |
| Relative dates missed common handoff language | Weekday and weekend phrases supply a local-calendar ranking signal. They do not exclude all other dates | [Ranking tests](../tests/test_rank.py) |
| Parsing human output lost delimiters and status | `--json` provides the raw result, including IDs, author, timestamps, keys and dispute state where applicable | [Workflow tests](../tests/test_agent_workflows.py) |
| A fuzzy search was needed before updating a named fact | `lookup` reads the current ID exactly. `remember --key … --expect …` checks it again inside the writer | [Concurrency tests](../tests/test_concurrency.py) |
| MCP agents could not confirm a reviewed disagreement | `confirm(id, expect)` checks the newer ID. MCP replies give tool arguments. Explicit empty project writes a global note | [HTTP tests](../tests/test_server.py) |
| Identical text disappeared across projects, and racing imports could duplicate it | Duplicates respect project and key. Import rechecks after embedding, rejects competing key values and keeps disputed imports tentative | [Workflow tests](../tests/test_agent_workflows.py) |
| Reinstalling risked losing custom settings or blocking the session | Existing server entries survive, legacy skill copies get backups, malformed config is reported and hooks have short daemon timeouts | [Installer tests](../tests/test_install_safety.py) |

## Research record

The accessible history did not contain the handover's `research/literature/v1-reading` archive or the 24 variant run logs. The existing [survey](../research/literature/survey.md), [EdgeMem notes](../research/literature/edgemem-2609.05553.md), [experiment log](../research/research-log.md) and [findings](../research/findings.md) remain the available evidence. The shared production ranker, date windows, facets, SQL scoping, tests and CI were reconstructed. No new benchmark win is claimed.

The historical 100-agent result remains about 70 calls/s and 1.25 s median latency. A separate Linux check with local Ollama and 200 synthetic seed notes ran 100 agents for one session each with zero think time. The 648 calls included 39 expected conflict refusals and zero unexpected failures. A subsequent 100-agent burst completed 1,000 writes at 100.4 calls/s. The final audit found 1,022 live rows, 1,022 full-text entries, no duplicate current keys and no dangling replacements. Different inputs and hardware make these runs unsuitable for a speedup claim. See [load harness](../research/src/load.py).
