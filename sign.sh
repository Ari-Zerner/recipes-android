#!/bin/bash
# Fetch the latest (or given) unsigned CI build of recipes-android, align and sign the APK on the box with the Recipes key
# (which never leaves /root/.config/recipes-android), verify, and print the signed APK's path. Usage: sign.sh [RUN_ID]
set -euo pipefail
# Or: sign.sh --apk UNSIGNED.apk NUMBER, for a build made elsewhere (ci/build.sh, when Actions won't run).
if [ "${1:-}" = "--apk" ]; then
  R=local-$3; OUT=/root/.cache/recipes-android/$R; rm -rf "$OUT"; mkdir -p -m 700 "$OUT/in"; cp "$2" "$OUT/in/recipes-unsigned.apk"
else
R=${1:-$(gh run list -R Ari-Zerner/recipes-android -L 1 --status success --json databaseId -q '.[0].databaseId')}
OUT=/root/.cache/recipes-android/$R; rm -rf "$OUT"; mkdir -p -m 700 "$OUT"
gh run download "$R" -R Ari-Zerner/recipes-android -n recipes-unsigned -D "$OUT/in" >/dev/null
fi
zipalign -f -p 4 "$(find "$OUT/in" -name '*.apk' | head -1)" "$OUT/aligned.apk"
set -a; . /root/.config/recipes-android/keystore.env; set +a
apksigner sign --ks /root/.config/recipes-android/recipes.keystore --ks-key-alias recipes --ks-pass env:KEYSTORE_PASS \
  --key-pass env:KEYSTORE_PASS --out "$OUT/Recipes-$R.apk" "$OUT/aligned.apk"
unset KEYSTORE_PASS
apksigner verify "$OUT/Recipes-$R.apk"
echo "$OUT/Recipes-$R.apk"
# Also sign the Play bundle (AAB) with the same key, which Play uses as the upload key.
if AAB=$(find "$OUT/in" -name '*.aab' | head -1) && [ -n "$AAB" ]; then
  cp "$AAB" "$OUT/Recipes-$R.aab"
  set -a; . /root/.config/recipes-android/keystore.env; set +a
  jarsigner -keystore /root/.config/recipes-android/recipes.keystore -storepass:env KEYSTORE_PASS -keypass:env KEYSTORE_PASS \
    -sigalg SHA256withRSA -digestalg SHA-256 "$OUT/Recipes-$R.aab" recipes >/dev/null
  unset KEYSTORE_PASS
  jarsigner -verify "$OUT/Recipes-$R.aab" >/dev/null && echo "$OUT/Recipes-$R.aab"
fi
