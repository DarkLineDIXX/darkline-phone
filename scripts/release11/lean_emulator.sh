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
import json,hashlib,pathlib,sys,os,re
out=pathlib.Path(sys.argv[1]);api,source,dsha,tsha=sys.argv[2:]
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
assert pathlib.Path("app/build/acceptance/status.txt").read_text().splitlines()==["ui=0","backup=0"]
p=json.loads((out/"baseline-proof.json").read_text())
assert p["actual_diagnostic_methods_passed"]==4 and p["actual_privacy_methods_passed"]==2 and p["actual_legacy_archive_migration_passed"] is True and p["actual_archived_message_state_migration_passed"] is True
ui=pathlib.Path("app/build/ui-test");bk=pathlib.Path("app/build/backup-test")
evidence={str(f.relative_to(ui)):digest(f) for f in ui.rglob("evidence.txt")}
expected_variants={x+"/evidence.txt" for x in ("day","night","amoled","compact")}
patch_legal=False
if os.environ.get("DARKLINE_RELEASE_PROFILE")=="1.1.1":
    assert set(evidence)==expected_variants|{"legal-font/evidence.txt"}
    required={"legal_later_no_ack=true","legal_dial_intent_without_ack=true","legal_ack_persisted=true","legal_settings_route=true","legal_fixed_https_links=true","legal_back_no_ack=true","legal_warm_dial_intent_without_ack=true"}
    for name in expected_variants:
        lines=(ui/name).read_text().splitlines()
        assert required<=set(lines) and all(lines.count(k)==1 for k in required)
    font=(ui/"legal-font/evidence.txt").read_text().splitlines()
    assert len(font)==3 and {"legal_controls_reachable=true","legal_large_font_ack=true"}<=set(font)
    scales=[float(x.removeprefix("font_scale=")) for x in font if x.startswith("font_scale=")]
    assert len(scales)==1 and scales[0]>=1.25
    patch_legal=True
else:assert set(evidence)==expected_variants
backups={x:digest(bk/x) for x in ("seed.txt","recover.txt","restart-evidence.txt")}
r={"schema":"darkline-1.1-lean-actual-emulator-v1","api":api,"source_commit":source,
   "actual_baseline_diagnostics_privacy_passed":True,"actual_ui_four_variants_passed":True,"actual_backup_process_death_passed":True,"actual_legacy_archive_migration_passed":True,"actual_archived_message_state_migration_passed":True,
   "baseline_proof_sha256":digest(out/"baseline-proof.json"),"debug_apk_sha256":dsha,"test_apk_sha256":tsha,
   "actual_ui_evidence_sha256":evidence,"actual_backup_evidence_sha256":backups,
   "sip_runtime_in_scope":False,"external_meet_call_performed":False,"physical_device_runtime_verified":False,"public_release_approved":False}
if patch_legal:
    policy=pathlib.Path("app/src/main/java/com/darkline/phone/diagnostics/DiagnosticConsent.kt").read_text()
    flags=re.findall(r"\bEXTERNAL_MAIL_AVAILABLE\s*(?::\s*Boolean)?\s*=\s*(true|false)\b",policy)
    assert len(flags)==1
    active=flags[0]=="true"
    r.update(actual_legal_acknowledgement_ui_passed=True,diagnostics_external_handoff_enabled=active,
             actual_diagnostics_per_report_consent_controls_passed=active,
             actual_diagnostics_external_disabled_guard_passed=not active,
             diagnostic_report_sent_in_probe=False)
(out/"runtime-acceptance.json").write_text(json.dumps(r,indent=2,sort_keys=True)+"\n")
PY
