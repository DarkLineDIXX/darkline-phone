#!/usr/bin/env bash
# Explicit disposable-emulator only acceptance. APK and test APK must already be
# installed by baseline connectedDebugAndroidTest. Does not reset or clear app data.
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ "${DARKLINE_SYNTHETIC_BACKUP_RESTART:-0}" != "1" ]]; then
  echo "Refusing process restart test without DARKLINE_SYNTHETIC_BACKUP_RESTART=1" >&2
  exit 2
fi
hw="$(adb shell getprop ro.hardware | tr -d '\r\n')"
case "$hw" in ranchu|goldfish) ;; *) echo "Refusing non-emulator hardware: $hw" >&2; exit 2 ;; esac
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]] || { echo "Refusing non-emulator target." >&2; exit 2; }
app=com.darkline.phone
runner=com.darkline.phone.test/androidx.test.runner.AndroidJUnitRunner
test_class=com.darkline.phone.data.BackupProcessRestartTest
out=app/build/backup-test
mkdir -p "$out"
run_stage() {
  local stage="$1" method="$2"
  adb shell am instrument -w -r \
    -e class "$test_class#$method" \
    -e darkline_backup_process_stage "$stage" \
    "$runner" | tee "$out/$stage.txt"
  python3 scripts/backup-test/verify.py "$out/$stage.txt" "$test_class" "$method"
}
run_stage seed seedInterruptedRestore
# Verify durable pending state still existed just before the external stop; if an
# unintended in-process cleanup has already run, this test fails instead of
# claiming startup recovery based on a misleading green second invocation.
adb shell "run-as $app sh -c 'test -s no_backup/darkline-portable-restore.journal && test -s no_backup/backup-restart-synthetic-fixture'"
printf '%s\n' 'Verified durable journal and synthetic marker before force-stop.' | tee "$out/restart-evidence.txt"
adb shell am force-stop "$app"
printf '%s\n' 'Executed adb force-stop; second stage asserts different PID and production Application recovery.' | tee -a "$out/restart-evidence.txt"
run_stage recover recoverAfterRealRestart
adb shell "run-as $app sh -c 'test ! -e no_backup/darkline-portable-restore.journal && test ! -e no_backup/backup-restart-synthetic-fixture'"
printf '%s\n' 'Verified journal and marker removed by successful restart recovery.' | tee -a "$out/restart-evidence.txt"
