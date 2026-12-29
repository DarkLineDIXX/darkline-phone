#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Private owner test packaging. Never publishes release/tag or shares plaintext APK.
set -euo pipefail
set +x
umask 077
source_sha=a6f02e409c5cd229323b537fe8dc75105496a39e
proof_run=52519465263
proof_artifact=18143664398
proof_digest=5c2b7698d10c5223910f9c0c1bc32041772e44a1669ff406c7d334af20bcbad1
expected_cert=4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415
: "${RUNNER_TEMP:?}" "${GITHUB_WORKSPACE:?}" "${GITHUB_SHA:?}" "${ANDROID_HOME:?}"
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_REPOSITORY:-}" == DarkLineDIXX/darkline-phone &&
   "${GITHUB_REF:-}" == refs/heads/verify/1.2.1-owner-private &&
   "${GITHUB_EVENT_NAME:-}" == push && "$(git rev-parse HEAD)" == "$source_sha" &&
   "$(git -C owner-control rev-parse HEAD)" == "$GITHUB_SHA" ]]
[[ "$(git -C owner-control merge-base "$source_sha" HEAD)" == "$source_sha" ]]
python3 -B - <<'PY'
import subprocess
source="a6f02e409c5cd229323b537fe8dc75105496a39e"
got=set(subprocess.check_output(["git","-C","owner-control","diff","--name-only",source,"HEAD"],text=True).splitlines())
required={".github/workflows/owner121-private-package.yml","scripts/release11/owner121_private_package.sh"}
assert required<=got<=required|{".github/workflows/android.yml"}, "only exact candidate control files"
PY
work="$RUNNER_TEMP/darkline-owner121"
out="$RUNNER_TEMP/darkline-owner121-envelope"
tools="$ANDROID_HOME/build-tools/36.0.0"
apk="$GITHUB_WORKSPACE/app/build/outputs/apk/release/app-release-unsigned.apk"
if [[ "$1" == preflight ]]; then
  : "${GH_TOKEN:?Read-only engineering proof token}"
  [[ ! -e "$work" && ! -e "$out" ]]
  mkdir -m 700 "$work" "$out"
  gh api "repos/$GITHUB_REPOSITORY/actions/runs/$proof_run" > "$work/run.json"
  gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$proof_artifact" > "$work/artifact.json"
  gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$proof_artifact/zip" > "$work/evidence.zip"
  echo "$proof_digest  $work/evidence.zip" | sha256sum -c - >/dev/null
  python3 -B - "$work" "$source_sha" "$proof_run" "$proof_artifact" "$proof_digest" <<'PY'
import json,sys,zipfile
from pathlib import Path,PurePosixPath
w=Path(sys.argv[1]);source,run_id,artifact_id,digest=sys.argv[2:]
run=json.loads((w/"run.json").read_bytes());a=json.loads((w/"artifact.json").read_bytes())
assert str(run["id"])==run_id and run["head_sha"]==source and run["event"]=="push"
assert run["name"]=="Candidate 1.2.1 scoped engineering verification" and run["status"]=="completed" and run["conclusion"]=="success"
assert str(a["id"])==artifact_id and a["name"]=="verification121-engineering-evidence" and a["expired"] is False and a["digest"]=="sha256:"+digest
assert str(a["workflow_run"]["id"])==run_id and a["workflow_run"]["head_sha"]==source
with zipfile.ZipFile(w/"evidence.zip") as z:
    names=[n for n in z.namelist() if PurePosixPath(n).name=="summary.json"]
    assert len(names)==1 and z.getinfo(names[0]).file_size<20_000
    s=json.loads(z.read(names[0]))
assert s["source_commit"]==source and s["all_scoped_checks_passed"] is True
assert s["debug_fixture_only"] is True and s["owner_signature_used"] is False
assert s["release_apk_uploaded"] is False and s["public_release_approved"] is False
assert s["emulator_gsm_ingress_and_cancel_verified"] is True
assert s["actual_jvm_method_count"]+sum(s["actual_runtime_method_counts"].values())==105
(w/"source-proof-ok").write_text(source+"\n")
print("Independent exact engineering proof accepted; 105 checks already passed.")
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
assert e["versionName"]=="1.2.1" and e["versionCode"]==6 and e["filters"]==[] and e["outputFile"]==apk.name
lines=(w/"badging.txt").read_text().splitlines()
p=[x for x in lines if x.startswith("package:")]
assert len(p)==1
f=dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'",p[0]))
assert f["name"]=="com.darkline.phone" and f["versionName"]=="1.2.1" and f["versionCode"]=="6" and not f.get("split")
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
elif [[ "$1" == sign-and-encrypt ]]; then
  [[ "$(cat "$work/source-proof-ok")" == "$source_sha" && -s "$work/unsigned-proof.json" ]]
  : "${RELEASE_KEYSTORE_B64:?Missing owner key}" "${RELEASE_KEYSTORE_PASSWORD:?Missing owner password}"
  key="$work/key.p12"
  signed="$work/DarkLine-Phone.apk"
  aligned="$work/aligned.tmp"
  trap 'rm -f -- "$key" "$aligned" "$signed" "$work/verify.txt" "$work/sign.log" "$work/v2.txt"' EXIT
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
  rm -f -- "$key" "$aligned"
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
  cat > "$work/recipient.pem" <<'CERTIFICATE'
