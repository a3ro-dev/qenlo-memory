"""LongMemEval-S retrieval (lme_retrieval.py) with local CPU embeddings instead of ollama.
usage: MODELS_DIR=... EMB_MODEL=all-minilm-l6-v2 python run_lme_local.py <ranker> [...] [--limit N]
needs onnxruntime, tokenizers, numpy, and the qenlo python sdk on PYTHONPATH."""
import local_embed
import bench
import lme_retrieval

bench.Cache = local_embed.LocalCache
lme_retrieval.Cache = local_embed.LocalCache

if __name__ == "__main__":
    lme_retrieval.main()
