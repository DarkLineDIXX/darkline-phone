#!/usr/bin/env python3
"""Rebind previously reviewed source inputs ONLY after actual new runtime equality.
Source-only engineering review preview. Never create approval flags, signing or release.
"""
import argparse,base64,hashlib,importlib.util,json,pathlib,shutil,subprocess,sys,zipfile,stat

HISTORICAL={
 "lock":("b7e9f1805dc05866d76a086eff3f95332fcc6821","feecaed7f41c501f4cd396b5174a94a78407ade4f9b9f7f4d6f36d3a6e47d322"),
 "signature":("1c9d3da094b8911a12b1ec192b4a421b8eb0277d","c0e209070e2e2938bae4125be77ba6a03274717a6bf64d0402192e37a71e54d8"),
 "notice":("8d3880f76a2f5e4f82c9d83da3a0c416f2674eba","0fe16c90e5d197e3451838af543e2919d76c5f5e1ac3b5e8146268a15cc1e725"),
}
OLD_SOURCE="dfc568f69dd6a2a2261558453c9dbe0f492287b0"
ARCHIVE="DarkLine-Phone-1.0.0-engineering-source.tar.gz"
BUNDLE="DarkLine-Phone-1.0.0-corresponding-source.tar.gz"
def need(ok,msg):
    if not ok:raise ValueError(msg)
def sha(b):return hashlib.sha256(b).hexdigest()
def digest(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def read(p):return json.loads(p.read_text(encoding="utf-8"))
def encoded(j):return (json.dumps(j,indent=2,sort_keys=True)+"\n").encode("utf-8")
def historic(folder,name):
    oid,h=HISTORICAL[name];p=folder/(name+".json")
    need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=8*1024**2,"invalid historical review transport")
    j=read(p);need(j["sha"]==oid and j["encoding"]=="base64","historical blob identity metadata differs")
    b=base64.b64decode("".join(j["content"].split()),validate=True)
    need(sha(b)==h and hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()==oid,"historical review blob hash differs")
    b.decode("utf-8");return b
def reopen_source(p,folder,proof):
    need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=90_000_000 and digest(p)==proof["archive_zip_sha256"],"source engineering ZIP differs from clean proof")
    wanted={ARCHIVE,"SOURCE-CANDIDATE-MANIFEST.json","THIRD_PARTY_NOTICES-CANDIDATE.txt","SOURCE-CANDIDATE-SHA256SUMS"}
    folder.mkdir()
    with zipfile.ZipFile(p) as z:
        infos=z.infolist();need(len(infos)==len(wanted) and {i.filename for i in infos}==wanted,"unexpected engineering source ZIP inventory")
        for i in infos:
            need(not i.is_dir() and not (i.flag_bits&1) and stat.S_IFMT(i.external_attr>>16) in (0,stat.S_IFREG) and 0<i.file_size<=100_000_000,"unexpected source ZIP member")
            with z.open(i) as src,(folder/i.filename).open("xb") as dst:shutil.copyfileobj(src,dst)
