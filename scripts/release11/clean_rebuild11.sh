#!/usr/bin/env bash
# Rebuild actual 1.1 application from verified corresponding-source candidate in fresh directory.
# Reuse only exact byte-verified native SDK AAR; no signed APK or publication.
set -euo pipefail
[[ $# == 6 ]] || { echo 'usage: clean_rebuild11.sh CANDIDATE_DIR CURRENT_CHECKOUT PRIOR_PROVENANCE ORIGINAL_SPLIT_PROOF LOCAL_MAVEN OUTPUT' >&2; exit 2; }
candidate=$(realpath "$1"); checkout=$(realpath "$2"); prior=$(realpath "$3")
original=$(realpath "$4");repo=$(realpath "$5");out=$(realpath -m "$6")
[[ ! -e "$out" ]]
mkdir -p "$out"
work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/clean-11.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
python3 -B - "$candidate" "$work" "$checkout" <<'PY'
import hashlib,json,pathlib,sys,tarfile
from pathlib import PurePosixPath
candidate,work,ref=map(pathlib.Path,sys.argv[1:])
p=json.loads((candidate/"SOURCE-REVIEW-PREVIEW.json").read_text())
assert p["schema"]=="darkline-1.1-source-candidate-review-v1" and p["actual_source_archive_deterministic_rebuild"] is True and p["public_release_approved"] is False
archive=candidate/"DarkLine-Phone-1.1.0-corresponding-source-CANDIDATE.tar.gz"
def row(f):
    with f.open("rb") as a:return {"size":f.stat().st_size,"sha256":hashlib.file_digest(a,"sha256").hexdigest()}
assert row(archive)==p["source_archive"]
manifest=(candidate/"RELEASE-SOURCE-INVENTORY.json").read_bytes()
assert hashlib.sha256(manifest).hexdigest()==p["inventory_sha256"]
m=json.loads(manifest); assert m["app_commit"]==p["app_commit"] and m["source_package_complete"] is False
rows={e["path"]:e for e in m["files"] if e["path"].startswith("app/")}
assert len(rows)==p["fresh_app_files"]
seen=set()
with tarfile.open(archive,"r:gz") as t:
    for entry in t:
        if not entry.name.startswith("app/"):continue
        q=PurePosixPath(entry.name);assert q.parts[0]=="app" and q.as_posix()==entry.name and len(q.parts)>1 and ".." not in q.parts
        assert entry.isreg() and not entry.issparse() and entry.name in rows and entry.name not in seen and entry.size<=100_000_000
        e=rows[entry.name];b=t.extractfile(entry).read();assert entry.mode==e["mode"] and len(b)==e["size"] and hashlib.sha256(b).hexdigest()==e["sha256"]
        dest=work.joinpath(*q.parts[1:]);dest.parent.mkdir(parents=True,exist_ok=True)
        with dest.open("xb") as f:f.write(b)
        dest.chmod(e["mode"]);seen.add(entry.name)
assert seen==set(rows)
wrapper=ref/"gradle/wrapper/gradle-wrapper.jar";b=wrapper.read_bytes()
assert hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()=="b1b8ef56b44f16b14dc800fa8103a6d89abb526f"
dest=work/"gradle/wrapper/gradle-wrapper.jar";assert not dest.exists();dest.write_bytes(b)
PY
source_commit=$(git -C "$checkout" rev-parse HEAD)
cd "$work"
sha=9faa4b4e47cd51a5645ce2423cd2b442931ebe1f48504783ae96f9a9920711f7
./gradlew --offline --no-daemon \
  -PdarklineSdkRepo="$repo" -PdarklineSdkAarSha256="$sha" -PdarklineRequireSourceSdk=true \
  -PdarklineSplitApks=true :app:assembleRelease
python3 -B "$checkout/scripts/release11/verify_abi_apks.py" --metadata app/build/outputs/apk/release/output-metadata.json \
  --prior-provenance "$prior" --tools "$ANDROID_HOME/build-tools/36.0.0" --checkout "$checkout" --commit "$source_commit" --output "$out/clean-abi-static-proof.json"
python3 -B - "$original" "$out" "$candidate" <<'PY'
import hashlib,json,pathlib,sys
old,out,candidate=map(pathlib.Path,sys.argv[1:]);a=json.loads(old.read_text());b=json.loads((out/"clean-abi-static-proof.json").read_text())
c=json.loads((candidate/"SOURCE-REVIEW-PREVIEW.json").read_text())
assert a["app_commit"]==b["app_commit"]==c["app_commit"] and a["sdk_aar"]==b["sdk_aar"] and a["common_dex_assets_sha256"]==b["common_dex_assets_sha256"]
assert set(a["abi_outputs"])==set(b["abi_outputs"])=={"arm64-v8a","armeabi-v7a","x86","x86_64"}
same={}
for abi,x in a["abi_outputs"].items():
    y=b["abi_outputs"][abi];assert x["metadata"]==y["metadata"] and x["native"]==y["native"]
    same[abi]=x["unsigned"]==y["unsigned"]
p={"schema":"darkline-1.1-clean-source-app-rebuild-v1","app_commit":c["app_commit"],"native_source_commit":c["native_source_commit"],
   "source_archive":c["source_archive"],"sdk_aar":b["sdk_aar"],"actual_clean_offline_app_rebuild":True,
   "actual_four_abi_static_rebuild_verified":True,"same_dex_and_runtime_asset_bytes":True,"same_native_bytes":True,
   "unsigned_apk_byte_identical_by_abi":same,"clean_rebuilt_abi_proof_sha256":hashlib.sha256((out/"clean-abi-static-proof.json").read_bytes()).hexdigest(),
   "original_abi_proof_sha256":hashlib.sha256(old.read_bytes()).hexdigest(),
   "signed_release_runtime_verified":False,"physical_device_runtime_verified":False,"source_package_complete":False,"public_release_approved":False,"publication_authorized":False}
(out/"clean-rebuild-proof.json").write_text(json.dumps(p,indent=2)+"\n")
PY
