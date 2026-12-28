#!/usr/bin/env python3
"""Verify actual signed release APK metadata and both v2/v3 blocks, without keys.
API24–27 is only a verifier range for the v2 block; manifest support remains API29.
See AOSP aapt2 d228691c8c4e and apksig ApkVerifier.java (v3 preference on P+).
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


def require(test, message):
    if not test:
        raise ValueError(message)


def parse_badging(text):
    package = [line for line in text.splitlines() if line.startswith("package:")]
    require(len(package) == 1, "Badging package record missing or duplicate")
    fields = {}
    for key, value in re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'", package[0]):
        require(key not in fields, "Duplicate package field")
        fields[key] = value
    expected = {"name": "com.darkline.phone", "versionCode": "1", "versionName": "1.0.0"}
    require(all(fields.get(k) == v for k, v in expected.items()), "Badging package/version mismatch")
    sdk = [line for line in text.splitlines() if re.match(r"^(?:minSdkVersion|sdkVersion)\s*:", line)]
    require(len(sdk) == 1 and re.fullmatch(r"(?:minSdkVersion|sdkVersion):'29'", sdk[0]),
            "Badging minimum SDK missing, duplicate or not 29")
    return {"application_id": fields["name"], "version_code": 1, "version_name": fields["versionName"], "min_sdk": 29}


def parse_verification(text, scheme):
    require(scheme in (2, 3), "Unsupported verifier scheme")
    require(text.splitlines().count("Verifies") == 1, "APK verification result not successful")
    counts = re.findall(r"^Number of signers: (.+)$", text, re.M)
    require(counts == ["1"], "APK signer count not exactly one")
    certs = re.findall(r"^Signer #([0-9]+) certificate SHA-256 digest: (.+)$", text, re.M)
    require(len(certs) == 1 and certs[0][0] == "1" and re.fullmatch(r"[a-fA-F0-9]{64}", certs[0][1]),
            "APK signer SHA-256 missing, duplicate or malformed")
    matches = re.findall(rf"^Verified using v{scheme} scheme \(APK Signature Scheme v{scheme}\): (.+)$", text, re.M)
    require(matches == ["true"], f"APK v{scheme} signature failed or was not verified")
    return certs[0][1].lower()


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def tool_output(stage, args):
    # Capture rather than render raw tool output, which can contain APK-controlled text.
    print(f"Signed APK toolchain check: {stage}", file=sys.stderr, flush=True)
    result = subprocess.run([str(a) for a in args], capture_output=True, encoding="utf-8", check=False)
    require(result.returncode == 0, f"{stage} tool exited {result.returncode}")
    return result.stdout


def verify(tool, apk, expected):
    require(re.fullmatch(r"[a-f0-9]{64}", expected) is not None, "Expected certificate SHA-256 malformed")
    require(apk.is_file() and not apk.is_symlink() and apk.stat().st_size > 0, "Signed APK missing")
    before = digest(apk)
    meta = parse_badging(tool_output("actual manifest package/version/minSdk", [tool/"aapt2", "dump", "badging", apk]))
    print("Signed APK manifest verified: com.darkline.phone 1.0.0 (1), minimum API29", file=sys.stderr)
    normal = parse_verification(tool_output("v3 actual manifest platform range", [tool/"apksigner", "verify", "--verbose", "--print-certs", apk]), 3)
    require(normal == expected, "V3 signer certificate does not match reviewed signing certificate")
    # ApkVerifier checks v3 on API28+ and only checks v2 if the selected range
    # includes API24–27 or no newer block. Force the v2-only cryptographic check.
    legacy = parse_verification(tool_output("v2 block only (verification range API24–27)", [tool/"apksigner", "verify", "--min-sdk-version", "24", "--max-sdk-version", "27", "--verbose", "--print-certs", apk]), 2)
    require(legacy == expected == normal, "V2 signer certificate does not match V3/reviewed certificate")
    tool_output("16 KiB native library zip alignment", [tool/"zipalign", "-c", "-P", "16", "4", apk])
    require(digest(apk) == before, "Signed APK changed during toolchain verification")
    return {"schema": "darkline-signed-apk-toolchain-proof-v1", **meta,
            "signed_apk_sha256": before, "signed_apk_size": apk.stat().st_size,
            "signing_certificate_sha256": normal,
            "normal_manifest_range_v3_verified": True,
            "v2_block_verification_range": [24, 27],
            "v2_block_verified": True, "v2_v3_certificates_match": True,
            "zipalign_16k_verified": True, "api24_27_runtime_verified": False,
            "public_release_approved": False, "publication_authorized": False}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--tools", type=Path, required=True)
    p.add_argument("--apk", type=Path, required=True)
    p.add_argument("--expected-certificate", required=True)
    p.add_argument("--out", type=Path, required=True)
    a = p.parse_args()
    try:
        proof = verify(a.tools, a.apk, a.expected_certificate)
        with a.out.open("x", encoding="utf-8") as f:
            json.dump(proof, f, indent=2)
            f.write("\n")
        print("Signed APK toolchain proof: manifest API29; v3 normal range + v2 block; exact certificate; 16 KiB alignment", file=sys.stderr)
        print(proof["signing_certificate_sha256"])
    except (ValueError, OSError, UnicodeError) as e:
        # Values are fixed diagnostic labels, or OSError subclasses (no private paths).
        print(f"Signed APK toolchain proof failed closed: {e if type(e) is ValueError else type(e).__name__}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
