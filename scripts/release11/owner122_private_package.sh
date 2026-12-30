#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Owner-authorized private candidate only; exact reviewed scope. Never publishes release/tag or shares plaintext APK.
set -euo pipefail
set +x
umask 077
source_sha=66955fe2023ab80d59015feb57480b2cb45259da
proof_run=52730606818
proof_artifact=18231659054
proof_digest=466160de2d86ae09695104a34a71a388cc4df84dda3ae2ff0853677ef7a01d70
proof_head=32d634061d2aacc0296871d0768e0bd72027601f
verified_parent=393435d9d6af71fba2a05e432e06cd8be35cd573
middle_run=52728523112
middle_artifact=18231727533
middle_digest=fc10e40f76141da174ee29bc72f26fe4cd9f0572fd8c8a35bcfac45db9d5d518
middle_head=a7f6800983d5f7019e3aa536b55cba7e66996431
expected_cert=4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415
# Deliberate incomplete-template gate. Fill only from actual reviewed final evidence.
[[ "$source_sha" =~ ^[0-9a-f]{40}$ && "$proof_head" =~ ^[0-9a-f]{40}$ && "$proof_run" =~ ^[1-9][0-9]*$ && "$proof_artifact" =~ ^[1-9][0-9]*$ && "$proof_digest" =~ ^[0-9a-f]{64}$ ]]
: "${RUNNER_TEMP:?}" "${GITHUB_WORKSPACE:?}" "${GITHUB_SHA:?}" "${ANDROID_HOME:?}"
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_REPOSITORY:-}" == DarkLineDIXX/darkline-phone &&
   "${GITHUB_REF:-}" == refs/heads/verify/1.2.2-owner-private &&
   "${GITHUB_EVENT_NAME:-}" == push && "$(git rev-parse HEAD)" == "$source_sha" &&
   "$(git -C owner-control rev-parse HEAD)" == "$GITHUB_SHA" ]]
[[ "$(git -C owner-control merge-base "$source_sha" HEAD)" == "$source_sha" ]]
# Exact frozen production parent plus version-only child. Existing controls
# are separate commits; no production code change after actual reviewed proof.
[[ "$(git rev-parse HEAD^)" == "$verified_parent" ]]
[[ "$(git diff --name-only "$verified_parent" HEAD)" == app/build.gradle.kts ]]
git merge-base --is-ancestor "$verified_parent" "$proof_head"
git merge-base --is-ancestor "$verified_parent" "$middle_head"
python3 -B - "$verified_parent" <<'PY'
import pathlib,subprocess,sys
old=subprocess.check_output(["git","show",sys.argv[1]+":app/build.gradle.kts"]).decode()
new=pathlib.Path("app/build.gradle.kts").read_text()
assert old.count("versionCode = 6")==1 and old.count('versionName = "1.2.1"')==1
assert new==old.replace("versionCode = 6","versionCode = 7").replace('versionName = "1.2.1"','versionName = "1.2.2"')
PY
python3 -B - <<'PY'
import subprocess
source="66955fe2023ab80d59015feb57480b2cb45259da"
got=set(subprocess.check_output(["git","-C","owner-control","diff","--name-only",source,"HEAD"],text=True).splitlines())
required={".github/workflows/owner122-private-package.yml","scripts/release11/owner122_private_package.sh","scripts/release11/owner122_signed_upgrade.py","scripts/release11/owner121_original_receipt.json"}
assert required<=got<=required|{".github/workflows/android.yml"}, "only exact candidate control files"
PY
work="$RUNNER_TEMP/darkline-owner122"
out="$RUNNER_TEMP/darkline-owner122-envelope"
tools="$ANDROID_HOME/build-tools/36.0.0"
apk="$GITHUB_WORKSPACE/app/build/outputs/apk/release/app-release-unsigned.apk"
old_source=a6f02e409c5cd229323b537fe8dc75105496a39e
old_apk="$GITHUB_WORKSPACE/old-source/app/build/outputs/apk/release/app-release-unsigned.apk"
old_receipt="$GITHUB_WORKSPACE/owner-control/scripts/release11/owner121_original_receipt.json"
old_receipt_sha=524722d23076ac125ee680a038be3aec789ce2f4d7db5d017c3aa8863d0a7503
[[ "$(git -C old-source rev-parse HEAD)" == "$old_source" ]]
echo "$old_receipt_sha  $old_receipt" | sha256sum -c - >/dev/null
if [[ "$1" == preflight ]]; then
  : "${GH_TOKEN:?Read-only engineering proof token}"
  [[ ! -e "$work" && ! -e "$out" ]]
  mkdir -m 700 "$work" "$out"
  # Exact reviewed targeted evidence. The two known wrapper failures are
  # explicitly bound to these immutable artifacts, never generalized to a green
  # workflow or a full native sequence. Wake/archive rerun supersedes prior wake.
  for spec in "$proof_run:$proof_artifact:$proof_digest:wake" "$middle_run:$middle_artifact:$middle_digest:middle"; do
    IFS=: read -r r a digest kind <<< "$spec"
    gh api "repos/$GITHUB_REPOSITORY/actions/runs/$r" > "$work/$kind-run.json"
    gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$a" > "$work/$kind-artifact.json"
    gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$a/zip" > "$work/$kind-evidence.zip"
    echo "$digest  $work/$kind-evidence.zip" | sha256sum -c - >/dev/null
  done
  python3 -B - "$work" "$source_sha" "$verified_parent" <<'PY'
