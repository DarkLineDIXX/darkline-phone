#!/usr/bin/env bash
# Sign only in a reviewed, exact verification-only held runner. Never publish.
set -euo pipefail
set +x
[[ $# == 6 ]] || exit 2
metadata=$(realpath "$1");checkout=$(realpath "$2");request=$(realpath "$3")
source_candidate=$(realpath "$4");reports=$(realpath "$5");scratch=$(realpath -m "$6")
: "${SOURCE_SHA:?Exact source}" "${ANDROID_HOME:?SDK tools}" "${RELEASE_KEYSTORE_B64:?Missing owner key}" "${RELEASE_KEYSTORE_PASSWORD:?Missing owner password}"
[[ "${GITHUB_ACTIONS:-}" == true && "${DARKLINE_RELEASE_PROFILE:-}" == 1.1.1 && ! -e "$scratch" ]]
python3 -B - "$request" "$source_candidate" "$reports" "$SOURCE_SHA" <<'PY'
import json,pathlib,sys
req,folder,reports=map(pathlib.Path,sys.argv[1:4]);source=sys.argv[4]
r=json.loads(req.read_text());p=json.loads((folder/"SOURCE-REVIEW-PREVIEW.json").read_text());c=json.loads((reports/"clean-rebuild-proof.json").read_text())
assert r["schema"]=="darkline-1.1.1-lean-held-verification-request-v1" and r["source_commit"]==source
assert r["legal_documents_release_reviewed"] is True and r["diagnostics_policy_version"]=="DP-DIAG-6" and r["legal_notice_revision"]==1
assert p["release_version"]==c["release_version"]=="1.1.1" and p["release_version_code"]==c["release_version_code"]==3
assert r["source_reviewed_after_actual_engineering"] is True and r["verification_signing_authorized"] is True and r["verification_only"] is True
assert r["public_release_approved"] is False and r["launch_stable_release"] is False and r["publication_authorized"] is False
assert p["app_commit"]==c["app_commit"]==source and p["source_archive"]==c["source_archive"]==r["source_archive"] and p["metadata_sha256"]==r["metadata_sha256"]
assert p["native_sdk_compiled_or_reused"] is False and p["actual_native_count"]==4 and p["deterministic_two_archives_verified"] is True and p["independent_archive_reopened"] is True
assert c["actual_archive_only_offline_build"] is True and c["exact_zip_entry_payload_reproduced"] is True and c["generated_vcs_metadata_absent_in_both"] is True and c["exact_runtime_graph_and_selected_bytes_reproduced"] is True
for api in ("29","37.2"):
 q=json.loads((reports/"runtime"/api/"runtime-acceptance.json").read_text())
 assert q["source_commit"]==source and q["actual_baseline_diagnostics_privacy_passed"] is True and q["actual_ui_four_variants_passed"] is True and q["actual_backup_process_death_passed"] is True
 assert q["actual_legacy_archive_migration_passed"] is True and q["actual_archived_message_state_migration_passed"] is True and q["actual_legal_acknowledgement_ui_passed"] is True and q["public_release_approved"] is False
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
