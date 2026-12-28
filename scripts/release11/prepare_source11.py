#!/usr/bin/env python3
"""Source-only 1.1 review package, retaining exact original native/external source inputs.
Reused SDK release proof is historical; fresh app, dependency, alias and NDK evidence is required.
"""
import argparse
import gzip
import hashlib
import importlib.util
import io
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import tarfile
import tempfile
import sdk_reuse as sdk


def need(ok, label):
    if not ok:
        raise ValueError(label)


def digest(path):
    return sdk.row(path)["sha256"]


def json_bytes(obj):
    return (json.dumps(obj, indent=2) + "\n").encode()


def load_gate(checkout):
    path = checkout / "scripts/release-source-gate-v2.py"
    spec = importlib.util.spec_from_file_location("reviewed_release_source_gate", path)
    need(spec and spec.loader, "reviewed source gate unavailable")
    gate = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gate)
    return gate


def read_reference(archive):
    sdk.verify_archive(archive)
    with tarfile.open(archive, "r:gz") as t:
        sig = sdk.strict_json(t.extractfile("RELEASE-RUNTIME-SIGNATURE.json").read())
        lock = sdk.strict_json(t.extractfile("RELEASE-SOURCE-SUPPLEMENT-LOCK.json").read())
        inventory = sdk.strict_json(t.extractfile("RELEASE-SOURCE-INVENTORY.json").read())
    need(sig["app_commit"] == lock["app_commit"] == inventory["app_commit"] == sdk.SOURCE and
         lock["runtime_signature_sha256"] == sdk.RUNTIME_SIG_SHA, "reference supplement source")
    return sig, lock, inventory


def compare_runtime(old, actual, commit):
    need(old["app_commit"] == sdk.SOURCE and actual["app_commit"] == commit, "external runtime signatures source")
    # Every component, variant observation/count, dependency edge, artifact
    # SHA/size, embedded notice and native origin must still match.
    need(dict(old, app_commit=commit) == actual,
         "new runtime graph/artifacts/notices/native origins differ; full fresh audit required")
    # Preserve the original audited dictionary/list serialization order after
    # strict complete semantic equality. The current resolver's insertion
    # order cannot change corresponding-source archive identity.
    return json_bytes(dict(old, app_commit=commit))


def verify_reuse(reuse_path, commit):
    r = sdk.strict_json(reuse_path.read_bytes())
    need(r["schema"] == "darkline-immutable-sdk-reuse-v1" and r["app_commit"] == commit and
         r["native_source_commit"] == sdk.SOURCE and r["reviewed_controls_commit"] == sdk.CONTROLS and
         r["native_inputs_unchanged"] is True and r["cache_bytes_verified"] is True and
         r["verified_local_maven_aar"] == r["sdk_expected"] == sdk.AAR and r["source"]["source_archive"] == sdk.SOURCE_ARCHIVE and
         r["public_reference_provenance"] == sdk.PROVENANCE and r["public_reference_notices"] == sdk.NOTICES and
         r["sdk_proof_sha256"] == sdk.SDK_PROOF_SHA and r["sdk_coordinate"] == sdk.COORDINATE and set(r["abis"]) == sdk.ABIS and
         r["publication_authorized"] is False and r["public_release_approved"] is False, "actual SDK reuse receipt")
    return r


