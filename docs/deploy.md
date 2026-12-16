# running qenlo-memory as a remote MCP server

the normal install is local: one daemon on your machine, ollama doing the embeddings, agents talking to it through a stdio MCP server. that can't serve an agent that runs somewhere else: claude.ai, ChatGPT, a phone app, a CI job, or a teammate. `qenlo-memory-server` is the same store and the same memory tools behind an HTTPS endpoint.

## the plan in short

- **one container with one small disk.** the image bakes in an embedding model and runs it on the CPU, so there's no ollama, no GPU and no per-call bill. it needs about 270 MB of RAM, so the smallest paid machine on most hosts fits.
- **for one person,** a 512 MB fly.io machine with a 1 GB volume costs about $4 a month. a machine you already own costs nothing: `deploy/docker-compose.yml` with its caddy profile gives you HTTPS on your own domain.
- **auth is an API key** sent as `Authorization: Bearer <key>`. every client below can send one except ChatGPT, which gets an opt-in key-in-the-URL mode.
- **each key belongs to a tenant, and each tenant is its own store** on disk. one person needs one key; a team gives each person a key and nobody can read anyone else's memories.
- **embeddings default to bge-small-en-v1.5 in-process.** any OpenAI-compatible embeddings API is a setting away, for a bigger model or a machine without the RAM.

what it isn't yet: there's no OAuth sign-in, no per-key rate limit, and it runs as one replica. those are listed at the end.

## what i measured

on a 4-vCPU Xeon (2.3 GHz) with no GPU, the docker image, bge-small through onnx runtime:

| | |
|---|---|
| remember, one memory | about 20 ms |
| recall, top 2 | 8 to 10 ms |
| server memory | 230 to 270 MB |
| disk | about 3.6 KB a memory (3,000 memories took 10.8 MB), so 1 GB holds well over 200,000 |
| image | 720 MB unpacked |

the recall answers were right on a small hand check ("which port does staging db use" found the port fact first), and the LongMemEval-S numbers in the README were run with this same model.

## deploying it

all the options run the same `Dockerfile`. hosted volumes are usually mounted owned by root, so the container starts as root, hands `/data` to its own unprivileged user and drops to that user before the server starts. the image is linux/amd64 because qenlo ships no linux arm64 wheel yet; it still runs on arm hosts under emulation, just slower.

**any machine with docker**

```bash
cp deploy/.env.example deploy/.env          # put a key in QENLO_MEMORY_TOKEN: openssl rand -hex 32
docker compose -f deploy/docker-compose.yml up -d                    # http on 127.0.0.1:8080
docker compose -f deploy/docker-compose.yml --profile https up -d    # adds caddy: https on :443 for DOMAIN
```

point `DOMAIN` in `deploy/.env` at the machine first; caddy gets the certificate by itself.

**fly.io** (about $4 a month): the steps are at the top of `deploy/fly.toml`. it creates one machine in Mumbai (`bom`) with a 1 GB volume. it stops when idle, so the first call after a quiet spell waits a few seconds; set `min_machines_running = 1` to avoid that.

**render** ($7 a month plus about $0.25 for the disk): New > Blueprint, pick your fork, Blueprint Path `deploy/render.yaml`. render's free plan has no disk and sleeps, so it can't hold memories.

**railway** ($5 a month minimum on Hobby): new service from your fork; railway builds the `Dockerfile` at the repo root by itself and sets `PORT`. then, in the service: add a volume mounted at `/data`, add the variable `QENLO_MEMORY_TOKEN`, and set the health check path to `/health`. railway's `railway.toml` is deprecated and new services can't use it, so the repo ships no railway file.

**without docker**

```bash
uv tool install "qenlo-memory[server] @ git+https://github.com/a3ro-dev/qenlo-memory"
qenlo-memory-server fetch-model bge-small-en-v1.5 --to ~/qenlo-models
export QENLO_MEMORY_DATA=~/qenlo-server   # the key commands below read the same directory
QENLO_MEMORY_TOKEN=... QENLO_MEMORY_ONNX_DIR=~/qenlo-models/bge-small-en-v1.5 qenlo-memory-server run --port 8080
```

## where the embeddings come from

`QENLO_MEMORY_EMBEDDER` picks where they come from.