def main():
    p=argparse.ArgumentParser(description=__doc__)
    for n in ("controls","reference","cache","original-evidence","source-zip","clean-proof","historical","work","output"):
        p.add_argument("--"+n,type=pathlib.Path,required=True)
    p.add_argument("--commit",required=True);p.add_argument("--cache-run",required=True);a=p.parse_args()
    for n in ("controls","reference","cache","original_evidence","source_zip","clean_proof","historical","work","output"):
        setattr(a,n,getattr(a,n).resolve())
    gatepath=a.controls/"scripts/release-source-gate-v2.py"
    spec=importlib.util.spec_from_file_location("gate",gatepath);g=importlib.util.module_from_spec(spec);spec.loader.exec_module(g)
    proof=read(a.clean_proof)
    need(g.COMMIT.fullmatch(a.commit) and g.RUN.fullmatch(a.cache_run) and proof["app_commit"]==a.commit,"wrong exact revision")
    need(all(proof[k] is True for k in ("clean_archive_rebuild_verified","exact_app_git_tree_verified","android_emulator_runtime_verified","all_four_abi_installs_verified","local_source_aar_verified","app_unsigned_build_verified")),"actual clean rebuild required")
    need(all(proof[k] is False for k in ("source_package_complete","notices_complete","public_release_approved","signed_release_runtime_verified","physical_device_runtime_verified")),"clean engineering proof overclaims")
    prior=read(a.original_evidence/"prerequisite-runs.json")
    need(prior["source_sha"]==a.commit and prior["source_cache_run_id"]==a.cache_run and prior["native_run_id"]==proof["arm64_original_run_id"],"original engineering prerequisite differs")
    need(not a.work.exists() and not a.output.exists(),"fresh source preview paths required")
    a.work.mkdir();candidate=a.work/"original-source-candidate";review=a.work/"review";review.mkdir()
    reopen_source(a.source_zip,candidate,proof)
    e=g.source_candidate(candidate,a.commit)
    sdk=read(a.original_evidence/"sdk-build-provenance.json");app=read(a.original_evidence/"app-source-sdk-proof.json")
    need(e[2]["engineering_candidate_aar_sha256"]==sdk["aar_sha256"]==app["sdk_aar_sha256"]==proof["original_aar_sha256"] and app["apk_sha256"]==proof["original_unsigned_apk_sha256"],"original source evidence does not match clean proof")
    actual=g.runtime_signature(a.original_evidence,a.commit,sdk["aar_sha256"],app["apk_sha256"])
    old_sig=json.loads(historic(a.historical,"signature"));old_lock=json.loads(historic(a.historical,"lock"));notice=historic(a.historical,"notice")
    need(old_sig["app_commit"]==old_lock["app_commit"]==OLD_SOURCE and old_lock["runtime_signature_sha256"]==HISTORICAL["signature"][1],"historical lock/signature binding differs")
    # No silent source/review reuse when any external dependency, variant, notice or native origin differs.
    expected={**old_sig,"app_commit":a.commit}
    if actual!=expected:
        keys=sorted(k for k in set(actual)|set(expected) if actual.get(k)!=expected.get(k))
        raise ValueError("New exact runtime signature differs from historical review beyond app_commit: "+",".join(keys))
    seed=review/"signature-seed.json";seed.write_bytes(encoded(actual))
    lock=review/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json"
    new_lock={**old_lock,"app_commit":a.commit,"runtime_signature_sha256":digest(seed)}
    need(new_lock["inputs"]==old_lock["inputs"] and new_lock["artifact_bindings"]==old_lock["artifact_bindings"],"historical source pins changed")
    lock.write_bytes(encoded(new_lock));(review/"THIRD_PARTY_NOTICES.txt").write_bytes(notice)
    subprocess.run([sys.executable,"-B",str(a.controls/"scripts/materialize-release-supplement.py"),"--lock",str(lock),"--signature",str(seed),"--commit",a.commit,"--reports",str(a.original_evidence),"--output",str(review/"source-supplement")],check=True)
    args=[sys.executable,"-B",str(gatepath),"--approval",str(review),"--commit",a.commit,"--source-run",a.cache_run,"--app",str(a.reference),"--cache",str(a.cache),"--reports",str(a.original_evidence),"--candidate",str(candidate)]
    inv=review/"RELEASE-SOURCE-INVENTORY.json";subprocess.run(args+["--mode","inventory","--out",str(inv)],check=True)
    sig=review/"RELEASE-RUNTIME-SIGNATURE.json";need(sig.read_bytes()==seed.read_bytes(),"generated signature differs from validated exact seed")
    previews=[]
    for i in (1,2):
        path=a.work/("preview-"+str(i))
        subprocess.run(args+["--mode","preview","--out",str(path)],check=True)
        previews.append(path/BUNDLE)
    h=digest(previews[0]);need(digest(previews[1])==h and previews[0].stat().st_size==previews[1].stat().st_size,"deterministic source preview differs")
    a.output.mkdir()
    for name in ("RELEASE-SOURCE-SUPPLEMENT-LOCK.json","RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","THIRD_PARTY_NOTICES.txt"):shutil.copyfile(review/name,a.output/name)
    shutil.copyfile(previews[0],a.output/"PREVIEW-CORRESPONDING-SOURCE.tar.gz")
    receipt={"schema":"darkline-source-review-preview-v1","app_commit":a.commit,"source_cache_run_id":a.cache_run,
        "engineering_run_id":proof["source_archive_run_id"],"engineering_source_artifact_id":proof["source_artifact_id"],
        "engineering_source_archive_sha256":proof["archive_zip_sha256"],"clean_rebuild_proof_sha256":digest(a.clean_proof),
        "original_unsigned_apk_sha256":proof["original_unsigned_apk_sha256"],"original_sdk_aar_sha256":proof["original_aar_sha256"],
        "external_signature_equal_except_app_commit":True,"historical_input_pins_unchanged":True,"exact_same_source_preview_reproduced_twice":True,
        "source_bundle_sha256":h,"source_bundle_size":previews[0].stat().st_size,"source_inventory_count":len(read(inv)["files"]),
        "inventory_sha256":digest(inv),"runtime_signature_sha256":digest(sig),"source_supplement_lock_sha256":digest(lock),"notices_sha256":sha(notice),
        "source_package_complete":False,"notices_complete":False,"public_release_approved":False,"signed_release_runtime_verified":False,"physical_device_runtime_verified":False,
        "scope":"engineering source preview only, historical notice bytes retained for traceability; no independent legal or release approval"}
    (a.output/"SOURCE-REVIEW-PREVIEW-RECEIPT.json").write_bytes(encoded(receipt))
    print(json.dumps(receipt,sort_keys=True))
if __name__=="__main__":main()
