#!/usr/bin/env bash
# Compare NamiTube with Morphe YouTube / YouTube Music on a connected phone: cold start time and memory.
#   tools/compare-ram.sh -s <serial> cold   launch each app from scratch (force-stop first), wait, measure: takes over the screen ~1.5 min
#   tools/compare-ram.sh -s <serial> now    only measure whatever is running right now (play something in each app first)
# Memory = PSS from dumpsys meminfo (RAM the app is responsible for, shared pages split fairly) plus RSS and the main parts.
set -euo pipefail
SERIAL=${ANDROID_SERIAL:-}; MODE=now
while [ $# -gt 0 ]; do case "$1" in -s) SERIAL=$2; shift;; cold|now) MODE=$1;; esac; shift; done
A=(adb); [ -n "$SERIAL" ] && A=(adb -s "$SERIAL")
APPS=(io.github.dhiegosilva.yourtube app.morphe.android.youtube app.morphe.android.apps.youtube.music)
NAMES=(NamiTube "Morphe YouTube" "Morphe YT Music")

mem() {   # pkg -> "pss rss java native graphics" in MB, or "-" when not running
  local out; out=$("${A[@]}" shell dumpsys meminfo "$1" 2>/dev/null || true)
  if ! grep -q "TOTAL PSS" <<<"$out"; then echo "-"; return; fi
  awk '
    /TOTAL PSS:/ { for (i=1;i<=NF;i++) { if ($i=="PSS:") pss=$(i+1); if ($i=="RSS:") rss=$(i+1) } }
    /^ *Java Heap:/ { java=$3 } /^ *Native Heap:/ { nat=$3 } /^ *Graphics:/ { gfx=$2 }
    END { printf "%d %d %d %d %d\n", pss/1024, rss/1024, java/1024, nat/1024, gfx/1024 }' <<<"$out"
}

printf "%-17s %8s %8s %8s %8s %8s %8s\n" App "start ms" "PSS MB" "RSS MB" "Java" "Native" "Graphics"
for i in "${!APPS[@]}"; do
  p=${APPS[$i]}; ms="-"
  "${A[@]}" shell pm path "$p" >/dev/null 2>&1 || { printf "%-17s not installed\n" "${NAMES[$i]}"; continue; }
  if [ "$MODE" = cold ]; then
    "${A[@]}" shell am force-stop "$p"; sleep 2
    act=$("${A[@]}" shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$p" | tail -1 | tr -d '\r')
    ms=$("${A[@]}" shell am start -W -n "$act" 2>/dev/null | awk '/TotalTime/ {print $2}' | tr -d '\r')
    sleep 20      # let the home feed load and settle
  fi
  printf "%-17s %8s " "${NAMES[$i]}" "${ms:--}"
  read -r pss rss java nat gfx _ <<<"$(mem "$p") x x x x x" || true
  if [ "$pss" = "-" ]; then echo "not running"; else printf "%8s %8s %8s %8s %8s\n" "$pss" "$rss" "$java" "$nat" "$gfx"; fi
done
if [ "$MODE" = cold ]; then "${A[@]}" shell input keyevent HOME; fi
