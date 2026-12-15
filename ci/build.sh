#!/bin/bash
# Build the unsigned release APK on a free Vercel sandbox (bigbox, no ask needed) from the committed HEAD, as versionCode N
# (default: live + 1). Prints the unsigned APK's path; then: ./publish.sh --apk APK N.
set -euo pipefail
cd "$(dirname "$0")/.."
LIVE=$(curl -fsS https://recipes.arizerner.com/android/latest.json | python3 -c "import sys,json;print(json.load(sys.stdin)['versionCode'])")
N=${1:-$((LIVE + 1))}
W=$(mktemp -d /root/.cache/recipes-android-build.XXXX); mkdir -p "$W/src/recipes-android" "$W/out"
git archive HEAD | tar -x -C "$W/src/recipes-android"
cp ci/sandbox-build.sh "$W/src/"
bigbox run --from recipes --on vercel --vcpus 4 --up "$W/src:/vercel/work" --down "/vercel/work/out:$W/out" \
  -- "VERSION_CODE=$N bash /vercel/work/sandbox-build.sh" >&2
A=$(find "$W/out" -name recipes-unsigned.apk | head -1); [ -n "$A" ] || { echo "no APK came back" >&2; exit 1; }
echo "$A $N"
