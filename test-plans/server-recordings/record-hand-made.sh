#!/usr/bin/env bash
# Records the hand-made sets of this folder (README.md) once more: an empty Prometheus in a throwaway container, the
# samples of test-plans/scripts/server-recordings.py pushed to it, its answers written to this folder. Run it by hand
# after the samples, or a catalogue query of the types they cover, changed; the tests read the files and need no Docker.
#   ./test-plans/server-recordings/record-hand-made.sh [port]
# PROMETHEUS_IMAGE picks another image than the one the files were made with.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$HERE/../../scripts/lib/common.sh"
require_python
PORT="${1:-48190}"
IMAGE="${PROMETHEUS_IMAGE:-prom/prometheus:v3.12.0}"
NAME="wir-server-recordings-$$"
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
# No scrape: a sample of today would make the hand-made ones, all of 2023, too old to take.
MSYS_NO_PATHCONV=1 docker run --rm -d --name "$NAME" --memory 512m -p "127.0.0.1:$PORT:9090" --tmpfs /prometheus:mode=1777 --entrypoint sh \
    "$IMAGE" -c 'echo "global: {}" > /tmp/empty.yml && exec prometheus --config.file=/tmp/empty.yml --storage.tsdb.path=/prometheus --web.enable-remote-write-receiver' >/dev/null
for _ in $(seq 1 60); do
    if curl -fs "http://127.0.0.1:$PORT/-/ready" >/dev/null 2>&1; then break; fi
    sleep 0.5
done
"$PYTHON" "$HERE/../scripts/server-recordings.py" hand-made "$HERE" --url "http://127.0.0.1:$PORT/api/v1"
