#!/usr/bin/env bash
# Extra test-only release-readiness probe on the exact workflow-attested source revision.
# Run from exact original app source root AFTER source-sdk-emulator-acceptance.
# This script lives outside that revision; no SDK native rebuild, no signing.
set -Eeuo pipefail
[[ $# == 1 ]] || { echo 'usage: run-release-privacy-probe.sh 29|37.2' >&2; exit 2; }
api="$1"; [[ "$api" == 29 || "$api" == 37.2 ]] || exit 2
sha_source="${SOURCE_SHA:-}"
[[ "$sha_source" =~ ^[0-9a-f]{40}$ && "$(git rev-parse HEAD)" == "$sha_source" ]] || { echo 'Exact workflow-attested source revision required.' >&2; exit 2; }
[[ "${GITHUB_ACTIONS:-}" == true || "${DARKLINE_DISPOSABLE_EMULATOR:-}" == 1 ]] || { echo 'Refusing non-disposable runner.' >&2; exit 2; }
root="$PWD"; patch="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/release-privacy-probe.patch"
test -s "$patch"
overlay_patch_sha="e9b432448719fa3aae74c933c112d182fc185c6bda4a7c2e3b04ac155c6856fa"
echo "$overlay_patch_sha  $patch" | sha256sum -c -
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]] || { echo 'Exactly one disposable emulator required.' >&2; exit 2; }
serial="${devices[0]}"; [[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]] || exit 2
export ANDROID_SERIAL="$serial"
prop(){ adb -s "$serial" shell getprop "$1" | tr -d '\r\n'; }
qemu="$(prop ro.kernel.qemu)"; [[ "$qemu" == 1 ]] || qemu="$(prop ro.boot.qemu)"
[[ "$qemu" == 1 && "$(prop ro.product.cpu.abi)" == x86_64 && ( "$(prop ro.hardware)" == ranchu || "$(prop ro.hardware)" == goldfish ) ]] || exit 2
if [[ "$api" == 29 ]]; then [[ "$(prop ro.build.version.sdk)" == 29 ]]
else
  [[ "$(prop ro.build.version.sdk)" == 37 ]]
  full="$(prop ro.build.version.sdk_full)"; minor="$(prop ro.build.version.sdk_minor)"
  [[ "$full" == 37.2 || ( -z "$full" && "$minor" == 2 ) ]]
