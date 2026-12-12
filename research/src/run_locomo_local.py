"""locomo_sessions.py and bench.py's LoCoMo suites with local CPU embeddings instead of ollama."""
import sys

import local_embed
import bench

bench.Cache = local_embed.LocalCache
import locomo_sessions  # noqa: E402

locomo_sessions.Cache = local_embed.LocalCache

if __name__ == "__main__":
    locomo_sessions.main()