import hashlib,json,sys,zipfile
from pathlib import Path
w=Path(sys.argv[1]);source,parent=sys.argv[2:]
specs={
 "wake":("52730606818","18231659054","466160de2d86ae09695104a34a71a388cc4df84dda3ae2ff0853677ef7a01d70","32d634061d2aacc0296871d0768e0bd72027601f","Prism P1 native wake and archive safety"),
 "middle":("52728523112","18231727533","fc10e40f76141da174ee29bc72f26fe4cd9f0572fd8c8a35bcfac45db9d5d518","a7f6800983d5f7019e3aa536b55cba7e66996431","Prism P1 actual lifecycle safety and filtered middle"),
}
def proof(kind,name,digest):
    with zipfile.ZipFile(w/(kind+"-evidence.zip")) as z:
        assert z.namelist().count(name)==1 and z.getinfo(name).file_size<=200000
        raw=z.read(name)
    assert hashlib.sha256(raw).hexdigest()==digest
    return json.loads(raw)
for kind,(rid,aid,digest,head,workflow_name) in specs.items():
    run=json.loads((w/(kind+"-run.json")).read_bytes())
    a=json.loads((w/(kind+"-artifact.json")).read_bytes())
    assert str(run["id"])==rid and run["head_sha"]==head and run["event"]=="push"
    assert run["name"]==workflow_name and run["status"]=="completed" and run["conclusion"]=="failure"
    assert str(a["id"])==aid and a["name"]=="prism-p1-focused-synthetic" and a["expired"] is False and a["digest"]=="sha256:"+digest
    assert str(a["workflow_run"]["id"])==rid and a["workflow_run"]["head_sha"]==head
