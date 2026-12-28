#!/usr/bin/env python3
"""Verify four standalone ABI APKs, native/source identity and optional actual signatures.
Produces text evidence only; never a runtime claim or publication authorization.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path, PurePosixPath
import re
import stat
import struct
import zipfile
import sdk_reuse as sdk

ABIS = sdk.ABIS
MACHINES = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
VERSION = "1.1.0"
VERSION_CODE = 2
PACKAGE = "com.darkline.phone"
MAX_APK = 220 * 1024 * 1024
NAMES = {abi: f"DarkLine-Phone-{abi}.apk" for abi in ABIS}
MEDIA = {".wav", ".mp3", ".ogg", ".flac", ".m4a", ".aac", ".amr", ".mid", ".midi", ".mp4", ".mkv", ".webm"}
DEX = re.compile(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex")


def require(ok, label):
    if not ok:
        raise ValueError(label)


def safe_name(name):
    p = PurePosixPath(name.rstrip("/"))
    require(name and not p.is_absolute() and str(p) == name.rstrip("/") and
            "\\" not in name and all(x not in (".", "..") for x in p.parts), "unsafe APK entry")
    require(p.suffix.lower() not in MEDIA, "unexpected media APK entry")
    return p


def parse_metadata(meta):
    d = sdk.strict_json(meta.read_bytes())
    require(d.get("applicationId") == PACKAGE and d.get("variantName") == "release" and
            d.get("artifactType", {}).get("type") == "APK", "AGP release APK metadata identity")
    require(type(d.get("elements")) is list and len(d["elements"]) == 4, "exactly four APK metadata elements")
    outputs = {}
    for e in d["elements"]:
        f = e.get("filters")
        require(type(f) is list and len(f) == 1 and f[0].get("filterType") == "ABI", "not a standalone single-ABI output")
        abi = f[0].get("value")
        n = e.get("outputFile")
        require(abi in ABIS and abi not in outputs and type(n) is str and
                re.fullmatch(r"[A-Za-z0-9._-]+\.apk", n) and e.get("versionCode") == VERSION_CODE and
                e.get("versionName") == VERSION, "AGP ABI or version")
        p = meta.parent / n
        require(p.is_file() and not p.is_symlink(), "AGP APK file missing")
        outputs[abi] = p
    require(set(outputs) == ABIS and len(set(outputs.values())) == 4 and
            set(meta.parent.glob("*.apk")) == set(outputs.values()), "extra or missing APK output")
    return outputs


def parse_badging(text, abi):
    lines = text.splitlines()
    package = [l for l in lines if l.startswith("package:")]
    require(len(package) == 1, "badging missing/duplicate package")
    fields = {}
    for k, v in re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'", package[0]):
        require(k not in fields, "duplicate badging field")
        fields[k] = v
    require({k: fields.get(k) for k in ("name", "versionCode", "versionName")} ==
            {"name": PACKAGE, "versionCode": str(VERSION_CODE), "versionName": VERSION},
            "actual APK package/version identity")
    require(not fields.get("split") and not any(l.startswith("uses-split:") for l in lines),
            "requires another split APK; expected standalone install")
    minimum = [l for l in lines if re.match(r"^(?:minSdkVersion|sdkVersion)\s*:", l)]
    require(len(minimum) == 1 and re.fullmatch(r"(?:minSdkVersion|sdkVersion):'29'", minimum[0]),
            "actual minimum SDK mismatch")
    native = [l for l in lines if l.startswith("native-code:")]
    require(len(native) == 1 and re.findall(r"'([^']*)'", native[0]) == [abi], "badging ABI mismatch")
    return {"application_id": PACKAGE, "version_code": VERSION_CODE, "version_name": VERSION, "min_sdk": 29, "abi": abi}


def exact_native(provenance, abi):
    p = sdk.strict_json(provenance.read_bytes())
    # prior_proof authenticates the exact provenance bytes before use.
    sdk.prior_proof(provenance)
    original = p["evidence"]["apk-library-inventory.json"]["native_libraries"]
    require(len(original) == 40 and {n.split("/")[0] for n in original} == ABIS, "prior full native inventory")
    return {f"lib/{n}": {"size": x["size"], "sha256": x["sha256"]}
            for n, x in original.items() if n.startswith(abi + "/")}


def elf_identity(raw, abi):
    require(len(raw) >= 20 and raw[:4] == b"\x7fELF" and raw[5] == 1 and raw[6] == 1,
            "invalid or non-little-endian ELF")
    require((raw[4], struct.unpack_from("<H", raw, 18)[0]) == MACHINES[abi], "ELF class/machine mismatch")


def apk_payload(apk, abi, expected_native):
    require(sdk.row(apk)["size"] <= MAX_APK, "APK exceeds existing updater limit")
    rows = {}
    native = {}
    files = set()
    total = 0
    with zipfile.ZipFile(apk) as z:
        for info in z.infolist():
            name = info.filename
            safe_name(name)
            require(name not in files and not info.flag_bits & 1 and
                    not stat.S_ISLNK(info.external_attr >> 16), "duplicate/encrypted/symlink APK entry")
            files.add(name)
            if info.is_dir():
                continue
            total += info.file_size
            require(total <= 800_000_000 and info.file_size <= 220_000_000, "APK expansion limit")
            with z.open(info) as f:
                prefix = f.read(64)
                h = hashlib.sha256(prefix)
                n = len(prefix)
                while chunk := f.read(1024 * 1024):
                    h.update(chunk); n += len(chunk)
            require(n == info.file_size, "APK decompressed size mismatch")
            rows[name] = {"size": n, "sha256": h.hexdigest()}
            if name.startswith("lib/"):
                p = PurePosixPath(name)
                require(len(p.parts) == 3 and p.parts[1] == abi and p.suffix == ".so", "extra/other ABI lib")
                elf_identity(prefix, abi)
                native[name] = rows[name]
            elif name.endswith(".so"):
                raise ValueError("unexpected shared library path")
    require(native == expected_native and len(native) == 10,
            "ABI native closure differs from pinned exact already-reviewed source/runtime inventory")
    require("AndroidManifest.xml" in rows and "classes.dex" in rows and "resources.arsc" in rows,
            "APK not standalone complete app")
    common = {k: v for k, v in rows.items() if DEX.fullmatch(k) or k.startswith("assets/")}
    require(any(k.startswith("assets/org.linphone.core/share/belr/grammars/") for k in common),
            "required SDK grammar assets missing")
    return rows, native, common


def load_toolchain(root):
    path = root / "scripts/verify-signed-apk-toolchain.py"
    # Do not change old 1.0 parser; reuse exact signature verification routine.
    spec = importlib.util.spec_from_file_location("verified_tool", path)
    require(spec and spec.loader, "signed verification routine missing")
    t = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(t)
    return t


def verify(meta, prior, tools, root, commit, signed_dir=None):
    sdk.checked_native_inputs(root, commit)
    outputs = parse_metadata(meta)
    t = load_toolchain(root)
    reviewed = {}
    common = None
    if signed_dir is not None:
        require(signed_dir.is_dir() and set(p.name for p in signed_dir.glob("*.apk")) == set(NAMES.values()),
                "signed APK set differs")
    for abi in sorted(ABIS):
        unsigned = outputs[abi]
        expected = exact_native(prior, abi)
        unsigned_bytes = sdk.row(unsigned)
        metadata = parse_badging(t.tool_output("unsigned standalone APK metadata", [tools/"aapt2", "dump", "badging", unsigned]), abi)
        rows, native, current_common = apk_payload(unsigned, abi, expected)
        require(sdk.row(unsigned) == unsigned_bytes, "unsigned APK changed during validation")
        if common is None:
            common = current_common
        else:
            require(common == current_common, "ABI APK code or runtime assets differ")
        item = {"unsigned": unsigned_bytes, "metadata": metadata, "native": native, "elf_class_machine_verified": True}
        if signed_dir is not None:
            signed = signed_dir / NAMES[abi]
            signed_bytes = sdk.row(signed)
            require(parse_badging(t.tool_output("signed standalone APK metadata", [tools/"aapt2", "dump", "badging", signed]), abi) == metadata,
                    "signed manifest metadata differs")
            srows, snative, scommon = apk_payload(signed, abi, expected)
            require(srows == rows and snative == native and scommon == current_common,
                    "signed APK entry payload differs from unsigned")
            normal = t.parse_verification(t.tool_output("actual v3 signature", [tools/"apksigner", "verify", "--verbose", "--print-certs", signed]), 3)
            legacy = t.parse_verification(t.tool_output("v2 cryptographic block only", [tools/"apksigner", "verify", "--min-sdk-version", "24", "--max-sdk-version", "27", "--verbose", "--print-certs", signed]), 2)
            require(normal == legacy == sdk.CERTIFICATE, "unexpected APK signing certificate")
            t.tool_output("16 KiB ZIP alignment", [tools/"zipalign", "-c", "-P", "16", "4", signed])
            require(sdk.row(signed) == signed_bytes, "signed APK changed during validation")
            item.update(signed=signed_bytes, filename=NAMES[abi], certificate_sha256=normal,
                        equal_unsigned_zip_payload=True, v3=True, v2=True, zipalign_16k=True,
                        api24_27_runtime_verified=False)
        reviewed[abi] = item
    return {"schema": "darkline-1.1-per-abi-apk-verification-v1", "app_commit": commit, "version": VERSION, "version_code": VERSION_CODE,
            "application_id": PACKAGE, "prior_native_audit_sha256": sdk.PROVENANCE["sha256"], "sdk_aar": sdk.AAR,
            "same_dex_and_assets_all_abis": True, "common_dex_assets_sha256": sdk.sha(json.dumps(common,sort_keys=True,separators=(",",":")).encode()), "exact_full_native_inventory": True, "abi_outputs": reviewed,
            "all_four_signed_static_verified": signed_dir is not None,
            "android_runtime_verified": False, "higher_version_upgrade_verified": False,
            "physical_device_runtime_verified": False, "publication_authorized": False, "public_release_approved": False}


def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("--metadata", type=Path, required=True)
    a.add_argument("--prior-provenance", type=Path, required=True)
    a.add_argument("--tools", type=Path, required=True)
    a.add_argument("--checkout", type=Path, required=True)
    a.add_argument("--commit", required=True)
    a.add_argument("--signed-dir", type=Path)
    a.add_argument("--output", type=Path, required=True)
    x = a.parse_args()
    require(not x.output.exists(), "fresh output required")
    data = verify(x.metadata, x.prior_provenance, x.tools, x.checkout, x.commit, x.signed_dir)
    with x.output.open("x", encoding="utf-8") as f:
        json.dump(data, f, indent=2); f.write("\n")
    print("Four exact ABI manifests, DEX/assets, native payloads verified; signed static:", x.signed_dir is not None)


if __name__ == "__main__":
    main()