fi
repo="$root/sdk-matrix/local-maven"; reports="$root/engineering-reports"
baseline="$reports/runtime/$api"; out="$reports/release-sip-probe/$api"
[[ ! -e "$out" ]] || { echo 'Fresh extra probe output required.' >&2; exit 2; }
mkdir -p "$out"
proof="$root/scripts/sdk-source/source-sdk-runtime-proof.py"
sdk_sha="$(python3 -B "$proof" --repo "$repo" --reports "$reports" --commit "$SOURCE_SHA" --mode repo)"
[[ "$sdk_sha" =~ ^[0-9a-f]{64}$ ]]
export ORG_GRADLE_PROJECT_darklineSdkRepo="$repo"
export ORG_GRADLE_PROJECT_darklineSdkAarSha256="$sdk_sha"
export ORG_GRADLE_PROJECT_darklineRequireSourceSdk=true
apk=app/build/outputs/apk/debug/app-debug.apk
release=app/build/outputs/apk/release/app-release-unsigned.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
digest(){ sha256sum "$1" | cut -d' ' -f1; }
debug_before="$(digest "$apk")"; release_before="$(digest "$release")"; test_before="$(digest "$test_apk")"
python3 -B - "$baseline" "$reports" "$api" "$sha_source" "$sdk_sha" "$debug_before" "$release_before" "$test_before" <<'PY'
import json,pathlib,sys
b,r=map(pathlib.Path,sys.argv[1:3]);api,source,sdk,debug,release,test=sys.argv[3:]
a=json.loads((b/"runtime-acceptance.json").read_text());p=json.loads((b/"apk-proof.json").read_text());u=json.loads((r/"app-source-sdk-proof.json").read_text())
assert a["status"]=="passed" and a["api"]==api and a["suite_status"]=={"ui":0,"backup":0,"sip":0}
assert a["source_commit"]==p["source_commit"]==source
assert a["aar_sha256"]==p["aar_sha256"]==u["sdk_aar_sha256"]==sdk
assert a["debug_apk_sha256"]==p["debug_apk_sha256"]==debug and a["test_apk_sha256"]==p["test_apk_sha256"]==test
assert u["apk_sha256"]==release
PY
touched=(
  app/src/androidTest/java/com/darkline/phone/sip/SipLoopbackTest.kt
  scripts/sip-test/control.py
  scripts/sip-test/extensions.conf
  scripts/sip-test/run.sh
)
oids=(
  a8e8f8a7883cd3adbe82230c8ba072278e504f3f
  2a5ca42e650d98864c77891d02310a0aa0752b0b
  e8c954dbc148c08a713aa3ea9e4cfb258e8242ea
  e132a509a885a106dd97239d32ac9d9f637f440a
)
exact_original(){
  [[ -z "$(git diff --name-only --)" ]] || return 1
  for i in "${!touched[@]}"; do
    [[ "$(git hash-object "${touched[$i]}")" == "${oids[$i]}" ]] || return 1
  done
}
exact_original || { echo 'Working tree must match the pinned original test fixture.' >&2; exit 2; }
temp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/release-sip-probe.XXXXXX")
cp -- "$test_apk" "$temp/test.apk"
applied=0; overlay_test_sha=""; probe_pass=0
cleanup(){
  rc=$?; trap - EXIT; set +e
  if [[ "$applied" == 1 ]]; then git apply --reverse "$patch" || rc=1; fi
  exact_original || rc=1
  cp -- "$temp/test.apk" "$test_apk" || rc=1
  [[ "$(digest "$test_apk")" == "$test_before" && "$(digest "$apk")" == "$debug_before" && "$(digest "$release")" == "$release_before" ]] || rc=1
  rm -rf -- "$temp"
  python3 -B - "$out" "$rc" "$api" "$sha_source" "$sdk_sha" "$debug_before" "$release_before" "$test_before" "$overlay_test_sha" "$probe_pass" "$overlay_patch_sha" <<'PY' || rc=1
import json,pathlib,sys
out=pathlib.Path(sys.argv[1]);rc=int(sys.argv[2]);api,source,sdk,debug,release,test,overlay=sys.argv[3:10];passed=rc==0 and sys.argv[10]=="1"
r={"privacy_overlay_patch_sha256":sys.argv[11],"scope":"same-source debug-only synthetic SIP privacy probe; not signed APK or physical hardware","source_commit":source,"api":api,"aar_sha256":sdk,"debug_apk_sha256_before":debug,"unsigned_release_apk_sha256_before":release,"original_test_apk_sha256":test,"overlay_test_apk_sha256":overlay,"exit_status":rc,"actual_stale_dtmf_record_and_active_keyguard_test_passed":passed,"production_and_debug_apk_bytes_unchanged":passed,"test_overlay_restored":passed,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,"source_package_complete":False,"public_release_approved":False}
timing=out/"notification-timing.json"
if timing.is_file():r["notification_timing_diagnostics"]=json.loads(timing.read_text())
keyguard=out/"keyguard-timing.json"
if keyguard.is_file():r["keyguard_timing_diagnostics"]=json.loads(keyguard.read_text())
(out/"release-sip-privacy-proof.json").write_text(json.dumps(r,indent=2)+"\n")
PY
  exit "$rc"
}
trap cleanup EXIT
git apply --check "$patch"; git apply "$patch"; applied=1
diff_expected="$(printf '%s\n' "${touched[@]}" | sort)"
[[ "$(git diff --name-only -- | sort)" == "$diff_expected" ]] || { echo 'Overlay unexpectedly changes production paths.' >&2; exit 1; }
export SIP_TEST_LOG_DIR="$out/pbx"
start="$(date +%s)"
if bash scripts/sip-test/run.sh; then
  :
else
  failed_rc=$?
  # Capture only bounded, synthetic named-test failure metadata before EXIT
  # rollback and the outer runner's deletion of build outputs. Never pass this
  # failed test or upload raw XML, logcat, packages, credentials or audio.
  collector="$(dirname "$patch")/collect-release-probe-failure.py"
  python3 -B "$collector" --root app/build/outputs/androidTest-results \
    --start "$start" --api "$api" --exit-status "$failed_rc" \
    --output "$out/privacy-probe-failure.json" || echo 'Failure diagnostic unavailable; overlay still failed.' >&2
  exit "$failed_rc"