wake=proof("wake","37.2/proof.json","4a5c7842af53a1642f8a8960f95e723eef5abe0a1e688ff28eec45a486bd1f75")
assert wake["source"]==parent and wake["control"]==specs["wake"][3] and wake["version"]=="1.2.1" and wake["version_code"]=="6"
assert wake["synthetic_data_only"] is True and wake["physical_verified"] is False and wake["release_uploaded"] is False and wake["failures"]==[] and wake["captures"]=={}
methods={r["method"]:r for r in wake["results"] if r["method"]!="freshVisualFixture"}
assert set(methods)=={"nativeArchiveGateNeverSamples","nativeWakeAfterActualLockRestoresOnlyWhenAllowed"}
assert all(r["passed"] is True and r["actual_passed"] is True and r["state_errors"]==[] and r["required_missing"]==[] and r["captured"]==["proof.json"] for r in methods.values())
assert all(r["passed"] is True and r["actual_passed"] is True for r in wake["results"])
archive=proof("wake","37.2/V01-native-archive-gate/proof.json","8c4b86df3be1c8602006bc4dedefc4b1d90c61e86312e2c4458de95b12800133")
assert archive["passed"] is True and archive["synthetic_only"] is True and archive["archive_full_sheet_opaque_no_local_recording"] is True
assert archive["archive_records_before"]==archive["archive_records_after"]==6 and archive["archive_draws_before"]==archive["archive_draws_after"]==9
assert all(archive[k] is False for k in ("archive_captured","background_captured","locked_captured"))
gate=proof("wake","37.2/V01-native-wake-gate/proof.json","4410df18620a84410bf8130d70abbf4670bf70fe2a0511f329277221efbd0e39")
assert gate["passed"] is True and gate["synthetic_only"] is True and gate["resumed_optical"] is True
assert gate["sleep_last"]=={"allowed":False,"resumed":False,"interactive":False,"locked":True,"records":6,"draws":8}
assert gate["wake_power_last"]=={"allowed":False,"resumed":False,"interactive":True,"locked":True,"records":6,"draws":8}
unlocked={"allowed":True,"resumed":True,"interactive":True,"locked":False,"records":7,"draws":10}
assert all(gate[k]==unlocked for k in ("wake_keyguard_last","wake_activity_last","wake_permit_last"))
assert all(gate[k] is False for k in ("archive_captured","background_captured","locked_captured"))
middle=proof("middle","37.2/proof.json","399d2987eba5e599f04b424ea738600769c2aeb1c84ca3caad38324689903294")
assert middle["source"]==parent and middle["control"]==specs["middle"][3] and middle["version"]=="1.2.1" and middle["version_code"]=="6"
assert middle["synthetic_data_only"] is True and middle["physical_verified"] is False and middle["release_uploaded"] is False
assert middle["failures"]==["V01-native-safe-gate"]
passed=[r for r in middle["results"] if r["method"]=="middleActiveFilterRetainsExactViewport"]
assert {r["fixture"] for r in passed}=={"U02-middle-filter-standard","U02-middle-filter-compact"}
assert all(r["passed"] is True and r["actual_passed"] is True and r["state_errors"]==[] and r["required_missing"]==[] for r in passed)
for member,digest in (("37.2/U02-middle-filter-standard/middle-active-filter-proof.json","1841bcf19076a867cea64190439c40a38e97942ba983b410b4b75fcecf191291"),("37.2/U02-middle-filter-compact/middle-active-filter-proof.json","4e311022f6188d2e022fae41ac3a8eaca313bb5d27c54dcbff74247841b90099")):
    p=proof("middle",member,digest);assert p["synthetic_only"] is True and p["real_calls"] is False
    assert {r["surface"] for r in p["states"]}=={"journal","contacts"}
    for r in p["states"]:
        assert r["passed"] is True and r["before"]==r["during"]==r["after_first"]==r["after"] and r["row_before"]==r["row_after"]
pause=proof("middle","37.2/V01-native-safe-gate/proof.json","3d41ff143cf8d09a31c201bbdf4bd78d2bbbad1571b957f235ea3d577327ca94")
assert pause["synthetic_only"] is True and pause["failed_stage"]=="wake"
assert pause["background_opaque_no_local_recording"] is True and pause["screen_off_no_local_recording"] is True
for k in ("paused","screen_off"):
    x=pause[k];assert x["allowed"] is False and x["resumed"] is False and x["records_before"]==x["records_after"] and x["draws_before"]==x["draws_after"]
(w/"source-proof-ok").write_text(source+"\n")
print("Exact frozen parent and scoped actual middle, pause/lock, superseding wake/archive evidence accepted; full native sequence and physical acceptance remain OPEN.")

PY
elif [[ "$1" == prepare ]]; then
  [[ "$(cat "$work/source-proof-ok")" == "$source_sha" ]]
  [[ -f "$apk" && ! -L "$apk" ]]
  "$tools/aapt2" dump badging "$apk" > "$work/badging.txt"
  python3 -B - "$apk" "$work" <<'PY'
