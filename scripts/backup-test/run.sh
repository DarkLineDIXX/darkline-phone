#!/usr/bin/env bash
# Explicit disposable-emulator only acceptance. The app must already be installed
# by emulator-smoke.sh, and connectedDebugAndroidTest must have built the test APK.
# Gradle normally uninstalls its instrumentation APK when the baseline suite ends.
# Never reset/clear target app data (the durable journal must survive force-stop).
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ "${DARKLINE_SYNTHETIC_BACKUP_RESTART:-0}" != "1" ]]; then
  echo "Refusing process restart test without DARKLINE_SYNTHETIC_BACKUP_RESTART=1" >&2
  exit 2
fi
# Pin every command to the same disposable emulator, not whichever device adb
# might select after an unrelated connection change.
SERIAL="${ANDROID_SERIAL:-$(adb devices | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}')}"
[[ "$SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo 'Refusing non-emulator serial.' >&2; exit 2; }
ADB=(adb -s "$SERIAL")
"${ADB[@]}" wait-for-device
hw="$("${ADB[@]}" shell getprop ro.hardware | tr -d '\r\n')"
case "$hw" in ranchu|goldfish) ;; *) echo "Refusing non-emulator hardware: $hw" >&2; exit 2 ;; esac
qemu="$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r\n')"
if [[ "$qemu" != 1 ]]; then qemu="$("${ADB[@]}" shell getprop ro.boot.qemu | tr -d '\r\n')"; fi
[[ "$qemu" == 1 ]] || { echo 'Refusing non-emulator target.' >&2; exit 2; }
[[ "$("${ADB[@]}" shell am get-current-user | tr -d '\r\n')" == 0 ]] || { echo 'Use a fresh emulator with default user 0.' >&2; exit 2; }
app=com.darkline.phone
test_package=com.darkline.phone.test
runner="$test_package/androidx.test.runner.AndroidJUnitRunner"
test_class=com.darkline.phone.data.BackupProcessRestartTest
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
out=app/build/backup-test
mkdir -p "$out"
[[ -s "$test_apk" ]] || { echo "Missing built instrumentation APK: $test_apk (run :app:assembleDebugAndroidTest first)." >&2; exit 1; }
package_installed() {
  local packages
  packages=$("${ADB[@]}" shell pm list packages --user 0 "$1" | tr -d '\r') || return 2
  grep -Fxq "package:$1" <<< "$packages"
}
package_installed "$app" || { echo 'Target application is not installed.' >&2; exit 1; }
# Do not reinstall/reset the app: the baseline role grant and private app data
# must remain intact. Remove the test-only APK on exit only if absent initially.
if package_installed "$test_package"; then
  initially_present=1
else
  rc=$?
  [[ "$rc" == 1 ]] || { echo 'Could not determine instrumentation install state.' >&2; exit 1; }
  initially_present=0
fi
cleanup() {
  local rc=$? package_rc=0
  trap - EXIT
  set +e
  if [[ "$initially_present" == 0 ]]; then
    if package_installed "$test_package"; then
      "${ADB[@]}" uninstall "$test_package" | tee "$out/test-apk-cleanup.txt"
      if [[ $? != 0 ]] || ! grep -Fxq 'Success' <(tr -d '\r' < "$out/test-apk-cleanup.txt"); then rc=1; fi
      package_installed "$test_package"
      package_rc=$?
      [[ "$package_rc" == 1 ]] || rc=1
    else
      package_rc=$?
      [[ "$package_rc" == 1 ]] || rc=1
    fi
  fi
  exit "$rc"
}
trap cleanup EXIT
"${ADB[@]}" install -r -t "$test_apk" | tee "$out/test-apk-install.txt"
grep -Fxq 'Success' <(tr -d '\r' < "$out/test-apk-install.txt")
package_installed "$test_package"
"${ADB[@]}" shell pm list instrumentation "$app" | tr -d '\r' | tee "$out/instrumentation-registration.txt"
grep -Fxq "instrumentation:$runner (target=$app)" "$out/instrumentation-registration.txt"

run_stage() {
  local stage="$1" method="$2"
  "${ADB[@]}" shell am instrument --user 0 -w -r \
    -e class "$test_class#$method" \
    -e darkline_backup_process_stage "$stage" \
    "$runner" | tee "$out/$stage.txt"
  python3 scripts/backup-test/verify.py "$out/$stage.txt" "$test_class" "$method"
}
"${ADB[@]}" shell am force-stop --user 0 "$app"
run_stage seed seedInterruptedRestore
# Verify durable pending state still existed just before the external stop; if an
# unintended in-process cleanup has already run, this test fails instead of
# claiming startup recovery based on a misleading green second invocation.
"${ADB[@]}" shell "run-as $app sh -c 'test -s no_backup/darkline-portable-restore.journal && test -s no_backup/backup-restart-synthetic-fixture'"
printf '%s\n' 'Verified durable journal and synthetic marker before force-stop.' | tee "$out/restart-evidence.txt"
"${ADB[@]}" shell am force-stop --user 0 "$app"
printf '%s\n' 'Executed adb force-stop; second stage asserts different PID and production Application recovery.' | tee -a "$out/restart-evidence.txt"
run_stage recover recoverAfterRealRestart
"${ADB[@]}" shell "run-as $app sh -c 'test ! -e no_backup/darkline-portable-restore.journal && test ! -e no_backup/backup-restart-synthetic-fixture'"
printf '%s\n' 'Verified journal and marker removed by successful restart recovery.' | tee -a "$out/restart-evidence.txt"
