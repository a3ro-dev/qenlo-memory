#!/bin/sh
# the image starts as root only to make sure the data volume belongs to the qenlo user, then drops to it.
# hosts like fly.io, railway and render mount a fresh volume owned by root, which the server couldn't write to.
set -e
if [ "$(id -u)" = 0 ]; then
  mkdir -p "$QENLO_MEMORY_DATA"
  chown -R qenlo:qenlo "$QENLO_MEMORY_DATA"
  exec setpriv --reuid=qenlo --regid=qenlo --init-groups "$@"
fi
exec "$@"