import json,re,sys,hashlib
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload,require_no_generated_vcs
apk,w=map(Path,sys.argv[1:])
meta=json.loads((apk.parent/"output-metadata.json").read_bytes())
assert meta["applicationId"]=="com.darkline.phone" and meta["variantName"]=="release" and len(meta["elements"])==1
e=meta["elements"][0]
assert e["versionName"]=="1.2.2" and e["versionCode"]==7 and e["filters"]==[] and e["outputFile"]==apk.name
lines=(w/"badging.txt").read_text().splitlines()
p=[x for x in lines if x.startswith("package:")]
assert len(p)==1
f=dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'",p[0]))
assert f["name"]=="com.darkline.phone" and f["versionName"]=="1.2.2" and f["versionCode"]=="7" and not f.get("split")
assert "sdkVersion:'29'" in lines or "minSdkVersion:'29'" in lines
assert "targetSdkVersion:'37'" in lines and not any(x.startswith("application-debuggable") for x in lines)
permissions={m[1] for l in lines if (m:=re.match(r"^\s*uses-permission(?:-sdk-\d+)?:\s+name=['\"]([^'\"]+)['\"]",l))}
forbidden={"SEND_SMS","READ_SMS","WRITE_SMS","RECEIVE_SMS","RECEIVE_MMS","RECEIVE_WAP_PUSH","ACCESS_NOTIFICATION_POLICY","SYSTEM_ALERT_WINDOW","CAPTURE_AUDIO_OUTPUT","FOREGROUND_SERVICE_MICROPHONE","QUERY_ALL_PACKAGES"}
assert not ({"android.permission."+v for v in forbidden}&permissions)
required={"WAKE_LOCK","CALL_PHONE","READ_PHONE_STATE","READ_CALL_LOG","WRITE_CALL_LOG","READ_CONTACTS","WRITE_CONTACTS","POST_NOTIFICATIONS","USE_FULL_SCREEN_INTENT","VIBRATE","NFC","RECORD_AUDIO","CAMERA","INTERNET","ACCESS_NETWORK_STATE","MODIFY_AUDIO_SETTINGS","REQUEST_INSTALL_PACKAGES","RECEIVE_BOOT_COMPLETED"}
assert {"android.permission."+v for v in required}<=permissions
optional={m[1] for l in lines if (m:=re.match(r"^\s*uses-feature-not-required:\s+name=['\"]([^'\"]+)['\"]",l))}
required_features={m[1] for l in lines if (m:=re.match(r"^\s*uses-feature:\s+name=['\"]([^'\"]+)['\"]",l))}
for feature in ("android.hardware.sensor.proximity","android.hardware.nfc","android.hardware.nfc.hce"):
    assert feature in optional and feature not in required_features
u,rows,native=payload(apk);require_no_generated_vcs(rows)
(w/"unsigned-proof.json").write_text(json.dumps({"unsigned":u,"native":native,"rows":rows},sort_keys=True))
print("Release APK metadata, reviewed permissions and universal payload verified before signing.")
PY
  # Exact old source rebuild. No old delivered APK bytes or transport key are sent to CI.
  [[ -f "$old_apk" && ! -L "$old_apk" ]]
  "$tools/aapt2" dump badging "$old_apk" > "$work/old-badging.txt"
  python3 -B - "$old_apk" "$old_receipt" "$work" "$old_source" "$expected_cert" <<'PY'
import hashlib,json,re,sys
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload,require_no_generated_vcs
apk,receipt,w=map(Path,sys.argv[1:4]);source,cert=sys.argv[4:]
r=json.loads(receipt.read_bytes())
assert r["schema"]=="darkline-private-owner-test-envelope-v1" and r["source_commit"]==source and r["application_id"]=="com.darkline.phone"
assert r["version_name"]=="1.2.1" and r["version_code"]==6 and r["signed_apk"]=={"size":31308685,"sha256":"d511b20a23dca70efa1121a34e4fd7bed5f73f3b36cf7f6ee65eb0c65ae082d6"}
assert r["apk_signing_certificate_sha256"]==cert and r["ordinary_owner_signature_verified"] is True and r["public_release_approved"] is False
m=json.loads((apk.parent/"output-metadata.json").read_bytes())
assert m["applicationId"]=="com.darkline.phone" and m["variantName"]=="release" and len(m["elements"])==1
assert m["elements"][0]["versionName"]=="1.2.1" and m["elements"][0]["versionCode"]==6 and m["elements"][0]["filters"]==[] and m["elements"][0]["outputFile"]==apk.name
lines=(w/"old-badging.txt").read_text().splitlines()
p=[l for l in lines if l.startswith("package:")];assert len(p)==1
f=dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'",p[0]))
assert f["name"]=="com.darkline.phone" and f["versionName"]=="1.2.1" and f["versionCode"]=="6" and not f.get("split")
assert "sdkVersion:'29'" in lines or "minSdkVersion:'29'" in lines
assert "targetSdkVersion:'37'" in lines and not any(l.startswith("application-debuggable") for l in lines)
u,rows,native=payload(apk);require_no_generated_vcs(rows)
(w/"old-unsigned-proof.json").write_text(json.dumps({"unsigned":u,"native":native,"rows":rows},sort_keys=True))
print("Exact old source rebuild pre-sign static metadata verified; original delivery receipt pinned separately.")
PY
elif [[ "$1" == sign-and-encrypt ]]; then
  [[ "$(cat "$work/source-proof-ok")" == "$source_sha" && -s "$work/unsigned-proof.json" ]]
  : "${RELEASE_KEYSTORE_B64:?Missing owner key}" "${RELEASE_KEYSTORE_PASSWORD:?Missing owner password}"
  key="$work/key.p12"
  signed="$work/DarkLine-Phone.apk"
  aligned="$work/aligned.tmp"
  old_aligned="$work/old-aligned.tmp"
  old_signed="$work/DarkLine-Phone-1.2.1-rebuilt.apk"
  trap 'rc=$?; rm -f -- "$key" "$aligned" "$old_aligned" "$work/verify.txt" "$work/sign.log" "$work/v2.txt" "$work/old-verify.txt" "$work/old-v2.txt"; if [[ $rc -ne 0 ]]; then rm -f -- "$signed" "$old_signed"; fi' EXIT
  python3 -B - "$apk" "$work/unsigned-proof.json" <<'PY'
