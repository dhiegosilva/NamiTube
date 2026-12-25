#!/usr/bin/env bash
# CI smoke test on a running emulator: install the APK, open a video link (cold start into the player), go back to the main
# screen, switch to music mode, and fail if NamiTube crashed, froze (ANR) or the main screen did not show up.
# Network trouble (YouTube's bot check on CI machines) is fine here: only crashes count.
set -u
apk=$1
pkg=io.github.dhiegosilva.yourtube
fail() { echo "::error::$*"; adb logcat -d > smoke-logcat.txt; exit 1; }

adb wait-for-device
adb install -r "$apk" || fail "install failed"
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS 2>/dev/null   # Android 13+ asks on first start
adb logcat -c

# "Me at the zoo", the first YouTube video: short and always there
adb shell am start -W -a android.intent.action.VIEW -d "https://youtu.be/jNQXAC9IVRw" "$pkg"
sleep 25
adb shell input keyevent KEYCODE_BACK
sleep 3
adb shell am start -W -n "$pkg/.ui.MainActivity"
sleep 10

# the main screen: bottom tabs and the mode switch (English on the emulator); uiautomator needs a quiet screen, so retry
seen=""
for i in 1 2 3 4 5; do
  adb shell rm -f /sdcard/ui.xml
  if adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1; then seen=yes; break; fi
  sleep 3
done
if [ -n "$seen" ]; then
  # the mode switch shows icons only on a phone: its names are content descriptions there
  for t in Home Subscriptions Video Music; do grep -qE "(text|content-desc)=\"$t\"" ui.xml || fail "main screen: \"$t\" not shown"; done
  # music mode
  python3 - <<'PY' > tap.txt
import re
x = open("ui.xml", encoding="utf-8").read()
m = re.search(r'(?:text|content-desc)="Music"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
print("" if not m else f"{(int(m[1]) + int(m[3])) // 2} {(int(m[2]) + int(m[4])) // 2}")
PY
  [ -s tap.txt ] && adb shell input tap $(cat tap.txt) && sleep 8
else
  echo "::warning::uiautomator never got a quiet screen; only checking for crashes"
fi

adb logcat -d > smoke-logcat.txt
grep -A2 "FATAL EXCEPTION" smoke-logcat.txt | grep -q "Process: $pkg" && fail "NamiTube crashed (see smoke-logcat artifact)"
grep -q "ANR in $pkg" smoke-logcat.txt && fail "NamiTube froze (ANR)"
adb shell pidof "$pkg" >/dev/null || fail "NamiTube is not running any more"
echo "smoke test passed"
