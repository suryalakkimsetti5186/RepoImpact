#!/bin/sh
# Entry point of the RepoImpact test sandbox. Runs INSIDE the container, as the unprivileged user.
#
#   stdin   a zip of the source tree (exactly the analysed commit; no .git)
#   args    Maven arguments chosen by RepoImpact (-pl, -Dtest=..., ...)
#   stdout  a zip: "exit-code" (Maven's exit status) and "reports/<n>-TEST-*.xml"
#   stderr  the build output (RepoImpact keeps only its tail)
#
# Everything the build prints goes to stderr so that stdout carries only the result zip.
# This script never uses the project's own mvnw/gradlew wrappers (they download and run code).
set -u

MODE="${REPOIMPACT_MODE:-offline}"
OUT=/tmp/out
mkdir -p "$OUT/reports" /work

cat > /tmp/tree.zip
if ! unzip -q -o /tmp/tree.zip -d /work 1>&2; then
  echo "97" > "$OUT/exit-code"
  echo "could not unpack the source tree" 1>&2
  cd "$OUT" && zip -q -r - . 
  exit 0
fi
rm -f /tmp/tree.zip
cd /work || exit 98
export MAVEN_OPTS="${MAVEN_OPTS:-} -Djansi.tmpdir=/work"

LOCAL=/home/runner/.m2/repository
mkdir -p "$LOCAL"
if [ "$MODE" = "mirror" ]; then
  # only the internal mirror is reachable: all repositories are redirected to it
  SETTINGS=/tmp/settings.xml
  cat > "$SETTINGS" <<EOF
<settings>
  <mirrors>
    <mirror>
      <id>repoimpact-mirror</id>
      <mirrorOf>*</mirrorOf>
      <url>${REPOIMPACT_MIRROR_URL}</url>
    </mirror>
  </mirrors>
</settings>
EOF
  mvn -B -ntp -s "$SETTINGS" -Dmaven.repo.local="$LOCAL" -Djava.awt.headless=true "$@" 1>&2
else
  # no network at all: dependencies must come from the read-only cache volume
  mvn -B -ntp -o -Dmaven.repo.local="$LOCAL" -Dmaven.repo.local.tail=/m2-cache \
      -Djava.awt.headless=true "$@" 1>&2
fi
code=$?
echo "$code" > "$OUT/exit-code"

# collect surefire reports (bounded: at most 2000 files, each below 5 MB)
i=0
find /work -path '*/target/surefire-reports/TEST-*.xml' -type f -size -5000k 2>/dev/null | head -n 2000 | while IFS= read -r f; do
  i=$((i + 1))
  cp "$f" "$OUT/reports/$i-$(basename "$f")"
done

cd "$OUT" && zip -q -r - .
exit 0
