#!/usr/bin/env bash
# Fresh actual disposable x86_64 emulator; no calls to actual people or providers.
set -Eeuo pipefail
[[ $# == 1 && ( "$1" == 29 || "$1" == 37.2 ) ]]
api="$1"
[[ "${GITHUB_ACTIONS:-}" == true || "${DARKLINE_DISPOSABLE_EMULATOR:-}" == 1 ]]
[[ "${SOURCE_SHA:-}" =~ ^[a-f0-9]{40}$ && "$(git rev-parse HEAD)" == "$SOURCE_SHA" ]]
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
serial="${devices[0]}"; [[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]]
export ANDROID_SERIAL="$serial"
adbprop(){ adb -s "$serial" shell getprop "$1" | tr -d '\r\n'; }
qemu="$(adbprop ro.kernel.qemu)"; [[ "$qemu" == 1 ]] || qemu="$(adbprop ro.boot.qemu)"
hw="$(adbprop ro.hardware)"; major="$(adbprop ro.build.version.sdk)"; full="$(adbprop ro.build.version.sdk_full)"; minor="$(adbprop ro.build.version.sdk_minor)"
[[ "$qemu" == 1 && "$(adbprop ro.product.cpu.abi)" == x86_64 && ( "$hw" == ranchu || "$hw" == goldfish ) ]]
if [[ "$api" == 29 ]]; then [[ "$major" == 29 ]]
else [[ "$major" == 37 && ( "$full" == 37.2 || ( -z "$full" && "$minor" == 2 ) ) ]]; fi
out="engineering-reports/runtime/$api"; [[ ! -e "$out" ]]; mkdir -p "$out"
rm -rf -- app/build/acceptance app/build/ui-test app/build/backup-test app/build/outputs/androidTest-results app/build/reports/androidTests
apk=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
dsha="$(sha256sum "$apk" | cut -d' ' -f1)"; tsha="$(sha256sum "$testapk" | cut -d' ' -f1)"
if bash scripts/emulator-acceptance.sh; then
  [[ "$(sha256sum "$apk" | cut -d' ' -f1)" == "$dsha" && "$(sha256sum "$testapk" | cut -d' ' -f1)" == "$tsha" ]]
else
  rc=$?
  mkdir -p "$out/evidence/outputs"
  if [[ -d app/build/outputs/androidTest-results ]]; then cp -a app/build/outputs/androidTest-results "$out/evidence/outputs/"; fi
  python3 -B scripts/release11/emulator_failure11.py --api "$api" --source "$SOURCE_SHA" --exit-status "$rc" || true
  rm -rf -- "$out/evidence"
  exit "$rc"
fi
cp app/build/acceptance/baseline-proof.json "$out/"
python3 -B - "$out" "$api" "$SOURCE_SHA" "$dsha" "$tsha" <<'PY'
import json,hashlib,pathlib,sys
out=pathlib.Path(sys.argv[1]);api,source,dsha,tsha=sys.argv[2:]
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
assert pathlib.Path("app/build/acceptance/status.txt").read_text().splitlines()==["ui=0","backup=0"]
p=json.loads((out/"baseline-proof.json").read_text())
assert p["actual_diagnostic_methods_passed"]==4 and p["actual_privacy_methods_passed"]==2 and p["actual_legacy_archive_migration_passed"] is True and p["actual_archived_message_state_migration_passed"] is True
ui=pathlib.Path("app/build/ui-test");bk=pathlib.Path("app/build/backup-test")
evidence={str(f.relative_to(ui)):digest(f) for f in ui.rglob("evidence.txt")}
assert set(evidence)=={x+"/evidence.txt" for x in ("day","night","amoled","compact")}
backups={x:digest(bk/x) for x in ("seed.txt","recover.txt","restart-evidence.txt")}
r={"schema":"darkline-1.1-lean-actual-emulator-v1","api":api,"source_commit":source,
   "actual_baseline_diagnostics_privacy_passed":True,"actual_ui_four_variants_passed":True,"actual_backup_process_death_passed":True,"actual_legacy_archive_migration_passed":True,"actual_archived_message_state_migration_passed":True,
   "baseline_proof_sha256":digest(out/"baseline-proof.json"),"debug_apk_sha256":dsha,"test_apk_sha256":tsha,
   "actual_ui_evidence_sha256":evidence,"actual_backup_evidence_sha256":backups,
   "sip_runtime_in_scope":False,"external_meet_call_performed":False,"physical_device_runtime_verified":False,"public_release_approved":False}
(out/"runtime-acceptance.json").write_text(json.dumps(r,indent=2,sort_keys=True)+"\n")
PY
