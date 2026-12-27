#!/bin/sh
# Fills the read-only dependency cache volume used by the offline sandbox.
#
#   warm-cache.sh <cache-volume> <trusted-checkout-dir> [maven args...]
#
# WARNING: this RUNS THE BUILD AND THE TESTS of <trusted-checkout-dir> in a container WITH network access, so use it only for
# source you trust (your own default branch, not a pull request). It runs the tests once on purpose: Surefire downloads its
# test provider only when it forks tests, so "dependency:go-offline" alone leaves the cache incomplete.
# Dependencies introduced by a later PR are not in the cache; such runs fail as DEPENDENCIES_UNAVAILABLE (they never reach
# the internet). Re-run this script after the default branch changes its dependencies.
set -eu
VOLUME="$1"; SRC="$2"; shift 2
IMAGE="${REPOIMPACT_IMAGE:-repoimpact/runner:1.0.0}"
docker volume create "$VOLUME" >/dev/null
docker run --rm --pull never \
  --cap-drop ALL --cap-add CHOWN --cap-add DAC_OVERRIDE --cap-add FOWNER --security-opt no-new-privileges --memory 4g --pids-limit 512 \
  -v "$VOLUME":/m2-cache \
  -v "$SRC":/src:ro \
  --user 0:0 --entrypoint /bin/sh "$IMAGE" -c '
    set -e
    mkdir -p /work && cp -R /src/. /work/ && cd /work
    mvn -B -ntp -Dmaven.repo.local=/m2-cache '"$*"' test
    chown -R 10001:10001 /m2-cache
  '
echo "cache volume $VOLUME populated"
