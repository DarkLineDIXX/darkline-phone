#!/usr/bin/env bash
# Exact reviewed build-only patches for maintained source SDK, no external fetch.
set -euo pipefail
[[ $# == 1 ]] || { echo 'usage: apply-maintained-sdk-patches.sh SOURCE_STAGE' >&2; exit 2; }
s="$(realpath "$1")"; d="$(cd "$(dirname "$0")" && pwd)"
[[ -f "$s/darkline-assembly-provenance.json" && -f "$s/darkline-grammar-provenance.json" ]]
apply() {
  local root="$1" name="$2"
  test -f "$d/$name"
  patch --batch --forward --fuzz=0 --dry-run -p1 -d "$root" -i "$d/$name"
  patch --batch --forward --fuzz=0 -p1 -d "$root" -i "$d/$name"
}
# XML helper verifies original ExternalDependencies.cmake before Opus changes it.
python3 -B "$d/apply-libxml2-sdk-target.py" "$s"
for name in sdk-source-only-configure.patch liblinphone-asset-free-ringback.patch liblinphone-local-aar-packaging.patch liblinphone-java-no-provisioning-doc.patch mediastreamer-ortp-no-video.patch mediastreamer-android-stdbool.patch opus-1.6.1-sdk-integration.patch opus-1.6.1-no-dnn-arm.patch; do
  apply "$s" "$name"
done
apply "$s/external/srtp" srtp-mbedtls-in-tree.patch
apply "$s/external/decaf" decaf-clang21-zero-length-sentinel.patch
