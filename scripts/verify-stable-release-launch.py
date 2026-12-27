#!/usr/bin/env python3
"""Fail-closed stable launch and trusted clean archive evidence validation. Never signs."""
import argparse,hashlib,importlib.util,json,pathlib,re,stat,sys,zipfile
P=pathlib.Path(__file__).with_name("release-source-gate-v2.py")
S=importlib.util.spec_from_file_location("release_gate",P);gate=importlib.util.module_from_spec(S);S.loader.exec_module(gate)
require=gate.require
SHA=gate.SHA
RUN=gate.RUN
REPO="DarkLineDIXX/darkline-phone"
WORKFLOW=".github/workflows/clean-source-rebuild.yml"
ARTIFACT="clean-source-rebuild-text-evidence"
IDS=("source_cache_run_id","arm64_pilot_run_id","clean_rebuild_run_id","clean_rebuild_artifact_id","reviewed_engineering_run_id","reviewed_engineering_source_artifact_id")
DIGESTS=("clean_rebuild_artifact_sha256","clean_rebuild_proof_sha256","reviewed_engineering_source_archive_sha256")
def launch(folder,event,ref,accepted,manual_source,manual_arm,verification_only=False):
    require(ref=="refs/heads/main" and event in ("push","workflow_dispatch"),"untrusted release event/ref")
    name="RELEASE-VERIFICATION-REQUEST.json" if verification_only else "RELEASE-SOURCE-APPROVAL.json"
    raw=gate.jsonfile(folder/name)
    a=gate.approval(folder,raw["app_commit"],raw["source_cache_run_id"],verification_only)
    require(a.get("launch_stable_release") is (not verification_only),"wrong launch scope")
    for k in IDS:require(type(a.get(k)) is str and RUN.fullmatch(a[k]),"invalid reviewed run/artifact ID: "+k)
    for k in DIGESTS:require(type(a.get(k)) is str and SHA.fullmatch(a[k]),"invalid reviewed evidence SHA: "+k)
    if event=="workflow_dispatch":
        require(accepted=="true" and manual_source==a["source_cache_run_id"] and manual_arm==a["arm64_pilot_run_id"],"manual launch IDs or acceptance differ from independent approval")
    return a
def metadata(a,run,art,repo):
    require(repo==REPO,"unexpected repository")
    require(str(run["id"])==a["clean_rebuild_run_id"] and run["head_branch"]=="main" and run["repository"]["full_name"]==repo and run["head_repository"]["full_name"]==repo,"untrusted clean rebuild run")
    require(run["status"]=="completed" and run["conclusion"]=="success" and run["event"] in ("push","workflow_dispatch","workflow_run") and run["path"].split("@")[0]==WORKFLOW and gate.COMMIT.fullmatch(run["head_sha"]),"clean archive rebuild did not pass")
    require(str(art["id"])==a["clean_rebuild_artifact_id"] and art["name"]==ARTIFACT and art["expired"] is False and type(art["size_in_bytes"]) is int and 0<art["size_in_bytes"]<=32*1024*1024,"untrusted clean text artifact")
    require(art["digest"]=="sha256:"+a["clean_rebuild_artifact_sha256"] and art["workflow_run"]["id"]==run["id"] and art["workflow_run"]["head_sha"]==run["head_sha"],"clean evidence digest or run differs")
def sha(b):return hashlib.sha256(b).hexdigest()
def evidence(a,archive):
    require(archive.stat().st_size<=32*1024*1024 and gate.digest(archive)==a["clean_rebuild_artifact_sha256"],"clean evidence archive digest differs")
    with zipfile.ZipFile(archive) as z:
        names=z.namelist();require(len(names)==len(set(names))<=20000,"duplicate/oversized clean evidence archive")
        for f in z.infolist():
            p=pathlib.PurePosixPath(f.filename)
            require(not p.is_absolute() and not (".." in p.parts) and "\\" not in f.filename and not stat.S_ISLNK(f.external_attr>>16),"unsafe clean evidence path")
        def read(name):
            options=[n for n in names if n=="engineering-reports/"+name or n==name]
            require(len(options)==1,"missing or ambiguous clean evidence file "+name)
            f=z.getinfo(options[0]);require(not f.is_dir() and 0<f.file_size<=4*1024*1024,"invalid clean evidence text size")
            data=z.read(f);return data,json.loads(data.decode("utf-8"))
        raw,p=read("clean-archive-rebuild-proof.json")
        require(sha(raw)==a["clean_rebuild_proof_sha256"],"clean rebuild proof hash differs")
        require(p["app_commit"]==a["app_commit"] and p["source_archive_run_id"]==a["reviewed_engineering_run_id"] and p["source_artifact_id"]==a["reviewed_engineering_source_artifact_id"] and p["archive_zip_sha256"]==a["reviewed_engineering_source_archive_sha256"] and p["arm64_original_run_id"]==a["arm64_pilot_run_id"],"clean proof binds another source/pilot/archive")
        for k in ("exact_app_git_tree_verified","clean_archive_rebuild_verified","all_four_abi_installs_verified","local_source_aar_verified","app_unsigned_build_verified","android_emulator_runtime_verified"):
            require(p[k] is True,"clean proof missing actual pass: "+k)
        for k in ("source_package_complete","notices_complete","public_release_approved","signed_release_runtime_verified","physical_device_runtime_verified"):
            require(p[k] is False,"engineering clean proof overclaims: "+k)
        for k in ("aar_byte_identical","unsigned_apk_byte_identical"):
            require(type(p[k]) is bool,"missing clean byte comparison")
        for k in ("original_aar_sha256","rebuilt_aar_sha256","original_unsigned_apk_sha256","rebuilt_unsigned_apk_sha256"):
            require(SHA.fullmatch(p[k]),"invalid clean rebuild hash")
        require(p["aar_byte_identical"]==(p["original_aar_sha256"]==p["rebuilt_aar_sha256"]) and p["unsigned_apk_byte_identical"]==(p["original_unsigned_apk_sha256"]==p["rebuilt_unsigned_apk_sha256"]),"clean rebuild byte result inconsistent")
        d,c=read("sdk-derived-chain.json");q,r=read("prerequisite-runs.json")
        require(p["files"]["sdk-derived-chain.json"]==sha(d) and c["files"]["prerequisite-runs.json"]==sha(q),"clean proof prerequisite receipt not bound")
        require(c["app_commit"]==r["source_sha"]==a["app_commit"] and r["source_cache_run_id"]==a["source_cache_run_id"] and r["native_run_id"]==a["arm64_pilot_run_id"] and r["actual_native_install_attested"] is True and c["aar_sha256"]==p["rebuilt_aar_sha256"],"clean proof prerequisites differ")
    return p
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--mode",choices=("launch","metadata","evidence"),required=True);p.add_argument("--approval",type=pathlib.Path,required=True)
    for x in ("event","ref","accepted","manual-source","manual-arm","repo"):p.add_argument("--"+x,default="")
    for x in ("run-json","artifact-json","archive"):p.add_argument("--"+x,type=pathlib.Path)
    p.add_argument("--verification-only",action="store_true")
    a=p.parse_args()
    b=launch(a.approval,a.event,a.ref,a.accepted,a.manual_source,a.manual_arm,a.verification_only)
    if a.mode=="launch":
        print("\t".join(b[k] for k in ("app_commit",*IDS,*DIGESTS)))
    elif a.mode=="metadata":metadata(b,gate.jsonfile(a.run_json),gate.jsonfile(a.artifact_json),a.repo)
    else:evidence(b,a.archive)
if __name__=="__main__":main()
