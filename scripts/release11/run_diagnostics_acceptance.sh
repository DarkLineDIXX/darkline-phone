#!/usr/bin/env bash
# Explicit actual diagnostics regression on only a fresh, disposable synthetic emulator.
set -euo pipefail
[[ $# == 1 && ( "$1" == 29 || "$1" == 37.2 ) ]]
api="$1"
[[ "${GITHUB_ACTIONS:-}" == true || "${DARKLINE_DISPOSABLE_EMULATOR:-}" == 1 ]]
[[ "${SOURCE_SHA:-}" =~ ^[0-9a-f]{40}$ && "$(git rev-parse HEAD)" == "$SOURCE_SHA" ]]
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
serial="${devices[0]}"
[[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]]
ADB=(adb -s "$serial")
prop(){ "${ADB[@]}" shell getprop "$1" | tr -d '\r\n'; }
qemu="$(prop ro.kernel.qemu)"; [[ "$qemu" == 1 ]] || qemu="$(prop ro.boot.qemu)"
[[ "$qemu" == 1 && "$(prop ro.product.cpu.abi)" == x86_64 && ( "$(prop ro.hardware)" == ranchu || "$(prop ro.hardware)" == goldfish ) ]]
if [[ "$api" == 29 ]]; then [[ "$(prop ro.build.version.sdk)" == 29 ]]
else
  [[ "$(prop ro.build.version.sdk)" == 37 ]]
  full="$(prop ro.build.version.sdk_full)"; minor="$(prop ro.build.version.sdk_minor)"
  [[ "$full" == 37.2 || ( -z "$full" && "$minor" == 2 ) ]]
fi
apk=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
dsha="$(sha256sum "$apk" | cut -d' ' -f1)";tsha="$(sha256sum "$testapk" | cut -d' ' -f1)"
baseline="engineering-reports/runtime/$api/runtime-acceptance.json"
python3 -B - "$baseline" "$api" "$SOURCE_SHA" "$dsha" "$tsha" <<'PY'
import json,sys
p=json.load(open(sys.argv[1]));api,source,debug,test=sys.argv[2:]
assert p["api"]==api and p["source_commit"]==source and p["status"]=="passed" and p["debug_apk_sha256"]==debug and p["test_apk_sha256"]==test
PY
# Exact original signed-with-debug-key test APK after baseline; reinstall preserves synthetic test state.
"${ADB[@]}" install -r "$apk" >/dev/null
"${ADB[@]}" install -r -t "$testapk" >/dev/null
temp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/diagnostics-11.XXXXXX")
trap 'rm -rf -- "$temp"' EXIT
if ! "${ADB[@]}" shell am instrument -w -r -e class com.darkline.phone.diagnostics.DiagnosticsAndroidTest com.darkline.phone.test/androidx.test.runner.AndroidJUnitRunner > "$temp/status.txt" 2>&1; then
  echo 'Diagnostics instrumentation transport failed (raw output not retained)' >&2
  exit 1
fi
[[ "$(sha256sum "$apk" | cut -d' ' -f1)" == "$dsha" && "$(sha256sum "$testapk" | cut -d' ' -f1)" == "$tsha" ]]
python3 -B scripts/release11/diagnostics_status.py --raw "$temp/status.txt" --api "$api" --baseline "$baseline" --source "$SOURCE_SHA" --debug-apk-sha "$dsha" --test-apk-sha "$tsha" --output "engineering-reports/runtime/$api/diagnostics-proof.json"