import json,sys
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload
apk,proof=map(Path,sys.argv[1:])
u,rows,native=payload(apk)
assert json.loads(proof.read_bytes())=={"unsigned":u,"native":native,"rows":rows}
PY
  printf '%s' "$RELEASE_KEYSTORE_B64" | base64 --decode > "$key"
  chmod 600 "$key"
  unset RELEASE_KEYSTORE_B64
  "$tools/zipalign" -P 16 -f 4 "$apk" "$aligned" > "$work/sign.log" 2>&1 || { echo 'APK alignment failed'; exit 1; }
  "$tools/apksigner" sign --ks "$key" --ks-key-alias darkline-phone --ks-pass env:RELEASE_KEYSTORE_PASSWORD --key-pass env:RELEASE_KEYSTORE_PASSWORD \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$signed" "$aligned" >> "$work/sign.log" 2>&1 || { echo 'Ordinary owner APK signing failed'; exit 1; }
  # Both ordinary signatures occur in this one protected step. No key remains during AVD.
  python3 -B - "$old_apk" "$work/old-unsigned-proof.json" <<'PY'
import json,sys
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload
apk,proof=map(Path,sys.argv[1:]);u,rows,native=payload(apk)
assert json.loads(proof.read_bytes())=={"unsigned":u,"native":native,"rows":rows}
PY
  "$tools/zipalign" -P 16 -f 4 "$old_apk" "$old_aligned" >> "$work/sign.log" 2>&1 || { echo 'Old rebuild alignment failed'; exit 1; }
  "$tools/apksigner" sign --ks "$key" --ks-key-alias darkline-phone --ks-pass env:RELEASE_KEYSTORE_PASSWORD --key-pass env:RELEASE_KEYSTORE_PASSWORD \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$old_signed" "$old_aligned" >> "$work/sign.log" 2>&1 || { echo 'Old ordinary owner signature failed'; exit 1; }
  rm -f -- "$key" "$aligned" "$old_aligned"
  unset RELEASE_KEYSTORE_PASSWORD
  "$tools/apksigner" verify --verbose --print-certs "$signed" > "$work/verify.txt" 2>&1 || { echo 'APK signature verification failed'; exit 1; }
  "$tools/apksigner" verify --min-sdk-version 24 --max-sdk-version 27 --verbose --print-certs "$signed" > "$work/v2.txt" 2>&1 || { echo 'APK v2 verification failed'; exit 1; }
  "$tools/zipalign" -c -P 16 4 "$signed" >/dev/null 2>&1 || { echo 'Signed APK alignment failed'; exit 1; }
  python3 -B - "$signed" "$work" "$expected_cert" <<'PY'
import json,sys,re
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload,require_no_generated_vcs
signed,w=map(Path,sys.argv[1:3]);cert=sys.argv[3]
for name in ("verify.txt","v2.txt"):
    v=(w/name).read_text()
    d=re.findall(r"^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})$",v,re.M)
    assert len(d)==1 and d[0].lower()==cert and "Number of signers: 1" in v
    scheme=3 if name=="verify.txt" else 2
    assert re.search(r"^Verified using v"+str(scheme)+r" scheme .*: true$",v,re.M)
