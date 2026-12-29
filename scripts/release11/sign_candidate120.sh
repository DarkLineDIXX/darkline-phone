#!/usr/bin/env bash
# Sign only in a reviewed, exact verification-only held runner. Never publish.
set -euo pipefail
set +x
[[ $# == 6 ]] || exit 2
metadata=$(realpath "$1");checkout=$(realpath "$2");request=$(realpath "$3")
source_candidate=$(realpath "$4");reports=$(realpath "$5");scratch=$(realpath -m "$6")
: "${SOURCE_SHA:?Exact source}" "${ANDROID_HOME:?SDK tools}" "${RELEASE_KEYSTORE_B64:?Missing owner key}" "${RELEASE_KEYSTORE_PASSWORD:?Missing owner password}"
[[ "${GITHUB_ACTIONS:-}" == true && "${DARKLINE_RELEASE_PROFILE:-}" == 1.2.0 && ! -e "$scratch" ]]
python3 -B - "$request" "$source_candidate" "$reports" "$SOURCE_SHA" "$checkout" <<'PY'
import json,pathlib,sys,os
req,folder,reports=map(pathlib.Path,sys.argv[1:4]);source=sys.argv[4]
sys.path.insert(0,sys.argv[5]+"/scripts/release11")
import held120_candidate_evidence as e
r=e.read(req);p=e.read(folder/"SOURCE-REVIEW-PREVIEW.json");e.validate_source(r,p)
assert r["source_commit"]==source
for api in ("29","34","37.2"):
    e.validate_runtime(r,e.read(reports/f"targeted-runtime-{api}.json"),api)

PY
mkdir -m 700 "$scratch"
tools="$ANDROID_HOME/build-tools/36.0.0"
input=$(python3 -B - "$metadata" "$checkout" <<'PY'
import sys,pathlib
sys.path.insert(0,sys.argv[2]+"/scripts/release11")
from lean_apk import metadata
print(metadata(pathlib.Path(sys.argv[1])).resolve())
PY
)
[[ -f "$input" && ! -L "$input" ]]
key="$scratch/key.p12"
trap 'rm -f -- "$key" "$scratch/aligned.tmp"' EXIT
printf '%s' "$RELEASE_KEYSTORE_B64" | base64 --decode > "$key"
chmod 600 "$key"
unset RELEASE_KEYSTORE_B64
"$tools/zipalign" -P 16 -f 4 "$input" "$scratch/aligned.tmp"
"$tools/apksigner" sign --ks "$key" --ks-key-alias darkline-phone --ks-pass env:RELEASE_KEYSTORE_PASSWORD --key-pass env:RELEASE_KEYSTORE_PASSWORD \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --out "$scratch/DarkLine-Phone.apk" "$scratch/aligned.tmp"
rm -f -- "$key" "$scratch/aligned.tmp"
unset RELEASE_KEYSTORE_PASSWORD
python3 -B "$checkout/scripts/release11/lean_apk.py" --metadata "$metadata" --tools "$tools" --checkout "$checkout" --source "$SOURCE_SHA" --native-origin "$source_candidate/native-origin-proof.json" --signed "$scratch/DarkLine-Phone.apk" --output "$scratch/signed-universal-static-proof.json"
echo 'Actual universal owner-signed static proof passed; APK retained only in the same runner.'
