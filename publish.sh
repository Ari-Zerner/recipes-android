#!/bin/bash
# Sign the latest successful CI build (or RUN) and publish it for the app's self-update: site/android/{Recipes.apk,latest.json},
# then deploy the site through ../deploy.sh, which refuses on a failing test. Installed apps pick it up next time they're opened and install it when Recipes goes to the background.
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = "--apk" ]; then   # publish.sh --apk UNSIGNED.apk NUMBER: built by ci/build.sh (sandbox) as versionCode NUMBER
  APK=$(./sign.sh --apk "$2" "$3" | grep '\.apk$' | tail -1); N=$3
else
R=${1:-$(gh run list -R Ari-Zerner/recipes-android -L 1 --status success --json databaseId -q '.[0].databaseId')}
APK=$(./sign.sh "$R" | grep '\.apk$' | tail -1)
N=$(gh run view "$R" -R Ari-Zerner/recipes-android --json number -q .number)
fi
LIVE=$(curl -fsS https://recipes.arizerner.com/android/latest.json 2>/dev/null | python3 -c "import sys,json;print(json.load(sys.stdin)['versionCode'])" 2>/dev/null || echo 0)
if [ "$N" -le "$LIVE" ]; then echo "refusing: versionCode $N is not higher than the live $LIVE" >&2; exit 1; fi
../deploy.sh --check   # the site's tests gate this deploy too; nothing in site/android changes if they fail
D=../site/android; mkdir -p "$D"
cp "$APK" "$D/Recipes.apk"
printf '{"versionCode": %s, "versionName": "0.1.%s", "url": "https://recipes.arizerner.com/android/Recipes.apk"}\n' "$N" "$N" > "$D/latest.json"
../deploy.sh >/dev/null   # build, tests (skipped if this exact site already passed), deploy
for i in 1 2 3 4 5 6; do curl -fsS https://recipes.arizerner.com/android/Recipes.apk 2>/dev/null | cmp -s - "$APK" && break; sleep 5; done   # the CDN can lag a few seconds
curl -fsS https://recipes.arizerner.com/android/Recipes.apk | cmp - "$APK"
# Also list it in the Keel app store (download.arizerner.com via ops's app-download; keel-chat FYI 2026-12-12). The app's own self-updater keeps using recipes.arizerner.com.
T=$(mktemp -d); cp "$APK" "$T/Recipes-0.1.$N.apk"
printf '{"versionCode": %s, "versionName": "0.1.%s", "url": "https://download.arizerner.com/recipes/android/Recipes-0.1.%s.apk"}\n' "$N" "$N" "$N" > "$T/latest.json"
app-download publish recipes --apk "$T/Recipes-0.1.$N.apk" --latest "$T/latest.json" --from recipes
rm -rf "$T"
echo "published 0.1.$N ($APK)"