p=json.loads((w/"unsigned-proof.json").read_bytes())
s,rows,native=payload(signed);require_no_generated_vcs(rows)
assert rows==p["rows"] and native==p["native"], "signed payload changed"
(w/"signed-proof.json").write_text(json.dumps(s,sort_keys=True))
print("Exact normal owner certificate, v2/v3, alignment and unchanged APK payload verified.")
PY
  "$tools/apksigner" verify --verbose --print-certs "$old_signed" > "$work/old-verify.txt" 2>&1 || { echo 'Old rebuilt APK signature failed'; exit 1; }
  "$tools/apksigner" verify --min-sdk-version 24 --max-sdk-version 27 --verbose --print-certs "$old_signed" > "$work/old-v2.txt" 2>&1 || { echo 'Old rebuilt v2 failed'; exit 1; }
  "$tools/zipalign" -c -P 16 4 "$old_signed" >/dev/null 2>&1 || { echo 'Old rebuilt alignment failed'; exit 1; }
  python3 -B - "$old_signed" "$old_receipt" "$work" "$old_source" "$expected_cert" <<'PY'
import json,sys,re
from pathlib import Path
sys.path.insert(0,"scripts/release11")
from lean_apk import payload,require_no_generated_vcs
signed,original,w=map(Path,sys.argv[1:4]);source,cert=sys.argv[4:]
for name,scheme in (("old-verify.txt",3),("old-v2.txt",2)):
    v=(w/name).read_text()
    d=re.findall(r"^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})$",v,re.M)
    assert len(d)==1 and d[0].lower()==cert and "Number of signers: 1" in v
    assert re.search(r"^Verified using v"+str(scheme)+r" scheme .*: true$",v,re.M)
u=json.loads((w/"old-unsigned-proof.json").read_bytes())
row,entries,native=payload(signed);require_no_generated_vcs(entries)
assert entries==u["rows"] and native==u["native"]
orig=json.loads(original.read_bytes())
exact=row==orig["signed_apk"]
receipt={"schema":"darkline-private-owner-test-envelope-v1","source_commit":source,"version_name":"1.2.1","version_code":6,"application_id":"com.darkline.phone",
 "signed_apk":row,"apk_signing_certificate_sha256":cert,"ordinary_owner_signature_verified":True,"signed_payload_unchanged":True,
 "v2_verified":True,"v3_verified":True,"zipalign_16k_verified":True,"plaintext_apk_uploaded":False,"public_release_approved":False,
 "rebuilt_same_source":True,"original_old_exact_bytes_match":exact}
(w/"old-rebuilt-receipt.json").write_text(json.dumps(receipt,indent=2,sort_keys=True)+"\n")
print("Old exact delivered bytes reproduced:",str(exact).lower(),"; same-source/owner signature verified; no old plaintext uploaded.")
PY
  cat > "$work/recipient.pem" <<'CERTIFICATE'