fi
overlay_test_sha="$(digest "$test_apk")"
[[ "$overlay_test_sha" != "$test_before" ]] || { echo 'Overlay test APK did not change.' >&2; exit 1; }
[[ "$(digest "$apk")" == "$debug_before" && "$(digest "$release")" == "$release_before" ]]
[[ "$(python3 -B "$proof" --repo "$repo" --reports "$reports" --commit "$SOURCE_SHA" --mode repo)" == "$sdk_sha" ]]
python3 -B - "$out" "$start" <<'PY'
import pathlib,shutil,sys,xml.etree.ElementTree as ET
out=pathlib.Path(sys.argv[1]);start=int(sys.argv[2]);found=[]
for f in pathlib.Path("app/build/outputs/androidTest-results").rglob("*.xml"):
    if f.stat().st_mtime<start:continue
    tree=ET.parse(f)
    for c in tree.iter("testcase"):
        if c.get("classname")=="com.darkline.phone.sip.SipLoopbackTest" and c.get("name")=="digestRegistrationOutgoingAndIncomingCallsWithRemoteToneAndPrivacyGuards":
            assert all(c.find(n) is None for n in ("skipped","failure","error"))
            found.append(f)
assert len(found)==1,"Exactly one actual passing new test required"
shutil.copyfile(found[0],out/"privacy-probe-result.xml")
# Supplemental synthetic timing only. The exact passing XML above remains
# mandatory; never imply an observation if the tagged logcat is unavailable.
import re,json
metrics=[]
keyguard_metrics=[]
name="logcat-com.darkline.phone.sip.SipLoopbackTest-digestRegistrationOutgoingAndIncomingCallsWithRemoteToneAndPrivacyGuards.txt"
for f in pathlib.Path("app/build/outputs/androidTest-results").rglob(name):
    if not f.is_file() or f.is_symlink() or f.stat().st_mtime<start or f.stat().st_size>2*1024*1024:continue
    previous=""
    for line in f.read_text(errors="replace").splitlines():
        if "DarkLineSipProbe" in line or "DarkLineSipProbe" in previous:
            m=re.search(r"surface=(unlocked|locked) notification_wait_ms=(\d{1,6}) count=(\d{1,2}) permission=(true|false) enabled=(true|false) importance=(-?\d{1,3})\s*$",line)
            if m:
                surface,wait,count,permission,enabled,importance=m.groups()
                metrics.append({"surface":surface,"wait_ms":int(wait),"count":int(count),"permission_granted":permission=="true","notifications_enabled":enabled=="true","channel_importance":int(importance)})
            k=re.search(r"keyguard_stage=(asleep|awake) wait_ms=(\d{1,6}) interactive=(true|false) secure=true device_locked=true\s*$",line)
            if k:
                stage,wait,interactive=k.groups()
                keyguard_metrics.append({"stage":stage,"wait_ms":int(wait),"interactive":interactive=="true","device_secure":True,"device_locked":True})
        previous=line
available=len(metrics)==2 and {m["surface"] for m in metrics}=={"locked","unlocked"}
diagnostic={"schema":"darkline-sip-notification-timing-v1","available":available,"observations":metrics if available else []}
(out/"notification-timing.json").write_text(json.dumps(diagnostic,indent=2)+"\n")
print("Synthetic SIP notification timing: "+json.dumps(diagnostic,separators=(",",":")))
# Separate bounded observed telemetry; never infer a successful lock from
# missing logcat. The fresh passing test XML is still mandatory.
keyguard_available=len(keyguard_metrics)==2 and [m["stage"] for m in keyguard_metrics]==["asleep","awake"] and not keyguard_metrics[0]["interactive"] and keyguard_metrics[1]["interactive"] and keyguard_metrics[0]["wait_ms"]<=15000 and keyguard_metrics[1]["wait_ms"]<=10000
keyguard_diagnostic={"schema":"darkline-sip-keyguard-timing-v1","available":keyguard_available,"observations":keyguard_metrics if keyguard_available else []}
(out/"keyguard-timing.json").write_text(json.dumps(keyguard_diagnostic,indent=2)+"\n")
print("Synthetic SIP keyguard timing: "+json.dumps(keyguard_diagnostic,separators=(",",":")))
PY
probe_pass=1
