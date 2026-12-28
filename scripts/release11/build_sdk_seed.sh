#!/usr/bin/env bash
# Explicit one-time exact public SDK cache population only; no app build/sign/publish.
set -euo pipefail
[[ $# == 4 ]] || { echo 'usage: build_sdk_seed.sh SOURCE_ROOT EXTRACTED_SOURCE CACHE_AAR REPORTS' >&2; exit 2; }
source_root=$(realpath "$1")
extracted=$(realpath "$2")
cache_aar=$(realpath -m "$3")
reports=$(realpath -m "$4")
[[ "$(git -C "$source_root" rev-parse HEAD)" == cd900d80b9c6eaa7dfa5d683993578109c1f4867 ]]
[[ -d "$extracted/cache" && -d "$extracted/app" && ! -e "$cache_aar" && ! -e "$reports" ]]
cd "$source_root"
# The separately verified archive contains every tracked source file except the
# exact public Gradle executable wrapper. Use the Git checkout of that immutable
# revision at the same workspace-relative location as actual 1.0 native builds.
python3 -B - "$extracted/app" <<'PY'
import pathlib,subprocess,sys,hashlib
arch=pathlib.Path(sys.argv[1]);root=pathlib.Path.cwd()
from_archive={str(p.relative_to(arch)) for p in arch.rglob("*") if p.is_file()}
tracked=set(subprocess.check_output(["git","ls-files","-z"]).decode().rstrip("\0").split("\0"))
assert tracked==from_archive|{"gradle/wrapper/gradle-wrapper.jar"} and len(from_archive)==354, "exact archive app source inventory"
for n in from_archive:
    a,b=arch/n,root/n
    assert b.is_file() and not b.is_symlink() and a.read_bytes()==b.read_bytes(),"source checkout differs from published archive: "+n
assert subprocess.check_output(["git","hash-object","gradle/wrapper/gradle-wrapper.jar"],text=True).strip()=="b1b8ef56b44f16b14dc800fa8103a6d89abb526f","exact published wrapper Git blob"
PY
[[ ! -e reviewed-source-cache && ! -e sdk-matrix-source && ! -e sdk-matrix && ! -e engineering-reports ]]
mkdir -p "$reports" "$(dirname "$cache_aar")"
mv -- "$extracted/cache" reviewed-source-cache
export PYTHONDONTWRITEBYTECODE=1
python3 -B scripts/sdk-source/assemble-locked-native.py --cache reviewed-source-cache --stage sdk-matrix-source
python3 -B scripts/sdk-source/stage-optional-audio.py --cache reviewed-source-cache --features aaudio webrtc rnnoise --stage sdk-matrix-source
echo '8eb22925bdd32f87c517bfff46475bca7df9a978482604c25dc6360fdc695f92  sdk-matrix-source/darkline-assembly-provenance.json' | sha256sum -c -
echo '044ee97afdbac3db507ff44c178f17b3dd275898bf143af2f8db2ca75c6b85c1  sdk-matrix-source/darkline-optional-audio-provenance.json' | sha256sum -c -
bash scripts/sdk-source/build-host-grammars.sh sdk-matrix-source "$RUNNER_TEMP/darkline-host-grammar"
echo 'ab4f093f275901b17617b76f3cb049c8a9caffabadf75db32dc1614d0399358d  sdk-matrix-source/darkline-grammar-provenance.json' | sha256sum -c -
bash scripts/sdk-source/apply-maintained-sdk-patches.sh sdk-matrix-source
mkdir -p engineering-reports/native sdk-matrix/build sdk-matrix/install
python3 -B scripts/sdk-source/native-source-inventory.py --source sdk-matrix-source --record engineering-reports/patched-source-inventory.json
echo '50597d7dbcc3948ae16c37231be6617edfc64b0d2b4faf6c31f60a1bbf203db3  engineering-reports/patched-source-inventory.json' | sha256sum -c -
# Native CMake runs offline with the same inputs and controls used by 1.0.
(
  export HTTP_PROXY=http://127.0.0.1:9 HTTPS_PROXY=http://127.0.0.1:9 ALL_PROXY=http://127.0.0.1:9
  export http_proxy="$HTTP_PROXY" https_proxy="$HTTPS_PROXY" all_proxy="$ALL_PROXY" NO_PROXY= no_proxy=
  export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=protocol.allow GIT_CONFIG_VALUE_0=never
  for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    bash scripts/sdk-source/configure-android-abi.sh "$abi" sdk-matrix-source "sdk-matrix/build/$abi" "sdk-matrix/install/$abi"
    cmake --build "sdk-matrix/build/$abi" --parallel 4 --target install 2>&1 | tee "sdk-matrix/build/$abi/native-build.log"
    test -s "sdk-matrix/build/$abi/install_manifest.txt"
    python3 -B scripts/sdk-source/native-source-inventory.py --source sdk-matrix-source --check engineering-reports/patched-source-inventory.json
    mkdir "engineering-reports/native/$abi"
    python3 -B scripts/sdk-source/attest-optional-audio.py --profile all --abi "$abi" \
      --source sdk-matrix-source --build "sdk-matrix/build/$abi" --install "sdk-matrix/install/$abi" \
      --ndk "$ANDROID_NDK_HOME" --source-sha cd900d80b9c6eaa7dfa5d683993578109c1f4867 --source-run-id 52151960393 \
      --output "engineering-reports/native/$abi/optional-audio-native-attestation.json"
    cp "sdk-matrix/build/$abi/"{CMakeCache.txt,install_manifest.txt} "engineering-reports/native/$abi/"
    rm -rf -- "sdk-matrix/build/$abi"
  done
)
args=()
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  args+=(--install "$abi=sdk-matrix/install/$abi")
  args+=(--install-manifest "$abi=engineering-reports/native/$abi/install_manifest.txt")
  args+=(--build-cache "$abi=engineering-reports/native/$abi/CMakeCache.txt")
done
python3 -B scripts/sdk-source/prepare-local-aar.py --source sdk-matrix-source --ndk "$ANDROID_NDK_HOME" \
  --output sdk-matrix/local-aar-stage "${args[@]}"
stage="$PWD/sdk-matrix/local-aar-stage"
./gradlew --no-daemon -p "$stage" assembleRelease
./gradlew --offline --no-daemon -p "$stage" --rerun-tasks assembleRelease
aar="$stage/build/outputs/aar/linphone-sdk-android-dlp-release.aar"
test -s "$aar"
python3 -B scripts/sdk-source/verify-local-aar.py --aar "$aar" --stage-provenance "$stage/darkline-aar-stage-provenance.json" \
  --proof "$reports/seed-sdk-proof.json"
[[ "$(stat -c%s "$aar")" == 201516297 ]]
echo "9faa4b4e47cd51a5645ce2423cd2b442931ebe1f48504783ae96f9a9920711f7  $aar" | sha256sum -c -
# A mismatch is never a new trusted digest. Requires new independent SDK audit/release.
cp -- "$aar" "$cache_aar"
echo "9faa4b4e47cd51a5645ce2423cd2b442931ebe1f48504783ae96f9a9920711f7  $cache_aar" | sha256sum -c -
python3 -B - "$reports" <<'PY'
import pathlib,json,sys,hashlib
p=pathlib.Path(sys.argv[1]);s=json.loads((p/"seed-sdk-proof.json").read_text())
assert s["complete_abi_set"] and set(s["abis"])=={"arm64-v8a","armeabi-v7a","x86","x86_64"}
assert s["optional_audio_profile"]=="all" and s["aar_sha256"]=="9faa4b4e47cd51a5645ce2423cd2b442931ebe1f48504783ae96f9a9920711f7"
r={"schema":"darkline-public-sdk-cache-seed-v1","actual_native_rebuild":True,"identical_to_independently_verified_public_sdk_bytes":True,
   "aar_sha256":s["aar_sha256"],"aar_size":s["aar_size"],"sdk_proof_sha256":hashlib.sha256((p/"seed-sdk-proof.json").read_bytes()).hexdigest(),
   "cache_source_commit":"cd900d80b9c6eaa7dfa5d683993578109c1f4867","current_app_runtime_verified":False,
   "publication_authorized":False,"public_release_approved":False}
(p/"seed-receipt.json").write_text(json.dumps(r,indent=2)+"\n")
PY
