#!/usr/bin/env python3
"""Reuse only byte-identical publicly documented 1.0 native SDK; never approve a release."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import tarfile

SOURCE = "cd900d80b9c6eaa7dfa5d683993578109c1f4867"
CONTROLS = "36cdbb52ef124612725da94f637d0a1b67afc1b0"
PUBLIC_RELEASE_ID = "500353477"
COORDINATE = "com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1"
AAR = {"size": 201516297, "sha256": "9faa4b4e47cd51a5645ce2423cd2b442931ebe1f48504783ae96f9a9920711f7"}
SOURCE_ARCHIVE = {"size": 53762748, "sha256": "bb4bd4e6ecf6d085ecacd1f23c89a781f8b15c9869b83da443a620236f34ec13"}
PROVENANCE = {"size": 736526, "sha256": "df9f93444900d9be21db4313ca03b2fae20e892cfcfe4cec77b0cd9f516a52ff"}
NOTICES = {"size": 2006034, "sha256": "0fe16c90e5d197e3451838af543e2919d76c5f5e1ac3b5e8146268a15cc1e725"}
MANIFEST_SHA = "b83f0843f21717dec716d0c35ac32ab3c1c797baaaed7017e09974696d6182a2"
RUNTIME_SIG_SHA = "19b6cfdbf683bf3fd50732308f3e7bf911354dd32166595dd8c11410bac73e52"
LOCK_SHA = "4968ec5807d57b23cf9f0234cb28cb6534c960595f62b3bbf89f00bf620b7d54"
SDK_PROOF_SHA = "7513097f15359640c8e61be6e65896f7c33fdc5f03c5695260b28ba500b6dadd"
CERTIFICATE = "4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
NATIVE_INPUT_PATHS = ("scripts/sdk-source", "gradle/wrapper", "gradle/libs.versions.toml",
                      "gradle.properties", "build.gradle.kts", "settings.gradle.kts", "gradlew", "gradlew.bat")
SHA = re.compile(r"[0-9a-f]{64}")
CACHE_KEY = "darkline-sdk-source-verified-v1-" + AAR["sha256"]
METADATA = {"RELEASE-SOURCE-INVENTORY.json": MANIFEST_SHA,
            "RELEASE-RUNTIME-SIGNATURE.json": RUNTIME_SIG_SHA,
            "RELEASE-SOURCE-SUPPLEMENT-LOCK.json": LOCK_SHA,
            "THIRD_PARTY_NOTICES.txt": NOTICES["sha256"]}


def require(ok, label):
    if not ok:
        raise ValueError(label)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def strict_json(raw):
    def pairs(items):
        out = {}
        for key, value in items:
            require(key not in out, "duplicate JSON key")
            out[key] = value
        return out
    return json.loads(raw, object_pairs_hook=pairs,
                      parse_constant=lambda _: (_ for _ in ()).throw(ValueError("invalid JSON constant")))


def row(path):
    require(path.is_file() and not path.is_symlink(), "regular file required")
    with path.open("rb") as inp:
        return {"size": path.stat().st_size, "sha256": hashlib.file_digest(inp, "sha256").hexdigest()}


def check_file(path, expected, label):
    require(row(path) == expected, label + " exact bytes mismatch")


def safe_path(name):
    p = PurePosixPath(name)
    require(name and not p.is_absolute() and str(p) == name and "\\" not in name and
            all(x not in (".", "..") for x in p.parts), "unsafe archive path")
    return p


def safe_tar_member(member, limit=100_000_000):
    safe_path(member.name)
    require(member.isreg() and not member.issparse() and 0 <= member.size <= limit,
            "nonregular or overlimit source member")
    require(member.mode in (0o644, 0o755), "unexpected source mode")


def manifest_rows(raw, expected_sha, expected_source, expected_count):
    require(sha(raw) == expected_sha, "source manifest digest mismatch")
    doc = strict_json(raw)
    require(doc["schema"] == "darkline-corresponding-source-inventory-v1" and
            doc["app_commit"] == expected_source, "source manifest identity")
    out = {}
    for e in doc["files"]:
        require(set(e) == {"path", "mode", "size", "sha256"}, "inventory fields")
        p = safe_path(e["path"])
        require(len(p.parts) > 1 and p.parts[0] in ("app", "cache", "supplement") and
                e["path"] not in out and type(e["size"]) is int and 0 <= e["size"] <= 100_000_000 and
                e["mode"] in (0o644, 0o755) and SHA.fullmatch(e["sha256"]), "source inventory entry")
        out[e["path"]] = e
    require(len(out) == expected_count, "source inventory count")
    require(sum(e["size"] for e in out.values()) <= 350_000_000, "source inventory total size")
    return out, doc


def verify_archive(archive, output=None):
    """Verify pinned complete already-public archive, optionally materialize only app/cache inputs.
    No use of tar extractall. Validate every inventory entry, not merely the extracted subset.
    """
    check_file(archive, SOURCE_ARCHIVE, "published corresponding source")
    if output is not None:
        require(not output.exists() and output.parent.is_dir(), "fresh extraction output required")
    with tarfile.open(archive, "r:gz") as t:
        members = {}
        for m in t:
            safe_tar_member(m)
            require(m.name not in members, "duplicate source archive member")
            members[m.name] = m
        require(len(members) == 8811, "source archive exact member count")
        raw_manifest = t.extractfile(members["RELEASE-SOURCE-INVENTORY.json"]).read()
        rows, doc = manifest_rows(raw_manifest, MANIFEST_SHA, SOURCE, 8807)
        require(doc["source_cache_run_id"] == "52151960393", "source cache identity")
        require(doc["excluded_app_paths"] == {
            "app/gradle/wrapper/gradle-wrapper.jar":
            "Gradle executable wrapper; regenerate from exact official pinned distribution and verify wrapper-validation"
        }, "source archive excluded app paths changed")
        require(set(members) == set(rows) | set(METADATA), "archive inventory mismatch")
        # Validate every file/metadata in archive order; read one file at a time.
        # Files are already pinned source-only approved text, no executable archives extracted.
        if output is not None:
            output.mkdir(mode=0o700)
        for name, member in members.items():
            raw = t.extractfile(member).read()
            if name in METADATA:
                require(sha(raw) == METADATA[name], "published metadata digest mismatch")
                continue
            e = rows[name]
            require(member.mode == e["mode"] and len(raw) == e["size"] and sha(raw) == e["sha256"],
                    "source member digest/mode mismatch")
            # Exact exceptions for source path extensions were reviewed during 1.0 source gate.
            require(b"\x00" not in raw and not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$", raw),
                    "nontext/private-key material in source archive")
            raw.decode("utf-8")
            if output is not None and name.startswith(("app/", "cache/")):
                dest = output.joinpath(*safe_path(name).parts)
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open("xb") as f:
                    f.write(raw)
                dest.chmod(e["mode"])
    return {"source_files": len(rows), "source_archive": SOURCE_ARCHIVE,
            "source_manifest_sha256": MANIFEST_SHA, "source_cache_run_id": doc["source_cache_run_id"]}


def prior_proof(path):
    check_file(path, PROVENANCE, "published SDK provenance")
    p = strict_json(path.read_bytes())
    require(p["app_commit"] == SOURCE and p["release_tag_target_commit"] == CONTROLS and
            p["sdk_coordinate"] == COORDINATE and p["sdk_aar_sha256"] == AAR["sha256"] and
            p["source_bundle_sha256"] == SOURCE_ARCHIVE["sha256"] and p["notices_sha256"] == NOTICES["sha256"] and
            p["inventory_sha256"] == MANIFEST_SHA and p["runtime_signature_sha256"] == RUNTIME_SIG_SHA and
            p["source_supplement_lock_sha256"] == LOCK_SHA and p["signing_certificate_sha256"] == CERTIFICATE,
            "published proof revision/SDK/source identity")
    require(p["signed_release_runtime_verified"] is True and p["signed_apk_payload_verified"] is True and
            p["android_emulator_runtime_verified"] is True and p["clean_archive_rebuild_preflight_verified"] is True and
            p["source_bundle_digest_verified"] is True and p["physical_device_runtime_verified"] is False,
            "published actual evidence scope")
    sdk = p["evidence"]["sdk-build-provenance.json"]
    raw = (json.dumps(sdk, indent=2) + "\n").encode()
    require(sha(raw) == SDK_PROOF_SHA == p["sdk_proof_sha256"] and sdk["coordinate"] == COORDINATE and
            sdk["aar_sha256"] == AAR["sha256"] and sdk["aar_size"] == AAR["size"] and
            sdk["complete_abi_set"] is True and set(sdk["abis"]) == ABIS and set(sdk["native"]) == ABIS and
            sdk["optional_audio_profile"] == "all" and sdk["public_release_approved"] is False,
            "published exact native SDK evidence")
    return sdk


def checked_native_inputs(checkout, current):
    """Changes in native tools/inputs invalidate reuse; use immutable native SDK rebuild instead."""
    require(re.fullmatch(r"[0-9a-f]{40}", current), "current exact commit")
    def git(*args):
        return subprocess.check_output(["git", "-C", str(checkout), *args], text=True, timeout=30).strip()
    require(git("rev-parse", "HEAD") == current, "checkout revision mismatch")
    subprocess.run(["git", "-C", str(checkout), "merge-base", "--is-ancestor", CONTROLS, current], check=True, timeout=30)
    # Both the checked-out and committed tree must match the published controls for native inputs.
    require(git("diff", "--name-only", CONTROLS, "--", *NATIVE_INPUT_PATHS) == "", "native SDK inputs changed")
    require(git("diff", "--cached", "--name-only", "--", *NATIVE_INPUT_PATHS) == "", "staged native SDK inputs changed")
    require(git("ls-files", "--others", "--exclude-standard", "--", *NATIVE_INPUT_PATHS) == "", "untracked native SDK input")
    return current


def make_local_maven(aar, out, sdk, checkout):
    check_file(aar, AAR, "cached source-built SDK AAR")
    path = checkout / "scripts/sdk-source/verify-local-aar.py"
    # Use same tracked verifier/explicit POM constructor as actual 1.0. No cache-provided metadata.
    spec = importlib.util.spec_from_file_location("reviewed_aar", path)
    require(spec and spec.loader, "reviewed AAR verifier unavailable")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.local_maven(aar, out, sdk)
    installed = out / "com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1/linphone-sdk-android-5.5.52-dlp.1.aar"
    check_file(installed, AAR, "installed local SDK AAR")
    # Every byte, including JNI closure and generated Java resources, is identical to the actually verified SDK.
    return row(installed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, required=True)
    parser.add_argument("--provenance", type=Path, required=True)
    parser.add_argument("--notices", type=Path, required=True)
    parser.add_argument("--checkout", type=Path, required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--extract", type=Path)
    parser.add_argument("--aar", type=Path)
    parser.add_argument("--local-maven", type=Path)
    parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    require((args.aar is None) == (args.local_maven is None), "AAR and local Maven must be paired")
    require(not args.receipt.exists(), "fresh receipt required")
    checked_native_inputs(args.checkout, args.commit)
    check_file(args.notices, NOTICES, "published original notices")
    sdk = prior_proof(args.provenance)
    source = verify_archive(args.archive, args.extract)
    used = make_local_maven(args.aar, args.local_maven, sdk, args.checkout) if args.aar else None
    proof = {"schema": "darkline-immutable-sdk-reuse-v1", "app_commit": args.commit,
             "native_source_commit": SOURCE, "reviewed_controls_commit": CONTROLS,
             "published_sdk_release_id": PUBLIC_RELEASE_ID, "native_inputs_unchanged": True,
             "source": source, "public_reference_provenance": PROVENANCE, "public_reference_notices": NOTICES,
             "sdk_coordinate": COORDINATE, "sdk_expected": AAR, "sdk_proof_sha256": SDK_PROOF_SHA,
             "abis": sorted(ABIS), "cache_key": CACHE_KEY, "verified_local_maven_aar": used,
             "cache_bytes_verified": used is not None, "sdk_rebuild_performed_in_this_step": False,
             "current_app_runtime_verified": False, "current_source_package_complete": False,
             "publication_authorized": False, "public_release_approved": False}
    args.receipt.write_text(json.dumps(proof, indent=2) + "\n", encoding="utf-8")
    print("Exact audited SDK reuse input verified; AAR locally installed:", used is not None)


if __name__ == "__main__":
    main()
