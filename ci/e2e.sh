#!/bin/bash
# Emulator check of the app's own timers (runs in GitHub Actions on an API 36 emulator; see .github/workflows/build.yml).
# Starts a timer from a real recipe page through the page's RecipesApp bridge (WebView DevTools; debug builds only),
# then checks: the countdown is on a normal-importance silent channel, it is shown as an Android 16 Live Update
# (status-bar chip, top of the lock screen), and it appears on the lock screen with silent notifications hidden there.
# Usage: bash ci/e2e.sh APP-DEBUG.apk OUTDIR. Screenshots and dumps land in OUTDIR.
set -uo pipefail
APK=$1; OUT=$2; PKG=com.arizerner.recipes; mkdir -p "$OUT"
FAILS=0
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; FAILS=$((FAILS+1)); return 1; fi; }
notes() { adb shell dumpsys notification --noredact > "$OUT/notifications-$1.txt"; }

adb install -r "$APK" >/dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell settings put secure lock_screen_show_silent_notifications 0
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -W -a android.intent.action.VIEW -d https://recipes.arizerner.com/egg-drop-soup -n $PKG/.MainActivity >/dev/null
sleep 8

# Drive the page through the WebView's DevTools socket.
pip install -q websocket-client >/dev/null 2>&1
SOCK=$(adb shell cat /proc/net/unix | grep -oE 'webview_devtools_remote_[0-9]+' | head -1)
check "the WebView's DevTools socket is up" '[ -n "$SOCK" ]' || { shot no-devtools; exit 1; }
adb forward tcp:9222 localabstract:$SOCK >/dev/null
js() { python3 - "$1" <<'EOF'
import json, sys, urllib.request, websocket
for _ in range(20):
    pages = [p for p in json.load(urllib.request.urlopen("http://127.0.0.1:9222/json")) if p.get("type") == "page"]
    if pages: break
    import time; time.sleep(1)
ws = websocket.create_connection(pages[0]["webSocketDebuggerUrl"], suppress_origin=True)
ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": sys.argv[1], "returnByValue": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 1: print(json.dumps(m.get("result", {}).get("result", {}).get("value"))); break
EOF
}
for _ in $(seq 15); do [ "$(js 'location.host')" = '"recipes.arizerner.com"' ] && break; sleep 2; done
check "the recipe page is open" '[ "$(js "location.host")" = "\"recipes.arizerner.com\"" ]'
check "the page's bridge starts a timer" '[ "$(js "RecipesApp.setTimer(600, \"Simmer · Egg drop soup, step 3\")")" = true ]'
sleep 3; notes running
adb shell input keyevent KEYCODE_HOME; sleep 2; shot running-home   # status bar over the home screen: the chip

check "its channel is normal importance and makes no sound" \
  'grep -qE "mId=.running-timers.*mImportance=3.*mSound=null" "$OUT/notifications-running.txt"'
check "the countdown is posted on that channel" 'grep -A40 "pkg=$PKG" "$OUT/notifications-running.txt" | grep -q "channel=running-timers"'
promoted() {   # flags print as names on API 36 (…|PROMOTED_ONGOING|…), as hex on some builds (0x40000)
  local f; grep -A40 "pkg=$PKG" "$OUT/notifications-$1.txt" | grep -qE "flags=[^ ]*PROMOTED_ONGOING" && return 0
  for f in $(grep -A40 "pkg=$PKG" "$OUT/notifications-$1.txt" | grep -oE "flags=0x[0-9a-fA-F]+" | cut -d= -f2); do (( f & 0x40000 )) && return 0; done; return 1; }
check "Android 16 shows it as a Live Update (FLAG_PROMOTED_ONGOING: chip and top of the lock screen)" 'promoted running'
check "the timer bar on the page lists it" '[ "$(js "JSON.parse(RecipesApp.timers()).length")" = 1 ]'

echo "== on the lock screen, with silent notifications hidden there"
LK=$(adb shell locksettings get-disabled | tr -d '\r'); adb shell locksettings set-disabled false
adb shell input keyevent KEYCODE_SLEEP; sleep 2; adb shell input keyevent KEYCODE_WAKEUP; sleep 3
check "the lock screen is up" 'adb shell dumpsys window | grep -qiE "(KeyguardShowing|mShowingLockscreen|isKeyguardShowing)[=:] ?true"'
shot running-lockscreen
adb shell uiautomator dump /sdcard/lock.xml >/dev/null; adb pull /sdcard/lock.xml "$OUT/lockscreen.xml" >/dev/null
# The app shows over the lock screen while cooking (showWhenLocked), so it went home first; the match must be SystemUI's.
check "the lock screen shows the timer" 'grep -oE "<node [^>]*text=\"Simmer\"[^>]*>" "$OUT/lockscreen.xml" | grep -q "package=\"com.android.systemui\""'
adb shell locksettings set-disabled "${LK:-true}"; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 2

echo "== paused"
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 2
ID=$(js 'JSON.parse(RecipesApp.timers())[0].id' | tr -d '"')
js "RecipesApp.timerAction(\"$ID\", \"pause\")" >/dev/null; sleep 3; notes paused; shot paused
check "a paused timer is still a Live Update" 'promoted paused'
js "RecipesApp.timerAction(\"$ID\", \"cancel\")" >/dev/null; sleep 2
check "cancel removes its notification" '! adb shell dumpsys notification --noredact | grep -A40 "pkg=$PKG" | grep -q "channel=running-timers"'

echo "== ringing makes a sound"
APPUID=$(adb shell cmd package list packages -U $PKG | grep -oE "uid:[0-9]+" | head -1 | cut -d: -f2)
ringing() { adb shell dumpsys audio | grep "u/pid:$APPUID/" | grep "state:started" | grep -q "USAGE_ALARM"; }
ring_test() {   # $1: what's being tested; starts a 2 s timer, checks the alarm player is playing, stops it
  check "the bridge starts a 2-second timer ($2)" '[ "$(js "RecipesApp.setTimer(2, \"Bake · Test, step 1\")")" = true ]'
  AUD="$OUT/audio-$2.txt"
  for _ in $(seq 20); do sleep 1; adb shell dumpsys audio > "$AUD"; grep "u/pid:$APPUID/" "$AUD" | grep "state:started" | grep -q USAGE_ALARM && break; done
  check "$1" 'grep "u/pid:$APPUID/" "$AUD" | grep "state:started" | grep -q "USAGE_ALARM"'
  ID=$(js 'JSON.parse(RecipesApp.timers())[0].id' | tr -d '"'); js "RecipesApp.timerAction(\"$ID\", \"stop\")" >/dev/null; sleep 2
  check "stop silences it" '! ringing'
}
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 2
ring_test "a finished timer plays the alarm sound" default
OLD_ALERT=$(adb shell settings get system alarm_alert | tr -d '\r')
adb shell settings put system alarm_alert content://media/external/audio/media/999999   # an alarm tone the app can't open
ring_test "an unreadable alarm tone still rings (falls back)" broken
adb shell settings put system alarm_alert "$OLD_ALERT"

adb shell settings put secure lock_screen_show_silent_notifications 1
echo "$FAILS failed"; exit $FAILS
