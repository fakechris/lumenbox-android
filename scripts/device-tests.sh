#!/usr/bin/env bash
# Runs the device tests with the emulator speaking one language (INV-2764), the way CI does.
#
#   scripts/device-tests.sh <system locale> <language the app must show>
#   scripts/device-tests.sh en-US en        # the emulator as it booted
#   scripts/device-tests.sh zh-CN zh        # the system language set first, as root
#
# Before Android 13 the app follows the system's language, so the emulator's is set first when it
# is not the one asked for: as root (an AOSP image), and the framework starts again with it. The
# language is an argument of the run too: LanguageOnDeviceTest fails if the app did not show it.
set -euo pipefail

LOCALE="${1:?the system locale to set, e.g. zh-CN or en-US}"
LANGUAGE="${2:?the language the app must show, e.g. zh or en}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [[ -z "${ANDROID_HOME:-}" && -d "${HOME}/Library/Android/sdk" ]]; then
  export ANDROID_HOME="${HOME}/Library/Android/sdk"
fi
export PATH="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/not/set}}/platform-tools:${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/not/set}}/emulator:${PATH}"

current="$(adb shell getprop persist.sys.locale | tr -d '\r')"
# An emulator that never had its language set reports none: it speaks en-US.
if [[ "$current" == "$LOCALE" || ( -z "$current" && "$LOCALE" == "en-US" ) ]]; then
  echo "[device-tests] system locale: ${current:-en-US}"
else
  adb root
  # adbd starts again as root: wait for the device, then for the framework to answer.
  adb wait-for-device
  adb shell "setprop persist.sys.locale $LOCALE && setprop ctl.restart zygote"
  ready=no
  for _ in $(seq 1 150); do
    if adb shell pm path android >/dev/null 2>&1; then ready=yes; break; fi
    sleep 2
  done
  if [[ "$ready" != yes ]]; then
    echo "[device-tests] FAIL: the framework did not come back in the $LOCALE locale" >&2
    exit 1
  fi
  # The launcher and the package manager answer before the system is quite settled.
  sleep 10
  echo "[device-tests] system locale: $(adb shell getprop persist.sys.locale | tr -d '\r')"
fi

# From Android 13 the app can have a language of its own, chosen for it in the system's settings or
# set from the shell (README), and it comes before the system's. The run asks for the system's, so the
# app's own is taken away first — where the app is installed, and so can have one.
sdk="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
if [[ "$sdk" -ge 33 ]] && adb shell pm path com.lumenopen.lumenbox >/dev/null 2>&1; then
  adb shell cmd locale set-app-locales com.lumenopen.lumenbox --locales ""
  echo "[device-tests] the app's own language: cleared"
fi

./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.expectedLanguage=$LANGUAGE" --console=plain
