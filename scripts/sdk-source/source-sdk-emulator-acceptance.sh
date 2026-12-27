#!/usr/bin/env bash
# Same-runner source-built SDK acceptance, solely on a fresh disposable emulator.
set -Eeuo pipefail
[[ $# == 1 ]] || { echo 'usage: source-sdk-emulator-acceptance.sh 29|37.2' >&2; exit 2; }
api="$1"; [[ "$api" == 29 || "$api" == 37.2 ]] || exit 2
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"; cd "$root"
[[ "${GITHUB_ACTIONS:-}" == true || "${DARKLINE_DISPOSABLE_EMULATOR:-}" == 1 ]] || { echo 'Refusing non-disposable runner.' >&2; exit 2; }
: "${SOURCE_SHA:?Exact source checkout is required}"
: "${ANDROID_NDK_HOME:?Verified native toolchain is required}"
[[ "$(git rev-parse HEAD)" == "$SOURCE_SHA" ]] || { echo 'Wrong source checkout' >&2; exit 2; }
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]] || { echo 'Exactly one synthetic emulator required' >&2; exit 2; }
serial="${devices[0]}"; [[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]] || exit 2
export ANDROID_SERIAL="$serial"
ADB=(adb -s "$serial")
prop(){ "${ADB[@]}" shell getprop "$1" | tr -d '\r\n'; }
qemu="$(prop ro.kernel.qemu)"; [[ "$qemu" == 1 ]] || qemu="$(prop ro.boot.qemu)"
hw="$(prop ro.hardware)"; cpu="$(prop ro.product.cpu.abi)"
[[ "$qemu" == 1 && "$cpu" == x86_64 && ( "$hw" == ranchu || "$hw" == goldfish ) ]] || { echo 'Refusing non-virtual or wrong-ABI device.' >&2; exit 2; }
sdk="$(prop ro.build.version.sdk)"; full="$(prop ro.build.version.sdk_full)"; minor="$(prop ro.build.version.sdk_minor)"
if [[ "$api" == 29 ]]; then
  [[ "$sdk" == 29 ]] || { echo "Expected API29, observed $sdk" >&2; exit 2; }
else
  [[ "$sdk" == 37 ]] || { echo "Expected major API37, observed $sdk" >&2; exit 2; }
  # Android full SDK property is <major>.<minor>; older builds may expose minor separately.
  [[ "$full" == 37.2 || ( -z "$full" && "$minor" == 2 ) ]] || { echo "Expected exact API37.2, observed full=$full minor=$minor" >&2; exit 2; }
fi
repo="$root/sdk-matrix/local-maven"; reports="$root/engineering-reports"
proof="$root/scripts/sdk-source/source-sdk-runtime-proof.py"; out="$reports/runtime/$api"
[[ ! -e "$out" ]] || { echo 'Fresh per-API report directory required.' >&2; exit 2; }
mkdir -p "$out"
# Preserve separate text evidence on both success and failure. Do not retain APK,
# AAR, generated audio, fixture images or any arbitrary app/device file.
collect(){
  rc=$?; trap - EXIT; set +e
  python3 -B - "$out" "$rc" <<'PY' || rc=1
import hashlib,json,pathlib,shutil,sys
out=pathlib.Path(sys.argv[1]);status=int(sys.argv[2]);dst=out/"evidence";dst.mkdir(exist_ok=True)
roots=["acceptance","ui-test","backup-test","sip-test","outputs/androidTest-results","reports/androidTests"]
screenshots={}
for name in roots:
    p=pathlib.Path("app/build")/name
    if not p.is_dir():continue
    for f in p.rglob("*"):
        if not f.is_file() or f.is_symlink():continue
        suffix=f.suffix.lower()
        if suffix not in {".txt",".xml",".log",".json"} and not (suffix==".png" and name=="ui-test"):continue
        rel=f.relative_to(p);n=f.stat().st_size
        if n>32*1024*1024:raise ValueError("Oversized synthetic report "+str(f))
        if suffix==".png" and name=="ui-test":
            with f.open("rb") as a:screenshots[str(rel)]={"size":n,"sha256":hashlib.file_digest(a,"sha256").hexdigest()}
        elif f.suffix.lower() in {".txt",".xml",".log",".json"}:
            # All inputs are fixed synthetic suite output directories, not private app data.
            # UTF-8 decoding rejects binary data mislabelled with a text suffix.
            f.read_bytes().decode("utf-8")
            target=dst/name/rel;target.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(f,target)
(dst/"ui-screenshot-hashes.json").write_text(json.dumps(screenshots,indent=2)+"\n")
(out/"execution-status.json").write_text(json.dumps({"exit_status":status,"source_package_complete":False,"public_release_approved":False},indent=2)+"\n")
PY
  exit "$rc"
}
trap collect EXIT
sha=$(python3 -B "$proof" --repo "$repo" --reports "$reports" --commit "$SOURCE_SHA" --mode repo)
[[ "$sha" =~ ^[0-9a-f]{64}$ ]]
# Gradle project properties propagate to every nested gradlew in existing
# emulator acceptance, including its SIP loopback suite. No vendor fallback.
export ORG_GRADLE_PROJECT_darklineSdkRepo="$repo"
export ORG_GRADLE_PROJECT_darklineSdkAarSha256="$sha"
export ORG_GRADLE_PROJECT_darklineRequireSourceSdk=true
# Remove only stale synthetic test result/report dirs from a previous API.
rm -rf -- app/build/acceptance app/build/ui-test app/build/backup-test app/build/sip-test \
  app/build/outputs/androidTest-results app/build/reports/androidTests
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew --no-daemon :app:dependencies --configuration debugRuntimeClasspath --console=plain > "$out/debug-runtime-dependencies.txt"
./gradlew --no-daemon :app:dependencies --configuration debugAndroidTestRuntimeClasspath --console=plain > "$out/test-runtime-dependencies.txt"
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
readelf="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
python3 -B "$proof" --repo "$repo" --reports "$reports" --commit "$SOURCE_SHA" --mode apk \
  --apk "$apk" --test-apk "$test_apk" --readelf "$readelf" --output "$out/apk-proof.json" \
  --debug-graph "$out/debug-runtime-dependencies.txt" --test-graph "$out/test-runtime-dependencies.txt"