| setting | model | cost | notes |
|---|---|---|---|
| `onnx` (default) | bge-small-en-v1.5, 33M params, 384 dims, MIT | free | baked into the image, pinned to one commit and checked by sha256. the model behind the README's LongMemEval-S numbers |
| `onnx` with `QENLO_MEMORY_ONNX_MODEL=snowflake-arctic-embed-s` | the same weights the local install pulls through ollama, Apache-2.0 | free | build the image with `--build-arg MODEL=snowflake-arctic-embed-s` |
| `openai` | text-embedding-3-small, or anything behind an OpenAI-compatible `/v1/embeddings` (Together, DeepInfra, a self-hosted TEI or vLLM, ollama's `/v1`) | per token | `QENLO_MEMORY_EMBED_URL`, `QENLO_MEMORY_EMBED_MODEL`, `QENLO_MEMORY_EMBED_KEY` |
| `voyage`, `jina`, `mistral`, `cohere`, `gemini` | that provider's API, with its url and a default model filled in | per token | only the key needs setting; see the table below |
| `ollama` | whatever the local install uses | free | for a server that runs next to ollama |

a memory is a sentence or two, around 50 tokens, so APIs cost very little: at OpenAI's $0.02 per million tokens (text-embedding-3-small), 100,000 saves and searches come to about 10 cents. Voyage's voyage-4-lite is the same price with the first 200 million tokens free; Google's gemini-embedding-001 is $0.15 per million with a free tier. an API makes sense when RAM is tight (no model in memory) or you want a larger model; the built-in one is the default because it's free, private and needs no account.

the presets fill in what each API needs, so a key is the only setting. the model can still be changed with `QENLO_MEMORY_EMBED_MODEL`.

| preset | default model | key variable | shorter vectors (`QENLO_MEMORY_EMBED_DIM`) | tells the model query from document |
|---|---|---|---|---|
| `openai` | text-embedding-3-small | `OPENAI_API_KEY` | yes | no |
| `voyage` | voyage-4-lite | `VOYAGE_API_KEY` | yes | yes (`input_type`) |
| `jina` | jina-embeddings-v3 | `JINA_API_KEY` | yes | yes (`task`) |
| `mistral` | mistral-embed | `MISTRAL_API_KEY` | yes | no |
| `cohere` | embed-v4.0 | `COHERE_API_KEY` or `CO_API_KEY` | no | no (its compatibility API takes neither) |
| `gemini` | gemini-embedding-001 | `GEMINI_API_KEY` or `GOOGLE_API_KEY` | no | no |

`QENLO_MEMORY_EMBED_KEY` works for every preset and wins over the provider's own variable.

switching embedder later is safe: on the next start each store sees a different model name and re-embeds its memories from its own sqlite copy of the text.

## moving memories in

`qenlo-memory import` reads an export and adds what's in it. `--to` sends it to a deployed server instead of this machine, with the same key an agent uses; reruns are safe because exact duplicates are skipped.

```bash
export QENLO_MEMORY_KEY=...                                   # or pass --key
qenlo-memory export | qenlo-memory import - --to https://my-memory.fly.dev/mcp    # this machine's memories
qenlo-memory import mem0-export.json --to https://my-memory.fly.dev/mcp
qenlo-memory import chatgpt-memories.txt --to https://my-memory.fly.dev/mcp
```

what it reads:

- **json or json lines** (one file of either): items whose text is in `text` (qenlo-memory's own export), `memory` (mem0), `fact` (Zep), `content` or `value` (Letta's memory blocks). a list, or a dict holding the list under `results`, `memories`, `facts`, `edges`, `blocks`, `data` or `items`. the date comes from `created`, `created_at`, `valid_at` or `updated_at`. `kind`, `project` and `key` carry over when they're there; memories that a newer one replaced are left out.
- **markdown or plain text**: one memory per line or bullet; headings, tables and code blocks are skipped, and an indented line joins the bullet above it. paste a ChatGPT or Claude memory list copied from their settings into a file, or point it at your own notes.

Imported tentative and disputed notes stay tentative until you verify them. Conflicting values for the same key and project stop a batch. Read the current value with `lookup` and resolve it before retrying.

on a server the same thing is the `import_memories` tool, up to 500 memories a call.

## storage

everything lives under the data directory (`/data` in the image):

```
/data/keys.json                 api keys, stored as sha256 hashes
/data/tenants/<tenant>/         one normal qenlo-memory store per tenant: sqlite, the qenlo vectors, brain/profile.md
```

run **one** server per data directory. qenlo locks each collection to one process, so a second replica on the same volume can't open it. back up by copying the directory while the server is stopped; fly also snapshots volumes daily.

## people and keys

- `QENLO_MEMORY_TOKEN` is a key for the tenant `default`. that's all a single-user deploy needs.
- `qenlo-memory-server key add alice` prints a new key for tenant alice (it's shown once). `key list` shows each key's hash prefix and tenant, and `key revoke <prefix>` deletes it. a running server picks up changes without a restart. the commands work on the data directory in `QENLO_MEMORY_DATA` (`/data` in the image), or the one given as `--data` before the command. on fly: `fly ssh console -C "qenlo-memory-server key add alice"`; run as root like that, they keep the key file owned by the server's user.
- `--agent phone` on `key add` names the writer for clients that don't say who they are. otherwise memories are written under the client's own name from the MCP handshake (`claude-code`, `cursor`, ...), as they are locally.
- a remote server can't see your working directory, so a memory's project is whatever the agent passes.
- tenant names are lowercase letters, digits, `-` and `_`, so a key can never point outside `/data/tenants`.

## connecting clients

replace `memory.example.com` and `KEY` with yours. HTTPS on a public name is required by claude.ai and ChatGPT.

**Claude Code**

```bash
claude mcp add --transport http qenlo-memory https://memory.example.com/mcp --header "Authorization: Bearer KEY"
```

**claude.ai, Claude Desktop and the Claude mobile apps**: Settings > Connectors > Add custom connector, URL `https://memory.example.com/mcp`, with the key as its static bearer token in the connector's authentication settings. Anthropic's connector docs list static header credentials for custom connectors on every plan. on Team and Enterprise an owner adds the connector once and every member uses the same key, so they all share one memory: give that connector a key for a shared tenant (say `team`), never someone's personal key. separate memories per person there would need per-user sign-in, which this server doesn't have yet.

**Cursor** (`~/.cursor/mcp.json`)

```json
{"mcpServers": {"qenlo-memory": {"url": "https://memory.example.com/mcp", "headers": {"Authorization": "Bearer ${env:QENLO_MEMORY_KEY}"}}}}
```

**Codex** (`~/.codex/config.toml`, with the key in the `QENLO_MEMORY_KEY` environment variable)

```toml
[mcp_servers.qenlo-memory]
url = "https://memory.example.com/mcp"
bearer_token_env_var = "QENLO_MEMORY_KEY"
```

**Gemini CLI**

```bash
gemini mcp add --scope user --transport http --header "Authorization: Bearer KEY" qenlo-memory https://memory.example.com/mcp
```

**ChatGPT** (developer mode) can't send a custom header. set `QENLO_MEMORY_URL_KEYS=1` on the server and add the connector with no authentication at `https://memory.example.com/k/KEY/mcp`. the key is then part of the URL, so it can show up in proxy logs and browser history; give ChatGPT its own key so you can revoke it alone.

**anything else** (the Android app, a script): POST JSON-RPC to `/mcp` with the bearer header. the server is stateless, so a client can call `tools/call` without keeping a session.

## settings

| variable | default | |
|---|---|---|
| `QENLO_MEMORY_TOKEN` | | a key for tenant `default` |
| `QENLO_MEMORY_DATA` | `/data` | where tenants and keys live |
| `PORT`, `HOST` | `8080`, `0.0.0.0` | |
| `QENLO_MEMORY_EMBEDDER` | `onnx` | `onnx`, `ollama`, `openai`, `voyage`, `jina`, `mistral`, `cohere` or `gemini` |
| `QENLO_MEMORY_ONNX_MODEL` | `bge-small-en-v1.5` | or `snowflake-arctic-embed-s` |
| `QENLO_MEMORY_ONNX_DIR` | `/models/<model>` | |
| `QENLO_MEMORY_ONNX_THREADS` | all cores | |
| `QENLO_MEMORY_EMBED_URL` | the preset's | for the API presets |
| `QENLO_MEMORY_EMBED_MODEL` | the preset's | |
| `QENLO_MEMORY_EMBED_KEY` | the preset's key variable | |
| `QENLO_MEMORY_EMBED_DIM` | the model's own | asks the API for shorter vectors |
| `QENLO_MEMORY_QUERY_PREFIX`, `QENLO_MEMORY_DOC_PREFIX` | the model's own | text put before searches and saved memories |
| `QENLO_MEMORY_URL_KEYS` | off | `1` allows `/k/<key>/mcp` |
| `QENLO_MEMORY_ALLOWED_HOSTS` | off | comma-separated host names; turns on the MCP SDK's Host header check |
| `QENLO_MEMORY_MAX_OPEN` | `64` | stores kept open at once; idle ones are closed and reopened on use |

`GET /health` answers without a key, for the host's health check.

## monthly cost for one person

prices as listed on 13 dec 2026; light use, so egress is pennies.

| | machine | disk | total |
|---|---|---|---|
| a computer you already run | | | $0 |
| fly.io, shared-cpu-1x 512 MB | $3.69 | 1 GB, $0.15 | about $3.85, less when it stops while idle |
| railway Hobby | usage, about $2.50 for 256 MB | $0.15 a GB | the $5 minimum |
| render Starter 512 MB | $7 | 1 GB, $0.25 | about $7.25 |

with the built-in model, embeddings add nothing to these.

## not done yet

- **OAuth.** claude.ai, ChatGPT and Gemini all support MCP's OAuth sign-in. it's the next step if this is offered to people who shouldn't have to handle keys, and the only way to give each member of a Team or Enterprise claude.ai connector their own memory.
- **rate limits per key**, and a cap on memories per tenant.
- **more than one replica.** the store would need a shared database instead of a per-process lock.
- **a published image.** for now everyone builds from the Dockerfile; pushing one to a registry is a one-line CI job once there's somewhere to push it.
