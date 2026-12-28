#!/usr/bin/env python3
"""Bind current app baseline APK to exact reused SDK, retaining historical vs current scope."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile
import sdk_reuse as sdk


def need(ok, label):
    if not ok:
        raise ValueError(label)


def write(path, data):
    need(not path.exists(),"fresh app evidence")
    with path.open("x", encoding="utf-8") as f:
        json.dump(data,f,indent=2);f.write("\n")


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for n in ("checkout","prior-provenance","reuse-receipt","local-maven","reports","apk","graph"):
        p.add_argument("--"+n,type=Path,required=True)
    p.add_argument("--commit",required=True)
    a=p.parse_args()
    sdk.checked_native_inputs(a.checkout,a.commit)
    sdkproof=sdk.prior_proof(a.prior_provenance)
    prior=sdk.strict_json(a.prior_provenance.read_bytes())
    receipt=sdk.strict_json(a.reuse_receipt.read_bytes())
    need(receipt["schema"]=="darkline-immutable-sdk-reuse-v1" and receipt["app_commit"]==a.commit and
         receipt["cache_bytes_verified"] is True and receipt["verified_local_maven_aar"]==sdk.AAR and
         receipt["native_source_commit"]==sdk.SOURCE and receipt["public_release_approved"] is False,
         "actual current verified SDK reuse receipt")
    local=a.local_maven/"com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1/linphone-sdk-android-5.5.52-dlp.1.aar"
    sdk.check_file(local,sdk.AAR,"installed SDK")
    need(sdk.strict_json((a.local_maven/"sdk-build-provenance.json").read_bytes())==sdkproof,"local SDK proof")
    actual_sdk_sha=sdk.row(a.local_maven/"sdk-build-provenance.json")["sha256"]
    need(actual_sdk_sha==sdk.SDK_PROOF_SHA,"local exact published SDK proof bytes")
    a.reports.mkdir(exist_ok=False)
    # The original proved SDK build remains explicitly historical; bind current app
    # to identical AAR bytes through the actual reuse receipt, never fake new native logs.
    (a.reports/"sdk-build-provenance.json").write_bytes((a.local_maven/"sdk-build-provenance.json").read_bytes())
    (a.reports/"sdk-reuse-receipt.json").write_bytes(a.reuse_receipt.read_bytes())
    write(a.reports/"sdk-derived-chain.json",{
        "schema":"darkline-app-sdk-reuse-derived-chain-v1","app_commit":a.commit,
        "native_source_commit":sdk.SOURCE,"scope":"current app uses byte-identical independently verified released SDK; no new native compilation claimed",
        "files":{"sdk-build-provenance.json":actual_sdk_sha,
                 "sdk-reuse-receipt.json":sdk.row(a.reuse_receipt)["sha256"]},
        "original_native_chain":prior["evidence"]["sdk-derived-chain.json"],
        "original_native_chain_sha256":prior["derived_chain_sha256"],
        "aar_sha256":sdk.AAR["sha256"],"abis":sorted(sdk.ABIS),
        "source_package_complete":False,"android_runtime_verified":False,"public_release_approved":False})
    graph=a.graph.read_text()
    need("releaseRuntimeClasspath" in graph and sdk.COORDINATE in graph and
         not re.search(r"(?<![\w.])(?:org\.linphone|com\.google\.(?:firebase|android\.gms)):",graph) and
         not re.search(r"\bFAILED\b|\bCould not resolve\b",graph),"current artifact graph invalid or vendor SDK fallback")
    (a.reports/"app-release-runtime-dependencies.txt").write_bytes(a.graph.read_bytes())
    old=prior["evidence"]["apk-library-inventory.json"]["native_libraries"]
    expected={f"lib/{n}":{"size":v["size"],"sha256":v["sha256"]} for n,v in old.items()}
    need(len(expected)==40,"old native inventory")
    rows={}
    with zipfile.ZipFile(a.apk) as z:
        names=z.namelist();need(len(names)==len(set(names)),"duplicate universal APK entries")
        for name in names:
            if not name.startswith("lib/") or name.endswith("/"):continue
            need(name in expected,"unreviewed native library")
            with z.open(name) as inp:h=hashlib.file_digest(inp,"sha256").hexdigest()
            rows[name]={"size":z.getinfo(name).file_size,"sha256":h}
        need(rows==expected,"current universal app native bytes differ from exact old source/runtime audit")
    write(a.reports/"app-source-sdk-proof.json",{
        "schema":"darkline-current-app-reused-source-sdk-proof-v1","app_commit":a.commit,
        "native_source_commit":sdk.SOURCE,"scope":"unsigned engineering app against verified unchanged SDK/runtime native input",
        "native_entries":sorted(rows),"apk_sha256":sdk.row(a.apk)["sha256"],"sdk_aar_sha256":sdk.AAR["sha256"],
        "firebase_gms_runtime_dependencies_absent":True,"exact_native_binary_inventory_unchanged":True,
        "android_runtime_verified":False,"source_package_complete":False,"public_release_approved":False})
    print("Current app native payload and SDK reuse chain verified; no runtime claim")


if __name__=="__main__":main()