-----BEGIN CERTIFICATE-----
MIIETTCCArWgAwIBAgIUK3faJJPwsuDak50Hm6hY7ZHzEIEwDQYJKoZIhvcNAQEL
BQAwNjE0MDIGA1UEAwwrRGFya0xpbmUgUGhvbmUgMS4yLjIgcHJpdmF0ZSB0cmFu
c3BvcnQgb25seTAeFw0yNjEyMzAxMDM1MTBaFw0yNzAxMDExMDM1MTBaMDYxNDAy
BgNVBAMMK0RhcmtMaW5lIFBob25lIDEuMi4yIHByaXZhdGUgdHJhbnNwb3J0IG9u
bHkwggGiMA0GCSqGSIb3DQEBAQUAA4IBjwAwggGKAoIBgQCkdg+JdAqQBmF4utQe
ryZ6QjbxxmKuumhG3CCP8Q9h4qNKB+T/t18Wjz5jk3WfkU87Q3ucbxf0TobU1WxC
bmfBckgJM4Js/DKUtY2CyspvbTq7TlwDEde/wlYfOIG1FidqVnYWToCeZlUMRdPc
3M17ACGnqnaZuJKlTLBoTCK97JFc74znAVg6ssb9HsiD1MxXAfuSCA8wxMbcST7s
xAcHKsbKfFbpOsmRgJhy1fgFKS/Ren4hpCphSI80tpq5nMy9PxKrCUaCvyYoscoO
ilW4MbQV1DP1fcXfIShlvBGUJFVW289N8oBFxt6ZFXQsfGKGyV99SVcGRtbrCpgO
LfOddTvGiDJVu3HX7XrAPDrhWjHKAwTNYHMlmK5VByJn4uzjSDT8lnPzIR/2stZC
HpWHYb9wdeS8+ReYVHzlNdd2tep8MqegsfdZIfUdVHhi67sKU+4RrvOMXc30MbRz
wIE8Shg8u+Cg23QntvHuAuZWGJwpRyt/HKcPly+qo3NSM8kCAwEAAaNTMFEwHQYD
VR0OBBYEFCSdoHnZdp8b4ZvQC6HFAZu+RTx8MB8GA1UdIwQYMBaAFCSdoHnZdp8b
4ZvQC6HFAZu+RTx8MA8GA1UdEwEB/wQFMAMBAf8wDQYJKoZIhvcNAQELBQADggGB
ADMvHouUGPW2zZ/+mfpKD6ST4PoVY9yju153oyyjQQDaE4jO9xwpQqWWKaTn5H73
0B0xFu/O30XYHaDyJOWcHnSsF2ZXu86lO6SabyqQLiGfDGcjXs1ykPs1XIfFpz1M
cCr1H7PZjjbklzmzBXUeXjgh41Ke4yKzoco/qDVreYB4qKgppcr1PArehjXPOlkv
tU5txEFJpl4PUR3/TLb5rd99jDA9ph18s3mJ68oKe/Ii7QQ9IBuwbeMShisP87WF
sJlTClOo0BxsgbleHyWdNuvlHFkrJoQ/kl8GhyDs7H1kicpztGf3N2s433ku7mZ0
33JDUjOqnjCQy25+BZYi0YrcNz3oywXDD821A4Il3ZMETm390/1omeTuwDDSDWUj
zaFaWe2riNZAguZ6gCNgaaS6+7W5jbK5OVNlUjIkkky8LC/9+l698/Z401SF7LVI
RopC9qfnLHXO5Thcu53ClQANJLH/2r2+0mCTyFzwCfQPDnzZ8SvKCnI/TCNCyAB1
vw==
-----END CERTIFICATE-----
CERTIFICATE
  openssl x509 -in "$work/recipient.pem" -checkend 3600 -noout >/dev/null 2>&1 || { echo "Fresh owner-transfer recipient certificate invalid or expiring"; exit 1; }
  openssl cms -encrypt -binary -aes-256-gcm -outform DER -in "$signed" -out "$out/DarkLine-Phone-1.2.2.cms" "$work/recipient.pem"
  openssl x509 -in "$work/recipient.pem" -outform DER > "$work/recipient.der"
  python3 -B - "$signed" "$work" "$out" "$source_sha" "$proof_run" "$proof_digest" "$expected_cert" <<'PY'
import hashlib,json,sys
from pathlib import Path
signed,w,out=map(Path,sys.argv[1:4]);source,run,proof,cert=sys.argv[4:]
def row(p):
    h=hashlib.sha256()
    with p.open("rb") as f:
        while b:=f.read(1024*1024):h.update(b)
    return {"size":p.stat().st_size,"sha256":h.hexdigest()}
s=row(signed);assert s==json.loads((w/"signed-proof.json").read_bytes())
enc=out/"DarkLine-Phone-1.2.2.cms";assert enc.stat().st_size>s["size"]
receipt={"schema":"darkline-private-owner-test-envelope-v1","source_commit":source,"version_name":"1.2.2","version_code":7,"application_id":"com.darkline.phone",
 "engineering_run_id":run,"engineering_artifact_sha256":proof,"reviewed_parent_commit":"393435d9d6af71fba2a05e432e06cd8be35cd573",
 "engineering_scope":"actual middle, pause/lock, superseding wake/archive; full native sequence and physical acceptance OPEN","full_native_sequence_verified":False,"signed_upgrade_status":"pending","signed_upgrade_verified":False,"signed_apk":s,"encrypted_cms":row(enc),
 "recipient_certificate_sha256":row(w/"recipient.der")["sha256"],"apk_signing_certificate_sha256":cert,
 "signed_payload_unchanged":True,"ordinary_owner_signature_verified":True,"v2_verified":True,"v3_verified":True,"zipalign_16k_verified":True,"public_release_approved":False,
 "physical_device_verified":False,"play_protect_cleared":False,"plaintext_apk_uploaded":False}
(out/"owner-test-receipt.json").write_text(json.dumps(receipt,indent=2,sort_keys=True)+"\n")
assert {p.name for p in out.iterdir()}=={"DarkLine-Phone-1.2.2.cms","owner-test-receipt.json"}
print("Encrypted private-transfer envelope and safe digest metadata only; not a release.")
PY
else
  exit 2
fi