-----BEGIN CERTIFICATE-----
MIIESzCCArOgAwIBAgIUIMFECDCPcIiVNRBZkZzYWxXfNHAwDQYJKoZIhvcNAQEL
BQAwNTEzMDEGA1UEAwwqRGFya0xpbmUgUGhvbmUgMS4yLjEgcHJpdmF0ZSB0ZXN0
IGFydGlmYWN0MB4XDTI2MTIyOTEyNDgwMFoXDTI2MTIzMTEyNDgwMFowNTEzMDEG
A1UEAwwqRGFya0xpbmUgUGhvbmUgMS4yLjEgcHJpdmF0ZSB0ZXN0IGFydGlmYWN0
MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEArZh4CNcI4N4yaTQgGdFE
i496U9K4mRTOtP7swFUHRxVM64aasP7UPVkc14bJ2L+0MiYWcBSBtKdswZChserZ
eOdr3tcqt5nCFz/XpbUDWeyFVINe3cc5PyRpvgkJlnxm3B/UfN5WN9mKqhU4d7mX
jZvFMq3O5VqUTia16L8/EIvvSrVA1x9owUX4asiwJjKG+QOukIRIfi0iiIlDbfvU
4ASg+ePZOtQ6IR7iROKGAdFQNQJPoolLOJ7BHQYO/Ndl2DwVVtAKYomRZ2GoWwd9
osZRuNN6M+/GcsEnA7ztGhQNwy1+I9FFjkkFp6ihwB3JxgDg+Sw7oEWZw6W22ler
MLCj8uT82uLjBtnoHfNn/bw4G01u+6BmRMaYX6MEAfIQhQO71Ry94HOaB/T89l64
m7r6R6Ik7ywCM6usthJZ6cE8nGji+8TxPdNvjw5QQw+Cup9JgJL7ndGL/w1Bz2IV
6A9PZGJlDRVV8pV5SapbQx/2AT3kR3IsakvcjVNr614DAgMBAAGjUzBRMB0GA1Ud
DgQWBBQF3Hi4liYoAllRHYcY8fpnn42prTAfBgNVHSMEGDAWgBQF3Hi4liYoAllR
HYcY8fpnn42prTAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3DQEBCwUAA4IBgQCB
crDuqSytBuYVYkKBdVopJPvEhTni86ZGdoS597cc29X5GAdqWIOvNdrwh6niOyKu
utnokrg3N3RCDyjaWWgVk+jXwtBpAcwHAIb6nsZUlcnhRhpnZkIyBKlZwkutIxNF
JgCbFHomZkJl8alJ9/BK7H9lqOlFLAINefOlYFEa3Sw+80cwI9ZxfqMwzW9EaPUt
PSoUrtU1+wTWNVePdDWQx+BaI80t+J5CrBiRZxfZI2c8P5Mx1Ssjx+HJPl35cQKa
fUns4E4rp8wM1BVF4KanVHVy+N48766gieJZzlAKfe8pLaCK4YXfve+g99RXR0g+
YdiT5vhkftxhtxALKZX2Gd+XJx18hVyOaHhQoZ5qjNRIrv9wJZLupOZjMcpe32zL
iNoW7sPOgaHsDJ2ssdhfMPgqlLBMyKxJ2CgTYoviwlO4S9ByL1DaF4ycyJqVWRQc
fZhJVDBPvaHxqHWIC9Xb0UyIvx4ukdu5G8LeBh5RQ91mwL7qTv8XaryZ+G/Erwg=
-----END CERTIFICATE-----
CERTIFICATE
  openssl cms -encrypt -binary -aes-256-gcm -outform DER -in "$signed" -out "$out/DarkLine-Phone-1.2.1.cms" "$work/recipient.pem"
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
enc=out/"DarkLine-Phone-1.2.1.cms";assert enc.stat().st_size>s["size"]
receipt={"schema":"darkline-private-owner-test-envelope-v1","source_commit":source,"version_name":"1.2.1","version_code":6,"application_id":"com.darkline.phone",
 "engineering_run_id":run,"engineering_artifact_sha256":proof,"signed_apk":s,"encrypted_cms":row(enc),
 "recipient_certificate_sha256":row(w/"recipient.der")["sha256"],"apk_signing_certificate_sha256":cert,
 "signed_payload_unchanged":True,"ordinary_owner_signature_verified":True,"public_release_approved":False,
 "physical_device_verified":False,"play_protect_cleared":False,"plaintext_apk_uploaded":False}
(out/"owner-test-receipt.json").write_text(json.dumps(receipt,indent=2,sort_keys=True)+"\n")
assert {p.name for p in out.iterdir()}=={"DarkLine-Phone-1.2.1.cms","owner-test-receipt.json"}
print("Encrypted private-transfer envelope and safe digest metadata only; not a release.")
PY
else
  exit 2
fi