def prepare(archive, prior, notices, checkout, commit, reports, reuse, unsigned, out):
    sdk.checked_native_inputs(checkout, commit)
    sdk.prior_proof(prior)
    sdk.check_file(notices, sdk.NOTICES, "reviewed original notices")
    verify_reuse(reuse, commit)
    old_sig, old_lock, inventory = read_reference(archive)
    gate = load_gate(checkout)
    actual = gate.runtime_signature(reports, commit, sdk.AAR["sha256"], digest(unsigned))
    canonical_signature=compare_runtime(old_sig, actual, commit)
    need(not out.exists() and out.parent.is_dir(), "fresh source review output")
    out.mkdir(mode=0o700)
    new_sig = canonical_signature
    new_lock = dict(old_lock, app_commit=commit, runtime_signature_sha256=sdk.sha(new_sig))
    # Exact 195 source inputs/72 external artifact binding entries remain
    # unmodified; only fresh app/source-graph identity is rebound.
    need(len(old_lock["inputs"]) == len(new_lock["inputs"]) == 195 and
         new_lock["artifact_bindings"] == old_lock["artifact_bindings"], "supplement inputs changed")
    (out/"RELEASE-RUNTIME-SIGNATURE.json").write_bytes(new_sig)
    (out/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json").write_bytes(json_bytes(new_lock))
    supplement = out/"source-supplement"
    supplement.mkdir()
    expected = {e["path"]: e for e in inventory["files"] if e["path"].startswith("supplement/")}
    need(len(expected) == 5044, "reference supplement count")
    seen = set()
    with tarfile.open(archive, "r:gz") as t:
        for m in t:
            if not m.name.startswith("supplement/"):
                continue
            sdk.safe_tar_member(m)
            e = expected[m.name];raw = t.extractfile(m).read()
            need(m.name not in seen and sdk.sha(raw) == e["sha256"] and len(raw) == e["size"] and
                 m.mode == e["mode"], "supplement exact byte mismatch")
            seen.add(m.name)
            p = sdk.safe_path(m.name)
            dest = supplement.joinpath(*p.parts[1:])
            dest.parent.mkdir(parents=True, exist_ok=True)
            with dest.open("xb") as f:f.write(raw)
            dest.chmod(e["mode"])
    need(seen == set(expected), "missing supplement source input")
    sdk.check_file(archive, sdk.SOURCE_ARCHIVE, "source reference archive")
    receipt = {"schema": "darkline-1.1-runtime-source-reuse-review-v1", "app_commit": commit,
               "native_source_commit": sdk.SOURCE, "prior_source_bundle": sdk.SOURCE_ARCHIVE,
               "prior_notices": sdk.NOTICES, "prior_provenance": sdk.PROVENANCE,
               "prior_runtime_signature_sha256": sdk.RUNTIME_SIG_SHA,
               "actual_runtime_signature_sha256": sdk.sha(new_sig),
               "source_supplement_lock_sha256": digest(out/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json"),
               "prior_source_supplement_lock_sha256": sdk.LOCK_SHA, "supplement_source_files": len(seen),
               "source_supplement_inputs": len(old_lock["inputs"]), "sdk_reuse_receipt_sha256": digest(reuse),
               "current_unsigned_universal_apk_sha256": digest(unsigned),
               "actual_current_external_graph_and_artifact_bytes_match": True,
               "actual_current_external_source_original_bytes_reused": True,
               "source_package_complete": False, "public_release_approved": False, "publication_authorized": False}
    (out/"source-review-receipt.json").write_bytes(json_bytes(receipt))
    return receipt


def source_files(checkout, commit, gate):
    def git(*args):
        return subprocess.check_output(["git", "-C", str(checkout), *args], timeout=30)
    need(git("rev-parse", "HEAD").decode().strip() == commit and not git("diff","--name-only","HEAD","--"),
         "current tracked source tree changes")
    result = {}
    excluded = {"app/gradle/wrapper/gradle-wrapper.jar":
                "Gradle executable wrapper; regenerate from exact official pinned distribution and verify wrapper-validation"}
    output = git("ls-tree", "-r", "-z", commit)
    records = output.rstrip(b"\0").split(b"\0")
    for record in records:
        info, path = record.split(b"\t", 1)
        mode, kind, blob = info.decode().split()
        name = path.decode("utf-8")
        archive_name = "app/" + name
        need(mode in ("100644", "100755") and kind == "blob", "nonregular tracked source")
        if archive_name in excluded:
            need(blob == "b1b8ef56b44f16b14dc800fa8103a6d89abb526f", "existing executable wrapper changed")
            continue
        sdk.safe_path(archive_name); gate.safe(archive_name)
        f = checkout.joinpath(*PurePosixPath(name).parts)
        need(f.is_file() and not f.is_symlink() and f.resolve().is_relative_to(checkout.resolve()) and
             f.stat().st_size <= 100_000_000, "unsafe tracked source file")
        raw = f.read_bytes()
        need(hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() == blob, "tracked source bytes differ")
        need(b"\0" not in raw and not raw.startswith(b"version https://git-lfs.github.com/spec/") and
             not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$", raw),
             "unreviewed binary/private key/LFS source")
        raw.decode("utf-8")
        e = {"path": archive_name, "mode": int(mode, 8) & 0o777, "size": len(raw), "sha256": sdk.sha(raw)}
        need(archive_name not in result, "duplicate source path")
        result[archive_name] = (f, e)
    need(result and len(result) + len(excluded) == len(records), "tracked source inventory incomplete")
    return result, excluded


def actual_app_evidence(reports, commit, reuse, unsigned, out, split_proof):
    r = sdk.strict_json((out/"source-review-receipt.json").read_bytes())
    need(r["app_commit"] == commit and r["sdk_reuse_receipt_sha256"] == digest(reuse) and
         r["current_unsigned_universal_apk_sha256"] == digest(unsigned) and
         r["actual_current_external_graph_and_artifact_bytes_match"] is True and
         r["source_package_complete"] is False and r["public_release_approved"] is False, "source review inputs changed")
    rt = sdk.strict_json((reports/"source-sdk-emulator-acceptance.json").read_bytes())
    need(rt["source_commit"] == commit and rt["aar_sha256"] == sdk.AAR["sha256"] and
         rt["android_emulator_runtime_verified"] is True and set(rt["api_results"]) == {"29","37.2"} and
         rt["public_release_approved"] is False, "both actual source SDK emulator results required")
    for api, row in rt["api_results"].items():
        f = reports/"runtime"/api/"runtime-acceptance.json"
        need(row["sha256"] == digest(f), "emulator receipt changed")
        single = sdk.strict_json(f.read_bytes())
        need(single["source_commit"] == commit and single["status"] == "passed" and
             single["suite_status"] == {"ui":0,"backup":0,"sip":0} and single["api"] == api, "actual passing suites required")
        from diagnostics_status import METHODS
        diag=sdk.strict_json((f.parent/"diagnostics-proof.json").read_bytes())
        need(diag["schema"]=="darkline-1.1-diagnostics-android-acceptance-v1" and diag["app_commit"]==commit and diag["api"]==api and
             diag["actual_four_diagnostics_tests_passed"] is True and set(diag["methods"])==METHODS and
             diag["sdk_aar_sha256"]==sdk.AAR["sha256"] and diag["debug_apk_sha256"]==single["debug_apk_sha256"] and
             diag["test_apk_sha256"]==single["test_apk_sha256"] and diag["public_release_approved"] is False,
             "actual four diagnostics tests required for both APIs")
        overlay = reports/"release-sip-probe"/api/"release-sip-privacy-proof.json"
        q = sdk.strict_json(overlay.read_bytes())
        need(q["actual_stale_dtmf_record_and_active_keyguard_test_passed"] is True and
             q["production_and_debug_apk_bytes_unchanged"] is True and q["test_overlay_restored"] is True and
             q["exit_status"] == 0 and q["privacy_overlay_patch_sha256"] == "e9b432448719fa3aae74c933c112d182fc185c6bda4a7c2e3b04ac155c6856fa",
             "actual required privacy overlay evidence")
    ndk = sdk.strict_json((reports/"installed-ndk-notices-proof.json").read_bytes())
    alias = sdk.strict_json((reports/"alias-class-source-correlation.json").read_bytes())
    lock_sha = digest(out/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json")
    need(ndk["source_commit"] == commit and ndk["source_supplement_lock_sha256"] == lock_sha and
         ndk["required_installed_notice_and_version_texts_exact_match"] is True and ndk["ndk_version"] == "30.0.16248370",
         "fresh installed NDK proof required")
    need(alias["source_commit"] == commit and alias["source_supplement_lock_sha256"] == lock_sha and
         alias["source_sdk_aar_sha256"] == sdk.AAR["sha256"] and alias["unsigned_apk_sha256"] == digest(unsigned) and
         alias["alias_count"] == 7 and alias["all_aliases_have_no_own_runtime_payload"] is True,
         "fresh seven alias class-source proofs required")
    s = sdk.strict_json(split_proof.read_bytes())
    need(s["schema"] == "darkline-1.1-per-abi-apk-verification-v1" and s["app_commit"] == commit and s["sdk_aar"] == sdk.AAR and
         s["exact_full_native_inventory"] is True and s["same_dex_and_assets_all_abis"] is True and
         set(s["abi_outputs"]) == sdk.ABIS and s["publication_authorized"] is False and
         s["public_release_approved"] is False, "actual current four-way build proof required")
    return r


def make_tar(path, rows, current, archive, old_rows, extra):
    need(not path.exists(), "fresh deterministic bundle")
    # Old source/supplement paths come from the exact pinned original source archive;
    # every individual original payload is rechecked as it is streamed.
    with tarfile.open(archive, "r:gz") as old, path.open("xb") as raw, \
            gzip.GzipFile(fileobj=raw, filename="", mode="wb", mtime=0, compresslevel=9) as gz, \
            tarfile.open(fileobj=gz, mode="w|", format=tarfile.PAX_FORMAT) as out:
        def put(name, data, mode):
            member = tarfile.TarInfo(name)
            member.size = len(data);member.mode = mode;member.mtime = 0
            member.uid = member.gid = 0;member.uname = member.gname = ""
            out.addfile(member, io.BytesIO(data))
        for n in sorted(rows):
            e = rows[n]
            b = current[n][0].read_bytes() if n in current else old.extractfile(n).read()
            need(sdk.sha(b) == e["sha256"] and len(b) == e["size"], "source bundle changed during build")
            put(n, b, e["mode"])
        for n, b in sorted(extra.items()):
            put(n,b,0o644)


def build(archive, prior, notices, checkout, commit, reports, reuse, unsigned, review, split_proof, output):
    sdk.checked_native_inputs(checkout, commit)
    sdk.prior_proof(prior);sdk.check_file(notices, sdk.NOTICES, "original notices")
    verify_reuse(reuse, commit)
    old_sig, old_lock, inventory = read_reference(archive)
    gate = load_gate(checkout)
    actual = gate.runtime_signature(reports, commit, sdk.AAR["sha256"], digest(unsigned))
    canonical_signature=compare_runtime(old_sig, actual, commit)
    need(canonical_signature == (review/"RELEASE-RUNTIME-SIGNATURE.json").read_bytes(),
         "prepared runtime signature changed")
    need(json_bytes(dict(old_lock, app_commit=commit, runtime_signature_sha256=sdk.sha(canonical_signature))) ==
         (review/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json").read_bytes(), "prepared supplement lock changed")
    review_receipt = actual_app_evidence(reports, commit, reuse, unsigned, review, split_proof)
    report={"sdk_aar_sha256":sdk.AAR["sha256"],"unsigned_apk_sha256":digest(unsigned)}
    gate.check_runtime_aliases(reports,commit,report,digest(review/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json"))
    gate.check_release_privacy(reports,commit,report)
    need(not output.exists() and output.parent.is_dir(), "fresh source candidate output")
    output.mkdir(mode=0o700)
    current, excluded = source_files(checkout, commit, gate)
    old = {e["path"]:e for e in inventory["files"] if e["path"].startswith(("cache/","supplement/"))}
    rows = {**old, **{n:e for n,(_,e) in current.items()}}
    need(len(rows) == len(old)+len(current) and len(old)==8453 and sum(e["size"] for e in rows.values()) <= 350_000_000,
         "current source inventory bound")
    manifest = {"schema":"darkline-1.1-corresponding-source-review-inventory-v1","app_commit":commit,
                "native_source_commit":sdk.SOURCE,"native_source_bundle_sha256":sdk.SOURCE_ARCHIVE["sha256"],
                "files":[rows[n] for n in sorted(rows)],"excluded_app_paths":excluded,
                "source_package_complete":False,"public_release_approved":False}
    # Archive identity is source/graph/notice input identity only. Actual build
    # APK hash, emulator receipts and reuse-run receipt belong outside the
    # corresponding-source archive in the verification/publication provenance.
    identity={"schema":"darkline-1.1-source-sdk-reuse-identity-v1","app_commit":commit,
              "native_source_commit":sdk.SOURCE,"prior_source_bundle":sdk.SOURCE_ARCHIVE,
              "prior_notices":sdk.NOTICES,"prior_provenance":sdk.PROVENANCE,
              "sdk_aar":sdk.AAR,"sdk_proof_sha256":sdk.SDK_PROOF_SHA,
              "prior_runtime_signature_sha256":sdk.RUNTIME_SIG_SHA,
              "current_runtime_signature_sha256":digest(review/"RELEASE-RUNTIME-SIGNATURE.json"),
              "current_source_supplement_lock_sha256":digest(review/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json"),
              "prior_source_supplement_lock_sha256":sdk.LOCK_SHA,
              "scope":"source identity only; actual build and runtime evidence recorded separately",
              "source_package_complete":False,"public_release_approved":False}
    extra = {"RELEASE-SOURCE-INVENTORY.json":json_bytes(manifest),
             "RELEASE-RUNTIME-SIGNATURE.json":(review/"RELEASE-RUNTIME-SIGNATURE.json").read_bytes(),
             "RELEASE-SOURCE-SUPPLEMENT-LOCK.json":(review/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json").read_bytes(),
             "THIRD_PARTY_NOTICES.txt":notices.read_bytes(),
             "RELEASE-SOURCE-SDK-REUSE.json":json_bytes(identity)}
    # Explicit external source audit preserved original notices byte-for-byte.
    # The 1.0 header's historical labels are not a current approval statement.
    candidate = output/"DarkLine-Phone-1.1.0-corresponding-source-CANDIDATE.tar.gz"
    make_tar(candidate, rows, current, archive, old, extra)
    with tempfile.TemporaryDirectory(dir=output,prefix=".rebuild-") as d:
        again=Path(d)/"candidate.tar.gz"
        make_tar(again, rows, current, archive, old, extra)
        need(sdk.row(again)==sdk.row(candidate),"source archive not deterministic")
    # Re-open and verify exact sorted inventory, metadata and bytes.
    with tarfile.open(candidate,"r:gz") as t:
        seen=set()
        for m in t:
            sdk.safe_tar_member(m);need(m.name not in seen,"duplicate candidate source path")
            seen.add(m.name);b=t.extractfile(m).read()
            if m.name in extra:need(b==extra[m.name] and m.mode==0o644,"candidate metadata bytes changed")
            else:
                e=rows[m.name];need(len(b)==e["size"] and sdk.sha(b)==e["sha256"] and m.mode==e["mode"],
                                    "candidate original source bytes changed")
        need(seen==set(rows)|set(extra),"candidate source inventory incomplete")
    record={"schema":"darkline-1.1-source-candidate-review-v1","app_commit":commit,"native_source_commit":sdk.SOURCE,
            "source_archive":sdk.row(candidate),"inventory_sha256":sdk.sha(extra["RELEASE-SOURCE-INVENTORY.json"]),
            "runtime_signature_sha256":sdk.sha(extra["RELEASE-RUNTIME-SIGNATURE.json"]),
            "supplement_lock_sha256":sdk.sha(extra["RELEASE-SOURCE-SUPPLEMENT-LOCK.json"]),
            "notices":sdk.NOTICES,"source_files":len(rows),"fresh_app_files":len(current),"reused_source_files":len(old),
            "runtime_graph_exact_match":True,"actual_two_api_debug_acceptance":True,"actual_four_abi_unsigned_static_checks":True,
            "actual_source_archive_deterministic_rebuild":True,"actual_source_archive_reopened_and_verified":True,
            "actual_clean_app_binary_rebuild":False,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,
            "source_package_complete":False,"public_release_approved":False,"publication_authorized":False}
    for n,b in extra.items():(output/n).write_bytes(b)
    actual_run_receipt=json_bytes(review_receipt)
    (output/"SOURCE-REVIEW-RUN-RECEIPT.json").write_bytes(actual_run_receipt)
    record["source_review_run_receipt_sha256"]=sdk.sha(actual_run_receipt)
    record["sdk_reuse_receipt_sha256"]=digest(reuse)
    record["actual_unsigned_universal_apk_sha256"]=digest(unsigned)
    record["actual_unsigned_all_abi_static_proof_sha256"]=digest(split_proof)
    record["actual_runtime_proof_sha256"]=digest(reports/"source-sdk-emulator-acceptance.json")
    record["actual_alias_proof_sha256"]=digest(reports/"alias-class-source-correlation.json")
    record["actual_ndk_notice_proof_sha256"]=digest(reports/"installed-ndk-notices-proof.json")
    record["actual_diagnostics_proofs_sha256"]={api:digest(reports/"runtime"/api/"diagnostics-proof.json") for api in ("29","37.2")}
    record["actual_sip_privacy_proofs_sha256"]={api:digest(reports/"release-sip-probe"/api/"release-sip-privacy-proof.json") for api in ("29","37.2")}
    (output/"SOURCE-REVIEW-PREVIEW.json").write_bytes(json_bytes(record))
    return record


def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("--mode", choices=("prepare","build"), required=True)
    for name in ("archive","prior-provenance","notices","checkout","reports","reuse-receipt","unsigned-universal","review"):
        a.add_argument("--"+name,type=Path,required=True)
    a.add_argument("--commit",required=True)
    a.add_argument("--split-proof",type=Path);a.add_argument("--output",type=Path)
    x=a.parse_args()
    if x.mode=="prepare":
        print(json.dumps(prepare(x.archive,x.prior_provenance,x.notices,x.checkout,x.commit,x.reports,x.reuse_receipt,x.unsigned_universal,x.review)))
    else:
        need(x.split_proof and x.output,"actual split proof and fresh output required")
        print(json.dumps(build(x.archive,x.prior_provenance,x.notices,x.checkout,x.commit,x.reports,x.reuse_receipt,x.unsigned_universal,x.review,x.split_proof,x.output)))


if __name__=="__main__":main()
