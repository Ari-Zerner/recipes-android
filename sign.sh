#!/bin/bash
# Fetch the latest (or given) unsigned CI build of recipes-android, align and sign the APK on the box with the Recipes key
# (which never leaves /root/.config/recipes-android), verify, and print the signed APK's path. Usage: sign.sh [RUN_ID]
set -euo pipefail
R=${1:-$(gh run list -R Ari-Zerner/recipes-android -L 1 --status success --json databaseId -q '.[0].databaseId')}
OUT=/root/.cache/recipes-android/$R; rm -rf "$OUT"; mkdir -p -m 700 "$OUT"
gh run download "$R" -R Ari-Zerner/recipes-android -n recipes-unsigned -D "$OUT/in" >/dev/null
zipalign -f -p 4 "$(find "$OUT/in" -name '*.apk' | head -1)" "$OUT/aligned.apk"
set -a; . /root/.config/recipes-android/keystore.env; set +a
apksigner sign --ks /root/.config/recipes-android/recipes.keystore --ks-key-alias recipes --ks-pass env:KEYSTORE_PASS \
  --key-pass env:KEYSTORE_PASS --out "$OUT/Recipes-$R.apk" "$OUT/aligned.apk"
unset KEYSTORE_PASS
apksigner verify "$OUT/Recipes-$R.apk"
echo "$OUT/Recipes-$R.apk"
