#!/usr/bin/env bash
# Acceptance only, never merged. accept/run.sh <en|zh> <script> [args]: the servers, then one script on the running emulator.
set -uo pipefail
SPEAK="$1"; SCRIPT="$2"; shift 2
ROOT="$(cd "$(dirname "$0")/.." && pwd)"; cd "$ROOT"
WORK="$RUNNER_TEMP/accept-work"; OUT="$ROOT/accept-out"; mkdir -p "$WORK" "$OUT"
accept/servers.sh "$ROOT/server" "$WORK" "$SPEAK" || exit 1
if [ "$SPEAK" = zh ]; then adb root; adb wait-for-device; adb shell "setprop persist.sys.locale zh-CN; setprop ctl.restart zygote"; for _ in $(seq 1 90); do adb shell pm path android >/dev/null 2>&1 && break; sleep 2; done; sleep 15; fi
export PYTHONPATH="$ROOT/accept"
timeout 2400 python3 -u "accept/$SCRIPT" "$OUT" "$WORK" "$SPEAK" "$@"; code=$?
cp "$WORK/org/requests.jsonl" "$OUT/" 2>/dev/null; tail -60 "$WORK/personal/server.log" > "$OUT/personal-server.log"; tail -60 "$WORK/org/server.log" > "$OUT/org-server.log"
adb logcat -d -t 400 '*:E' > "$OUT/logcat-errors.txt" 2>/dev/null
kill $(cat "$WORK"/*/pid "$WORK/org/stand-in.pid") 2>/dev/null
sed -i -E 's/\b[0-9]{1,3}(\.[0-9]{1,3}){3}\b/<address>/g' "$OUT"/*.log "$OUT"/*.jsonl "$OUT"/*.txt 2>/dev/null
exit $code
