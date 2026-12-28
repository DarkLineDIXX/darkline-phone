#!/usr/bin/env bash
# No user phone, no actual calls, no real contacts. Run after emulator-smoke.sh.
set -euo pipefail
cd "$(dirname "$0")/../.."
[[ "${DARKLINE_SYNTHETIC_UI:-0}" == 1 ]] || { echo 'Explicit synthetic UI opt-in required.' >&2; exit 2; }
SERIAL="${ANDROID_SERIAL:-$(adb devices | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}')}"
[[ "$SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo 'Refusing a non-emulator serial.' >&2; exit 2; }
ADB=(adb -s "$SERIAL")
"${ADB[@]}" wait-for-device
hw=$("${ADB[@]}" shell getprop ro.hardware | tr -d '\r\n')
[[ "$hw" == ranchu || "$hw" == goldfish ]] || { echo 'Refusing non-emulator hardware.' >&2; exit 2; }
qemu=$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r\n')
if [[ "$qemu" != 1 ]]; then qemu=$("${ADB[@]}" shell getprop ro.boot.qemu | tr -d '\r\n'); fi
[[ "$qemu" == 1 ]] || { echo 'Refusing physical device.' >&2; exit 2; }

app=com.darkline.phone
runner=com.darkline.phone.test/androidx.test.runner.AndroidJUnitRunner
cls=com.darkline.phone.ui.DialerSurfaceAcceptanceTest
method=syntheticDialerSurfaces
# AGP removes the AndroidTest APK after connectedDebugAndroidTest.
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
[[ -s "$test_apk" ]] || { echo 'Build exact debug AndroidTest APK first.' >&2; exit 2; }
"${ADB[@]}" install -r -t "$test_apk"
runners=$("${ADB[@]}" shell pm list instrumentation | tr -d '\r')
grep -Fxq "instrumentation:$runner (target=$app)" <<<"$runners" || { echo 'Expected instrumentation runner is not registered.' >&2; exit 1; }
out=app/build/ui-test
mkdir -p "$out"
token=$(date +%s%N)
# App appearance is configured and restored inside the synthetic test via the
# ordinary product preference. Do not alter system night mode or secure setup.
orig_size=$("${ADB[@]}" shell wm size | tr -d '\r' | sed -n 's/^Override size: //p' | head -1)
orig_density=$("${ADB[@]}" shell wm density | tr -d '\r' | sed -n 's/^Override density: //p' | head -1)
orig_font=$("${ADB[@]}" shell settings get system font_scale | tr -d '\r\n')
font_changed=0
restore() {
  local status=$?
  trap - EXIT
  set +e
  restore_fail=0
  if [[ "$font_changed" == 1 ]]; then
    if [[ "$orig_font" == null || -z "$orig_font" ]]; then
      "${ADB[@]}" shell settings delete system font_scale >/dev/null || restore_fail=1
    else
      "${ADB[@]}" shell settings put system font_scale "$orig_font" >/dev/null || restore_fail=1
    fi
  fi
  "${ADB[@]}" shell wm size "${orig_size:-reset}" >/dev/null || restore_fail=1
  "${ADB[@]}" shell wm density "${orig_density:-reset}" >/dev/null || restore_fail=1
  if [[ "$restore_fail" == 1 && "$status" == 0 ]]; then status=1; fi
  exit "$status"
}
trap restore EXIT

# The role smoke has independently verified default-dialer status. Grant only local
# read-contacts permission to this synthetic test install if the platform did not.
"${ADB[@]}" shell pm grant "$app" android.permission.READ_CONTACTS

run_variant() {
  local name="$1"
  local report="$out/$name" remote="cache/darkline-ui-$1-$token"
  mkdir -p "$report"
  if [[ "$name" == compact ]]; then
    "${ADB[@]}" shell wm size 720x1280
    "${ADB[@]}" shell wm density 320
  elif [[ "${DARKLINE_TALL_PREVIEW:-0}" == 1 ]]; then
    # Dedicated hardware profile preview only; ordinary acceptance keeps its
    # measured emulator viewport, and compact coverage remains mandatory.
    "${ADB[@]}" shell wm size 1080x2400
    "${ADB[@]}" shell wm density 440
  fi
  "${ADB[@]}" shell am force-stop "$app"
  "${ADB[@]}" shell am instrument -w -r \
    -e class "$cls#$method" -e darkline_ui_variant "$name" -e darkline_ui_token "$token" "$runner" | tee "$report/instrumentation.txt"
  # Copy only exact fixture report files from private cache, not arbitrary app data.
  local files=(recents.png keypad.png contacts.png search.png settings.png contact-settings.png legal.png evidence.txt)
  if [[ "$name" == day ]]; then files+=(t9.png); fi
  for f in "${files[@]}"; do
    "${ADB[@]}" exec-out run-as "$app" cat "$remote/$f" > "$report/$f"
  done
  python3 scripts/ui-test/verify.py "$report" "$name" "$cls" "$method"
  # Delete only the generated token-scoped cache folder, never persisted user data.
  "${ADB[@]}" shell run-as "$app" rm -r "$remote"
}
run_variant day
run_variant night
run_variant amoled
run_variant compact
python3 scripts/ui-test/verify.py "$out" compare

# Separate actual enlarged-system-font validation of the legal modal on the
# disposable compact viewport. Do not change ordinary keypad test geometry.
font_changed=1
"${ADB[@]}" shell settings put system font_scale 1.30
sleep 2
"${ADB[@]}" shell am force-stop "$app"
font_report="$out/legal-font"
mkdir -p "$font_report"
"${ADB[@]}" shell am instrument -w -r -e class "$cls#legalLargeFontAcceptance" \
  -e darkline_legal_font_scale 1 -e darkline_ui_token "$token" "$runner" | tee "$font_report/instrumentation.txt"
"${ADB[@]}" exec-out run-as "$app" cat "cache/darkline-ui-legal-font-$token/evidence.txt" > "$font_report/evidence.txt"
python3 scripts/ui-test/verify.py "$font_report" legal-font "$cls" legalLargeFontAcceptance
"${ADB[@]}" shell run-as "$app" rm -r "cache/darkline-ui-legal-font-$token"
