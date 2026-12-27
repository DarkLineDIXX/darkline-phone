#!/usr/bin/env bash
# Synthetic Android emulator smoke. Never use against a physical phone.
set -euo pipefail
SERIAL="${ANDROID_SERIAL:-$(adb devices | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}')}"
[[ "$SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo 'Refusing: a synthetic emulator is required.' >&2; exit 2; }
ADB=(adb -s "$SERIAL")
"${ADB[@]}" wait-for-device
PKG=com.darkline.phone
APK=app/build/outputs/apk/debug/app-debug.apk
[[ -s "$APK" ]] || { echo 'Build debug first.' >&2; exit 2; }
"${ADB[@]}" install -r "$APK"
"${ADB[@]}" shell am force-stop "$PKG"
"${ADB[@]}" logcat -c
"${ADB[@]}" shell am start -W -n "$PKG/.ui.MainActivity"
"${ADB[@]}" shell dumpsys activity activities | grep -q "$PKG"
# A synthetic role assignment via Android's shell is confined to this emulator.
"${ADB[@]}" shell cmd role add-role-holder android.app.role.DIALER "$PKG"
"${ADB[@]}" shell cmd role add-role-holder android.app.role.CALL_SCREENING "$PKG"
"${ADB[@]}" shell am start -W -n "$PKG/.ui.MainActivity"
"${ADB[@]}" shell uiautomator dump /sdcard/darkline-smoke.xml >/dev/null
"${ADB[@]}" shell cat /sdcard/darkline-smoke.xml | grep -qi 'DarkLine\|Недавние\|Recent'
# No outgoing, emergency or genuine external calls. Telephony signaling integration
# is separately tested by a staffed emulator/PBX session.
if "${ADB[@]}" logcat -d -s AndroidRuntime:E | grep -q 'FATAL EXCEPTION'; then
  "${ADB[@]}" logcat -d -s AndroidRuntime:E
  exit 1
fi
printf 'App launch, visible UI and role smoke passed on %s\n' "$SERIAL"
