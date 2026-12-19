#!/bin/bash
# Clones the real repositories listed in datasets/manifest.json (pinned to a tag) into datasets/real/.
set -e
cd "$(dirname "$0")/datasets"
mkdir -p real
clone() { [ -d "real/$1" ] || git clone --depth 1 --branch "$3" "$2" "real/$1"; }
clone gson          https://github.com/google/gson            gson-parent-2.11.0
clone commons-cli   https://github.com/apache/commons-cli     rel/commons-cli-1.9.0
clone commons-codec https://github.com/apache/commons-codec   rel/commons-codec-1.17.1
echo "datasets ready in $(pwd)/real"
