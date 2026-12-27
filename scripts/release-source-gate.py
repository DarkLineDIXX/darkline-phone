#!/usr/bin/env python3
"""Fail closed unless a verified full corresponding-source package is present.

A positive audit is a prerequisite, not a substitute for a human license review.
The expected source build/packaging must be integrated before release dispatch.
"""
import argparse
import hashlib
import json
import pathlib
import re
import sys

SHA256 = re.compile(r"[0-9a-f]{64}\Z")
COMMIT = re.compile(r"[0-9a-f]{40}\Z")
FILES = {
    "source_bundle_sha256": "DarkLine-Phone-1.0.0-corresponding-source.tar.gz",
    "notices_sha256": "THIRD_PARTY_NOTICES.txt",
    "provenance_sha256": "sdk-build-provenance.json",
    "sdk_aar_sha256": "linphone-sdk-android-5.5.52-dlp.1.aar",
}

def read_json(path):
    def reject_duplicates(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"duplicate JSON key: {key}")
            result[key] = value
        return result
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=reject_duplicates)

def sha256(path):
    if path.is_symlink() or not path.is_file() or not path.stat().st_size:
        raise ValueError(f"missing/non-regular source-build artifact: {path.name}")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()

def validate_approval(data):
    if data.get("schema") != "darkline-release-source-approval-v1":
        raise ValueError("wrong or missing source approval schema")
    for field in ("source_package_complete", "notices_complete", "codec_rights_reviewed",
                  "rebuild_inputs_verified", "sdk_runtime_bound_to_build", "public_release_approved"):
        if data.get(field) is not True:
            raise ValueError(f"source approval not granted: {field}")
    for field in FILES:
        if not isinstance(data.get(field), str) or not SHA256.fullmatch(data[field]):
            raise ValueError(f"invalid approval digest: {field}")

def validate_package(data, folder, commit):
    if not COMMIT.fullmatch(commit):
        raise ValueError("invalid source build app commit")
    for field, name in FILES.items():
        if sha256(folder / name) != data[field]:
            raise ValueError(f"source-build artifact changed: {name}")
    provenance = read_json(folder / FILES["provenance_sha256"])
    if provenance.get("schema") != "darkline-sdk-build-provenance-v1":
        raise ValueError("wrong/missing full build manifest schema")
    if provenance.get("source_package_complete") is not True:
        raise ValueError("provenance-only report cannot authorize release")
    if provenance.get("app_commit") != commit:
        raise ValueError("source archive corresponds to a different app revision")
    if provenance.get("sdk_coordinate") != "com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1":
        raise ValueError("unapproved SDK coordinate")
    for field in ("source_bundle_sha256", "notices_sha256", "sdk_aar_sha256"):
        if provenance.get(field) != data[field]:
            raise ValueError(f"provenance digest mismatch: {field}")

def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--approval", type=pathlib.Path, required=True)
    parser.add_argument("--check-only", action="store_true")
    parser.add_argument("--source-dir", type=pathlib.Path)
    parser.add_argument("--app-commit")
    args = parser.parse_args(argv)
    try:
        approval = read_json(args.approval)
        validate_approval(approval)
        if not args.check_only:
            if args.source_dir is None or args.app_commit is None:
                raise ValueError("full package validation arguments required")
            validate_package(approval, args.source_dir, args.app_commit)
    except (OSError, ValueError, TypeError, AttributeError) as exc:
        print(f"Release blocked: {exc}", file=sys.stderr)
        return 1
    print("Source approval schema valid" if args.check_only else "Corresponding-source build material hashes and revision verified")
    return 0

if __name__ == "__main__":
    sys.exit(main())