bash scripts/emulator-acceptance.sh
cp -a app/build/acceptance/baseline-privacy "$out/baseline-privacy"
privacy_sha=$(python3 -B scripts/sdk-source/baseline-privacy-evidence.py --output "$out/baseline-privacy")
[[ "$privacy_sha" =~ ^[0-9a-f]{64}$ ]]
# Verify actual suite output and that no nested Gradle invocation rebuilt with a
# different SDK or app/test APK. Existing runner explicitly installs the APK and
# verifies role/UI; its SIP test verifies actual local PBX registration, calls
# and remote 997 Hz signal inside the encrypted recording.
[[ "$(python3 -B "$proof" --repo "$repo" --reports "$reports" --commit "$SOURCE_SHA" --mode repo)" == "$sha" ]]
python3 -B - "$out" "$api" "$serial" "$sdk" "$full" "$minor" "$apk" "$test_apk" "$privacy_sha" <<'PY'
import hashlib,json,pathlib,sys
from xml.etree import ElementTree as ET
out=pathlib.Path(sys.argv[1]);api,serial,sdk,full,minor=sys.argv[2:7];apk,testapk=map(pathlib.Path,sys.argv[7:9]);privacy_sha=sys.argv[9]
p=json.loads((out/"apk-proof.json").read_text())
def digest(path):
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert digest(apk)==p["debug_apk_sha256"] and digest(testapk)==p["test_apk_sha256"],"debug/test APK changed during acceptance"
status_file=pathlib.Path("app/build/acceptance/status.txt")
assert status_file.read_text().splitlines()==["ui=0","backup=0","sip=0"],"Missing actual all-suite acceptance"
baseline=pathlib.Path("app/build/sip-test/baseline")
passed=0
for f in baseline.rglob("*.xml"):
    for case in ET.parse(f).iter("testcase"):
        assert case.find("error") is None and case.find("failure") is None,"Baseline instrumentation failure"
        if case.find("skipped") is None:passed+=1
assert passed>0,"No actual passing baseline instrumented tests"
assert digest(out/"baseline-privacy/baseline-privacy-proof.json")==privacy_sha,"missing actual baseline privacy proof"
meta={k:p[k] for k in ("source_commit","aar_sha256","pom_sha256","sdk_proof_sha256","sdk_derived_chain_sha256","app_release_proof_sha256","debug_apk_sha256","test_apk_sha256")}
result={**meta,"schema":1,"scope":"actual debug app on isolated synthetic x86_64 emulator","status":"passed","api":api,"emulator_serial":serial,"emulator_abi":"x86_64","observed_api_major":sdk,"observed_api_full":full,"observed_api_minor":minor,"baseline_test_count":passed,"baseline_privacy_proof_sha256":privacy_sha,"suite_status":{"ui":0,"backup":0,"sip":0},"apk_proof_sha256":digest(out/"apk-proof.json"),"source_package_complete":False,"public_release_approved":False}
(out/"runtime-acceptance.json").write_text(json.dumps(result,indent=2)+"\n")
PY
