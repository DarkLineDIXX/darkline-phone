#!/usr/bin/env bash
# Only on disposable CI AVD; no physical device, telephone or external SIP contact.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
api="${1:?API expected}"
[[ "$api" == 29 || "$api" == 37.2 ]]
mapfile -t targets < <(adb devices | awk '/^[^[:space:]]+[[:space:]]+device$/{print $1}')
[[ "${#targets[@]}" == 1 && "${targets[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${targets[0]}"
ADB=(adb -s "$ANDROID_SERIAL")
prop() { "${ADB[@]}" shell getprop "$1" | tr -d '\r'; }
[[ "$(prop ro.kernel.qemu)" == 1 || "$(prop ro.boot.qemu)" == 1 ]]
[[ "$(prop ro.product.cpu.abi)" == x86_64 ]]
[[ "$(prop ro.hardware)" =~ ^(ranchu|goldfish) ]]
if [[ "$api" == 29 ]]; then [[ "$(prop ro.build.version.sdk)" == 29 ]]; else
    [[ "$(prop ro.build.version.sdk)" == 37 ]]
    full=$(prop ro.build.version.sdk_full); minor=$(prop ro.build.version.sdk_minor)
    [[ "$full" == 37.2 || ( -z "$full" && "$minor" == 2 ) ]]
fi
[[ "$(git rev-parse HEAD)" == "$SOURCE_SHA" ]]
scratch="$RUNNER_TEMP/dlp-final-release"
export DLP_SIGNED_APK="$scratch/DarkLine-Phone.apk"
export DLP_SIGNED_API="$api"
export DLP_SIGNED_EXTRA_PROBE="$PWD/release-approval/scripts/signed-release-extra-probes.sh"
test -s "$DLP_SIGNED_EXTRA_PROBE"
sha=$(sha256sum "$DLP_SIGNED_APK" | cut -d' ' -f1)
expected=$(python3 -c 'import json; p=json.load(open("release-source/sdk-build-provenance.json")); assert p["signed_apk_payload_verified"] is True; print(p["signed_apk_sha256"])')
[[ "$sha" == "$expected" ]]
# New AVD must not inherit the debug package. The exact source smoke script
# already verifies role assignment, UI, emulator guard, no actual phone calls.
if "${ADB[@]}" shell pm path com.darkline.phone | grep -q '^package:'; then echo "Not a fresh signed AVD"; exit 1; fi
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
python3 -B - "$temp/smoke.sh" <<'PY'
import pathlib,sys
s=pathlib.Path("scripts/emulator-smoke.sh").read_text()
key="APK=app/build/outputs/apk/debug/app-debug.apk"
assert s.count(key)==1
pathlib.Path(sys.argv[1]).write_text(s.replace(key,'APK="${DLP_SIGNED_APK:?verified signed APK required}"')+'\nsource "$DLP_SIGNED_EXTRA_PROBE"\n')
PY
bash "$temp/smoke.sh"
[[ "$(sha256sum "$DLP_SIGNED_APK" | cut -d' ' -f1)" == "$sha" ]]
python3 -B - "$scratch" "$api" "$sha" <<'PY'
import json,os,pathlib,sys
r,api,h=sys.argv[1:];p=pathlib.Path(r)/("signed-smoke-"+api+".json")
extra=json.loads((pathlib.Path(os.environ["RUNNER_TEMP"])/("dlp-signed-ui-"+api)/"extra.json").read_text())
assert extra["source_commit"]==os.environ["SOURCE_SHA"] and extra["api"]==api and extra["signed_apk_sha256"]==h
for field in ("role_revoke_reacquire_verified","launcher_without_roles_verified","same_version_signed_reinstall_setting_persisted","wrong_signature_same_version_rejected","installed_signed_apk_hash_verified"):assert extra[field] is True
with p.open("x") as f:json.dump({"api":api,"source_commit":os.environ["SOURCE_SHA"],"signed_apk_sha256":h,"role_install_smoke_passed":True,"physical_device_runtime_verified":False,"extra":extra},f)
PY
