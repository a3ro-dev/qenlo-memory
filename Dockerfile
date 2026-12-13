# check=skip=FromPlatformFlagConstDisallowed
# qenlo-memory as a remote MCP server: streamable HTTP on $PORT/mcp, data on the /data volume.
# the embedding model is baked in, so the container needs no GPU, no ollama and no network to embed.
#
#   docker build -t qenlo-memory-server .
#   docker run -p 8080:8080 -v qenlo-data:/data -e QENLO_MEMORY_TOKEN=$(openssl rand -hex 32) qenlo-memory-server
#
# docs/deploy.md has every setting and how to connect each client.
# qenlo ships linux wheels for x86_64 only, so the image is amd64 (it runs under emulation on arm64 hosts).
FROM --platform=linux/amd64 python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1

WORKDIR /app
COPY pyproject.toml README.md LICENSE ./
COPY skills/qenlo-memory/SKILL.md skills/qenlo-memory/SKILL.md
COPY src src
RUN pip install ".[server]"

# bge-small-en-v1.5 (33M parameters, 384 dimensions, MIT), pinned to one commit and checked by sha256.
# --build-arg MODEL=snowflake-arctic-embed-s gives the model the local install uses by default.
ARG MODEL=bge-small-en-v1.5
RUN qenlo-memory-server fetch-model "$MODEL" --to /models

# the server runs as the unprivileged qenlo user. the entrypoint starts as root just long enough to hand the
# /data volume to that user (hosted volumes are mounted root-owned), then drops to it.
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin qenlo && mkdir /data && chown qenlo /data
COPY --chmod=755 deploy/entrypoint.sh /usr/local/bin/entrypoint.sh
ENV QENLO_MEMORY_DATA=/data QENLO_MEMORY_ONNX_MODEL=$MODEL HOST=0.0.0.0 PORT=8080
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s \
  CMD python -c "import os, urllib.request; urllib.request.urlopen(f'http://127.0.0.1:{os.environ[\"PORT\"]}/health', timeout=4)"
ENTRYPOINT ["entrypoint.sh"]
CMD ["qenlo-memory-server", "run"]
