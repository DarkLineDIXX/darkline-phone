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
# API29 refuses night-mode changes until the current user's Setup Wizard is complete.
# This is disposable AVD provisioning, never executed on a real handset. Do not
# attempt to undo the provisioning bit: the service unregisters its one-shot observer.
api=$("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r\n')
if [[ "$api" == 29 ]]; then
  test_user=$("${ADB[@]}" shell am get-current-user | tr -d '\r\n')
  [[ "$test_user" =~ ^[0-9]+$ ]] || { echo 'Unknown emulator user.' >&2; exit 2; }
  setup=$("${ADB[@]}" shell settings --user "$test_user" get secure user_setup_complete | tr -d '\r\n')
  printf 'API29 synthetic setup state before provisioning: %s\n' "$setup"
  if [[ "$setup" != 1 ]]; then
    "${ADB[@]}" shell settings --user "$test_user" put secure user_setup_complete 1
    [[ "$("${ADB[@]}" shell settings --user "$test_user" get secure user_setup_complete | tr -d '\r\n')" == 1 ]] || { echo 'AVD setup state not accepted.' >&2; exit 1; }
  fi
fi
set_night_verified() {
  local requested=$1 attempt observed
  for attempt in 1 2 3 4 5; do
    "${ADB[@]}" shell cmd uimode night "$requested"
    observed=$("${ADB[@]}" shell cmd uimode night | tr -d '\r' | sed -n 's/^Night mode: //p' | head -1)
    if [[ "$observed" == "$requested" ]]; then
      printf 'Verified system night mode: %s\n' "$observed"
      return 0
    fi
    sleep 1
  done
  "${ADB[@]}" shell dumpsys uimode >&2 || true
  "${ADB[@]}" logcat -d -s UiModeManager >&2 || true
  printf 'System rejected night mode %s (last observed %s).\n' "$requested" "$observed" >&2
  return 1
}
orig_mode=$("${ADB[@]}" shell cmd uimode night | tr -d '\r' | sed -n 's/^Night mode: //p' | head -1)
case "$orig_mode" in auto|yes|no) ;; *) echo 'Could not safely preserve emulator night mode.' >&2; exit 2;; esac
orig_size=$("${ADB[@]}" shell wm size | tr -d '\r' | sed -n 's/^Override size: //p' | head -1)
orig_density=$("${ADB[@]}" shell wm density | tr -d '\r' | sed -n 's/^Override density: //p' | head -1)
restore() {
  local status=$?
  trap - EXIT
  set +e
  restore_fail=0
  set_night_verified "$orig_mode" >/dev/null || restore_fail=1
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
  local name="$1" mode="$2"
  local report="$out/$name" remote="cache/darkline-ui-$1-$token"
  mkdir -p "$report"
  set_night_verified "$mode"
  if [[ "$name" == compact ]]; then
    "${ADB[@]}" shell wm size 720x1280
    "${ADB[@]}" shell wm density 320
  fi
  "${ADB[@]}" shell am force-stop "$app"
  "${ADB[@]}" shell am instrument -w -r \
    -e class "$cls#$method" -e darkline_ui_variant "$name" -e darkline_ui_token "$token" "$runner" | tee "$report/instrumentation.txt"
  # Copy only exact fixture report files from private cache, not arbitrary app data.
  local files=(recents.png keypad.png contacts.png search.png evidence.txt)
  if [[ "$name" == day ]]; then files+=(t9.png); fi
  for f in "${files[@]}"; do
    "${ADB[@]}" exec-out run-as "$app" cat "$remote/$f" > "$report/$f"
  done
  python3 scripts/ui-test/verify.py "$report" "$name" "$cls" "$method"
  # Delete only the generated token-scoped cache folder, never persisted user data.
  "${ADB[@]}" shell run-as "$app" rm -r "$remote"
}
run_variant day no
run_variant night yes
run_variant compact no
python3 scripts/ui-test/verify.py "$out" compare
