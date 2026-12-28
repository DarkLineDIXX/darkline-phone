#!/usr/bin/env bash
# Fast fixture-only baseline SDK check, never source-SDK or signed release evidence.
# Run from exact original dfc source checkout; no native compiler or release signing.
set -Eeuo pipefail
[[ $# == 1 ]] || { echo 'usage: preflight-release-privacy-probe.sh 29|37.2' >&2; exit 2; }
api="$1"; [[ "$api" == 29 || "$api" == 37.2 ]] || exit 2
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_REPOSITORY:-}" == DarkLineDIXX/darkline-phone ]] || { echo 'Dedicated repository emulator workflow required.' >&2; exit 2; }
source_sha=dfc568f69dd6a2a2261558453c9dbe0f492287b0
[[ "$(git rev-parse HEAD)" == "$source_sha" ]] || { echo 'Exact baseline source revision required.' >&2; exit 2; }
patch="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/release-privacy-probe.patch"
patch_sha=e9b432448719fa3aae74c933c112d182fc185c6bda4a7c2e3b04ac155c6856fa
echo "$patch_sha  $patch" | sha256sum -c -
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]] || exit 2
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
# Never accidentally use the locally source-built release SDK or signing inputs.
unset ORG_GRADLE_PROJECT_darklineSdkRepo ORG_GRADLE_PROJECT_darklineSdkAarSha256 ORG_GRADLE_PROJECT_darklineRequireSourceSdk
[[ -z "$(git diff --name-only --)" ]]
out="$PWD/preflight-reports/$api"; [[ ! -e "$out" ]]; mkdir -p "$out"
touched=(
  app/src/androidTest/java/com/darkline/phone/sip/SipLoopbackTest.kt
  scripts/sip-test/control.py
  scripts/sip-test/extensions.conf
  scripts/sip-test/run.sh
)
oids=(a8e8f8a7883cd3adbe82230c8ba072278e504f3f 2a5ca42e650d98864c77891d02310a0aa0752b0b e8c954dbc148c08a713aa3ea9e4cfb258e8242ea e132a509a885a106dd97239d32ac9d9f637f440a)
exact_original(){
  [[ -z "$(git diff --name-only --)" ]] || return 1
  for i in "${!touched[@]}"; do
    [[ "$(git hash-object "${touched[$i]}")" == "${oids[$i]}" ]] || return 1
  done
}
exact_original
# Same original baseline and same serial fixture teardown/start sequence as the
# expensive source-built release checks. Existing CI uses this Gradle SDK path.
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
digest(){ sha256sum "$1" | cut -d' ' -f1; }
python3 -B - "$apk" <<'PY'
import pathlib,sys,zipfile
p=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(p) as z:
    names=z.namelist(); assert len(names)==len(set(names))
    media={".mkv",".mp3",".wav",".ogg",".m4a",".flac",".aac",".webm",".mp4"}
    assert not any(pathlib.PurePosixPath(n).suffix.lower() in media for n in names),"Unexpected bundled media"
PY
bash scripts/emulator-acceptance.sh
cp app/build/acceptance/status.txt "$out/baseline-status.txt"
[[ "$(cat "$out/baseline-status.txt")" == $'ui=0\nbackup=0\nsip=0' ]]
debug_before="$(digest "$apk")"; test_before="$(digest "$test_apk")"
temp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/sip-privacy-preflight.XXXXXX"); cp "$test_apk" "$temp/original-test.apk"
applied=0; overlay_test_sha=""; probe_pass=0
cleanup(){
  rc=$?; trap - EXIT; set +e
  if [[ "$applied" == 1 ]]; then git apply --reverse "$patch" || rc=1; fi
  exact_original || rc=1
  cp -- "$temp/original-test.apk" "$test_apk" || rc=1
  [[ "$(digest "$test_apk")" == "$test_before" && "$(digest "$apk")" == "$debug_before" ]] || rc=1
  rm -rf -- "$temp"
  python3 -B - "$out" "$rc" "$api" "$source_sha" "$patch_sha" "$debug_before" "$test_before" "$overlay_test_sha" "$probe_pass" <<'PY' || rc=1
import json,pathlib,sys
out=pathlib.Path(sys.argv[1]);rc=int(sys.argv[2]);api,commit,patch,debug,test,overlay=sys.argv[3:9];passed=rc==0 and sys.argv[9]=="1"
r={"scope":"supplier baseline SDK fixture preflight only; not reviewed source-built SDK or release evidence","api":api,"source_commit":commit,"overlay_patch_sha256":patch,"debug_apk_sha256_before":debug,"original_test_apk_sha256":test,"overlay_test_apk_sha256":overlay,"exit_status":rc,"actual_sip_privacy_test_passed":passed,"debug_apk_unchanged_and_overlay_restored":passed,"source_sdk_release_acceptance":False,"signed_release_runtime_verified":False,"physical_device_runtime_verified":False,"source_package_complete":False,"public_release_approved":False}
(out/"fixture-preflight-proof.json").write_text(json.dumps(r,indent=2)+"\n")
PY
  exit "$rc"
}
trap cleanup EXIT
git apply --check "$patch"; git apply "$patch"; applied=1
[[ "$(git diff --name-only -- | sort)" == "$(printf '%s\n' "${touched[@]}" | sort)" ]] || exit 1
export SIP_TEST_LOG_DIR="$out/pbx"
start="$(date +%s)"
bash scripts/sip-test/run.sh
overlay_test_sha="$(digest "$test_apk")"
[[ "$overlay_test_sha" != "$test_before" && "$(digest "$apk")" == "$debug_before" ]]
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
assert len(found)==1,"Exactly one actual passing extra test required"
shutil.copyfile(found[0],out/"fixture-privacy-result.xml")
PY
probe_pass=1
