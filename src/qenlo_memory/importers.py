"""read memories exported from other tools into the items Store.remember_many takes.

one reader for every source, because the exports differ mostly in what they call the text:
  json or json lines whose items carry the text as text (ours), memory (mem0), fact (zep), content, or value
  (letta's memory blocks), either as a list or wrapped in a dict under results, memories, facts, edges, blocks,
  data or items. created comes from created, created_at, valid_at or updated_at, as epoch seconds or ms or an
  iso date.
  anything else is read as markdown or plain text: one memory per line or bullet, headings and code skipped. that
  covers a ChatGPT or Claude memory list copied from settings, and notes kept in a markdown file.
"""

from __future__ import annotations

import json
import math
import re
from datetime import datetime, timezone
from urllib.parse import urlsplit

TEXT = ("text", "memory", "fact", "content", "value")
WHEN = ("created", "created_at", "valid_at", "updated_at")
WRAPPERS = ("results", "memories", "facts", "edges", "blocks", "data", "items")
KINDS = ("episodic", "semantic", "procedural", "long_term")
BULLET = re.compile(r"^\s*(?:[-*+•]|\d+[.)])\s+(?:\[[ xX]\]\s+)?")


def read(raw: str) -> list[dict]:
    """every memory in an export, json or text, ready for remember_many. raises ValueError on a broken json file."""
    first = next((line for line in raw.splitlines() if line.strip()), "")
    if first.lstrip()[:1] in ("[", "{"):
        try:
            return normalize(_json(raw))
        except ValueError:
            try:
                json.loads(first)
            except ValueError:  # not json at all, a markdown note that starts with a [link] say, unless it opens like json
                if first.strip() not in ("[", "{"):
                    return normalize(_text(raw))
            raise  # broken json: say where, rather than import it line by line as text
    return normalize(_text(raw))


def normalize(items: list) -> list[dict]:
    """keep what remember_many understands, drop rows with no text and rows a newer memory replaced."""
    out = []
    for it in items:
        if isinstance(it, str):
            it = {"text": it}
        if not isinstance(it, dict) or it.get("superseded_by"):  # history doesn't survive an import, only what's true now
            continue
        text = next((str(it[f]).strip() for f in TEXT if isinstance(it.get(f), (str, int, float)) and str(it[f]).strip()), "")
        if not text:
            continue
        row = {"text": text, "kind": it.get("kind") if it.get("kind") in KINDS else "semantic"}
        if it.get("tentative") or it.get("contested_by"):
            row["tentative"] = True  # source ids cannot safely identify a disagreement in the new store
        for field in ("agent", "project", "key"):
            if isinstance(it.get(field), str) and it[field]:
                row[field] = it[field]
        when = next((ms for f in WHEN if (ms := _ms(it.get(f)))), 0)
        if when:
            row["created"] = when
        out.append(row)
    return out


def send(url: str, key: str, items: list[dict], batch: int = 200) -> dict:
    """add items to a deployed qenlo-memory-server through its import_memories tool, with the key an agent uses.
    a batch that fails stops the import; running it again is safe, because duplicates are skipped."""
    import asyncio

    import httpx2 as httpx  # the http client the MCP SDK uses
    from mcp.client.client import Client
    from mcp.client.streamable_http import streamable_http_client

    if urlsplit(url).path in ("", "/"):
        url = url.rstrip("/") + "/mcp"

    async def refused(response):
        if response.status_code in (401, 403):  # otherwise the MCP client only says the server returned an error
            raise RuntimeError("the server refused the key")

    async def go() -> dict:
        total = {"added": 0, "skipped": 0}
        headers = {"Authorization": f"Bearer {key}"} if key else {}
        async with httpx.AsyncClient(headers=headers, timeout=600, event_hooks={"response": [refused]}) as http:
            async with Client(streamable_http_client(url, http_client=http)) as c:
                for at in range(0, len(items), batch):
                    r = await c.call_tool("import_memories", {"items": items[at:at + batch]})
                    text = "".join(getattr(x, "text", "") for x in r.content)
                    if r.is_error or not text.startswith("{"):
                        raise RuntimeError(f"{text or 'the server refused the batch'} (after {total['added']} added)")
                    for k, v in json.loads(text).items():
                        total[k] += v
        return total

    return asyncio.run(go())


def _json(raw: str) -> list:
    try:
        doc = json.loads(raw)
    except ValueError:
        doc = []
        for n, line in enumerate(raw.splitlines(), 1):  # json lines
            if line.strip():
                try:
                    doc.append(json.loads(line))
                except ValueError:
                    raise ValueError(f"line {n} isn't json") from None
    if isinstance(doc, dict):
        doc = next((doc[w] for w in WRAPPERS if isinstance(doc.get(w), list)), [doc])
    return doc if isinstance(doc, list) else [doc]


def _text(raw: str) -> list[str]:
    out, fenced = [], False
    for line in raw.splitlines():
        if line.lstrip().startswith(("```", "~~~")):
            fenced = not fenced
            continue
        stripped = line.strip()
        if fenced or not stripped or stripped.startswith(("#", "---", "===", "|")):
            continue
        if out and line[:1].isspace() and not BULLET.match(line):  # an indented line carries on the bullet above it
            out[-1] += " " + stripped
            continue
        out.append(BULLET.sub("", line).strip())
    return [t for t in out if t]


def _ms(value) -> int:
    """epoch ms from epoch seconds, epoch ms or an iso date. 0 when it is none of those."""
    if isinstance(value, bool):
        return 0
    if isinstance(value, (int, float)) and math.isfinite(value) and value > 0:
        return int(value * 1000 if value < 1e11 else value)
    if isinstance(value, str) and value:
        try:
            when = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except ValueError:
            return 0
        return int((when if when.tzinfo else when.replace(tzinfo=timezone.utc)).timestamp() * 1000)
    return 0
