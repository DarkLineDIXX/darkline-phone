#!/usr/bin/env python3
"""Held exact-byte release handoff. Never write before independent post-test owner push.
The pre-existing stable release workflow remains disabled.
"""
import base64
import datetime as dt
import hashlib
import http.client
import re
import io
import json
import os
import pathlib as P
import secrets
import shutil
import stat
import subprocess
import sys
import time
import urllib.parse
import zipfile

import held_release_binding as b

REPO=b.REPO
RID="1513442123"
SOURCE="cd900d80b9c6eaa7dfa5d683993578109c1f4867"
PRIOR_CONTROL="4bb7921b26acdcbce85b9e0fb2619e0a749372ec"
PRIOR_RUN="52204848491"
PRIOR_ARTIFACT="18016745093"
PRIOR_ARCHIVE="1b1dced9c36bc36650bf8e5b2fc89bb9a887e6449de014bee7a0686394555bfe"
PRIOR_RECEIPT="96fb38c6e31ebba281cefbe619d519f3e3ef4036c54d8b85a36838750afea5b1"
PRIOR_PROVENANCE="37845d0fc992fe68b0e6aea366694540e59662c7254810c78f1598de1ce8f867"
CERT="4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415"
NOTES="36fb8b6a8eee27ce3d86db8e246c41ed3333c04d23f22b71613d779535e752b9"
SOURCE_BUNDLE="bb4bd4e6ecf6d085ecacd1f23c89a781f8b15c9869b83da443a620236f34ec13"
NOTICES="0fe16c90e5d197e3451838af543e2919d76c5f5e1ac3b5e8146268a15cc1e725"
TAG="v1.0.0"
# Independently reviewed exact net source→controls diff; no app/build inputs differ.
CONTROL_PATHS=set([".github/workflows/clean-source-rebuild.yml",".github/workflows/held-release-owner-authorization.yml",".github/workflows/held-release-verification.yml",".github/workflows/release-verification.yml",".github/workflows/release.yml",".github/workflows/source-preview-retry.yml","docs/RELEASE-APPROVAL.md","docs/RELEASE-HOLD-REQUEST.json","docs/RELEASE-NOTES-1.0.md","docs/RELEASE-RUNTIME-SIGNATURE.json","docs/RELEASE-SOURCE-APPROVAL.json","docs/RELEASE-SOURCE-INVENTORY.json","docs/RELEASE-SOURCE-SUPPLEMENT-LOCK.json","docs/RELEASE-VERIFICATION-REQUEST.json","docs/THIRD_PARTY_NOTICES.txt","scripts/download-pinned-doxygen.py","scripts/held-release-control.py","scripts/held_release_binding.py","scripts/materialize-release-supplement.py","scripts/release-source-gate-v2.py","scripts/sdk-source/prepare-source-review-preview.py","scripts/sdk-source/test_verify_runtime_aliases.py","scripts/sdk-source/verify-runtime-aliases.py","scripts/sip-test/collect-release-probe-failure.py","scripts/sip-test/preflight-release-privacy-probe.sh","scripts/sip-test/release-privacy-probe.patch","scripts/sip-test/run-release-privacy-probe.sh","scripts/sip-test/test_collect_release_probe_failure.py","scripts/test_download_pinned_doxygen.py","scripts/test_held_release_binding.py","scripts/test_materialize_release_supplement.py","scripts/test_verification_only.py","scripts/test_verify_reviewed_baseline.py","scripts/test_verify_signed_apk_toolchain.py","scripts/verify-reviewed-baseline.py","scripts/verify-signed-apk-toolchain.py","scripts/verify-stable-release-launch.py"])
FOUR={"DarkLine-Phone.apk","DarkLine-Phone-1.0.0-corresponding-source.tar.gz","THIRD_PARTY_NOTICES.txt","sdk-build-provenance.json"}
PROOFS={"signed-verification-receipt.json","sdk-verification-provenance.json","signed-smoke-29.json","signed-smoke-37.2.json"}
BASE_STEPS=[
"Verify exact attested checkout and prerequisite build controls",
"Bind prior native marker to gate outputs again","Install verified native toolchain",
"Install verified Android SDK platform and build tools","Assemble exact reviewed source and compare actual ARM64 receipts",
"Apply reviewed native build controls and record immutable source stage","Build all four Android ABI installs offline (same source, separate outputs)",
"Stage exact local AAR with all four ABI/JNI checks","Assemble real source-built AAR and verify exact binary/asset hashes",
"Bind full AAR proof to exact source/build receipts","Compile and test app against exact local SDK (no vendor repository)",
"Install isolated emulator acceptance dependencies","Actual source-built SDK emulator API29 acceptance",
"Actual source-built SDK emulator API37.2 acceptance","Require both exact source SDK emulator results",
"Capture actual resolved release runtime artifacts and unsigned APK library inventory (offline)",
"Construct and re-open verified source-only engineering candidate","Bind full audited corresponding-source package BEFORE signing",
"Sign disposable verification APK with reviewed certificate (never publish)","Signed APK install and role smoke API29",
"Signed APK install and role smoke API37.2","Record actual completed signed verification (text only)"]
HOLD_STEPS=BASE_STEPS+["Read-only release target and draft preflight","Create held exact-byte challenge after all signed tests","Retain held verification evidence only (no binary assets)"]
need=b.need

def now():return dt.datetime.now(dt.timezone.utc)
def stamp(t):return t.strftime("%Y-%m-%dT%H:%M:%SZ")
def sha(raw):return hashlib.sha256(raw).hexdigest()
def row(path):
    need(path.is_file() and not path.is_symlink(),"exact regular local asset")
    with path.open("rb") as f:return {"size":path.stat().st_size,"sha256":hashlib.file_digest(f,"sha256").hexdigest()}

def gh(args, absent=False, *, label="GitHub read request", payload=None):
    # Never render arbitrary HTTP content, paths or terminal escapes.
    r=subprocess.run(["gh",*args],input=payload,capture_output=True,timeout=600)
    if r.returncode:
        if absent and r.returncode==1 and b"HTTP 404" in r.stderr:return None
        status=re.search(rb"HTTP ([1-5][0-9]{2})(?:\b|$)",r.stderr)
        code=status.group(1).decode() if status else "unavailable"
        raise b.Denied(f"{label} failed: exit={r.returncode}, HTTP={code}")
    return r.stdout

def api(path, absent=False, binary=False):
    prefix=path.split("?")[0]
    # Fixed operation classes only, not arbitrary URL or server error bodies.
    label=("read exact tag/ref" if prefix.startswith("git/ref/") else
           "read release inventory" if prefix.startswith("releases") else
           "read Actions artifact" if prefix.startswith("actions/artifacts/") else
           "read Actions run/job" if prefix.startswith("actions/runs/") else
           "read owner validation workflow" if prefix.startswith("actions/workflows/") else
           "read exact commit comparison" if prefix.startswith("compare/") else
           "read exact commit" if prefix.startswith("commits/") else
           "read exact decision file" if prefix.startswith("contents/") else "read repository")
    result=gh(["api",*(["--allow-escape-sequences"] if binary else []),"repos/"+REPO+"/"+path],absent,label=label)
    return result if binary or result is None else b.strict_json(result)

def write_release(method,path,body,label):
    # Used ONLY below fully verified, separately authorized same-run approval.
    return b.strict_json(gh(["api","--method",method,"repos/"+REPO+"/"+path,
        "--header","Content-Type: application/json","--input","-"],label=label,payload=json.dumps(body).encode()))

def upload_release_asset(release_id,name,path,expected):
    # Official binary upload endpoint: fixed TLS host, fixed repo/release ID,
    # no redirect following or token output. The file is streamed, not read
    # into memory or published before the distinct authorization.
    need(b.idstr(release_id) and name in b.ASSETS and row(path)==expected,"approved upload input")
    target="/repos/"+REPO+"/releases/"+release_id+"/assets?"+urllib.parse.urlencode({"name":name})
    conn=http.client.HTTPSConnection("uploads.github.com",timeout=600)
    try:
        with path.open("rb") as f:
            conn.request("POST",target,body=f,headers={"Authorization":"Bearer "+os.environ["GH_TOKEN"],
                "Accept":"application/vnd.github+json","Content-Type":"application/octet-stream",
                "Content-Length":str(expected["size"]),"User-Agent":"DarkLine-release-workflow"})
        response=conn.getresponse(); data=response.read(2_000_001)
        need(response.status==201,f"upload release asset {name} failed HTTP={response.status}")
        result=b.strict_json(data)
        need(result["name"]==name and result["state"]=="uploaded" and result["size"]==expected["size"] and result["digest"]=="sha256:"+expected["sha256"],"uploaded exact asset "+name)
        print("Remote upload verified: "+name,flush=True)
    finally:
        conn.close()

def controls_only(target):
    need(b.hexstr(target,40) and target!=SOURCE and ref("main")==target,"exact default branch release target")
    cmp=b.strict_json(gh(["api",f"repos/{REPO}/compare/{SOURCE}...{target}","--jq",'{status:.status,behind_by:.behind_by,merge_base_commit:{sha:.merge_base_commit.sha},files:[.files[]|{filename,status,previous_filename}]}'],label="read compact source/control diff"))
    need(cmp["status"]=="ahead" and cmp["behind_by"]==0 and cmp["merge_base_commit"]["sha"]==SOURCE and len(cmp["files"])<100,"exact combined controls ancestry")
    actual={x["filename"] for x in cmp["files"]}
    need(len(actual)==len(cmp["files"]) and actual==CONTROL_PATHS and all(x["status"] in ("added","modified") and not x.get("previous_filename") for x in cmp["files"]),"only exact independently reviewed release-control paths differ from app source")
    return sorted(actual)

def final_notes(base,control):
    raw=base.read_bytes();need(sha(raw)==NOTES and b.hexstr(control,40),"reviewed base notes and controls")
    suffix=(f"\n\n### Ревизии релиза / Release revisions\n\n"
        f"Тег `v1.0.0` указывает на проверенный совмещённый коммит управления релизом `{control}`. "
        f"Исходный код APK собран и протестирован из неизменяемой ревизии приложения `{SOURCE}`; "
        "поставляемый архив corresponding-source относится к этой ревизии. Между ней и тегом изменены только проверенные сценарии, документация и CI-контроль релиза, не исходный код приложения. "
        "Автоматический архив GitHub по тегу также содержит контроль релиза.\n\n"
        f"The `v1.0.0` tag identifies the reviewed combined release-control commit `{control}`. "
        f"The APK was built and tested from immutable application revision `{SOURCE}`; the accompanying corresponding-source archive identifies that application revision. "
        "Only reviewed release scripts, documentation and CI controls differ between the application revision and tag; application source is unchanged. The automatic GitHub tag archive includes the release controls.\n")
    return raw+suffix.encode("utf-8")

def run(id):return api("actions/runs/"+str(id))
def jobs(id,attempt):
    r=api(f"actions/runs/{id}/attempts/{attempt}/jobs?per_page=100")
    need(r["total_count"]==len(r["jobs"])<=100,"complete jobs page")
    return r["jobs"]
def job_by_name(rows,name):
    matches=[x for x in rows if x["name"]==name]
    need(len(matches)==1,"exact named job")
    return matches[0]
def step_success(j,expected):
    names=[x["name"] for x in j["steps"]]
    for n in expected:
        need(names.count(n)==1 and next(x for x in j["steps"] if x["name"]==n)["conclusion"]=="success","mandatory step not actually successful: "+n)
def trusted_run(r,path,head,branch,attempt):
    need(r["path"].split("@")[0]==path and r["head_sha"]==head and r["head_branch"]==branch and str(r["run_attempt"])==attempt and r["event"]=="push","exact workflow identity")
    for k in ("repository","head_repository"):
        need(str(r[k]["id"])==RID and r[k]["full_name"]==REPO,"exact workflow repo")
    need(r["actor"]["id"]==b.OWNER and r["triggering_actor"]["id"]==b.OWNER,"owner-triggered workflow")
def ref(branch):
    r=api("git/ref/heads/"+urllib.parse.quote(branch,safe="/"),absent=True)
    if r is None:return None
    need(r["ref"]=="refs/heads/"+branch and r["object"]["type"]=="commit" and b.hexstr(r["object"]["sha"],40),"exact ref")
    return r["object"]["sha"]
def zip_read(id,digest,names):
    meta=api("actions/artifacts/"+id)
    need(str(meta["id"])==id and meta["expired"] is False and meta["digest"]=="sha256:"+digest and 0<meta["size_in_bytes"]<=2_000_000,"exact text artifact metadata")
    raw=api("actions/artifacts/"+id+"/zip",binary=True)
    need(len(raw)==meta["size_in_bytes"] and sha(raw)==digest,"actual text ZIP digest")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        need(len(z.infolist())==len(names) and set(z.namelist())==names,"exact JSON members")
        result={}
        for i in z.infolist():
            need(not i.is_dir() and (i.external_attr>>16 & 0o170000) in (0,stat.S_IFREG) and not i.flag_bits&1 and 0<i.file_size<=2_000_000,"regular bounded member")
            data=z.read(i);need(len(data)==i.file_size,"member size");b.strict_json(data);result[i.filename]=data
    return meta,result

def proof_verify(files,held=False):
    receipt=b.strict_json(files["signed-verification-receipt.json"])
    p=b.strict_json(files["sdk-verification-provenance.json"])
    need(receipt["source_commit"]==p["app_commit"]==SOURCE and receipt["signing_certificate_sha256"]==p["signing_certificate_sha256"]==CERT,"source and cert")
    need(receipt["verification_control_commit"]==p["approval_commit"],"exact controls")
    for k in ("signed_emulator_verification_passed","source_bundle_digest_verified","verification_only"):
        need(receipt[k] is True,"actual signed receipt "+k)
    for k in ("publication_authorized","public_release_approved","launch_stable_release","physical_device_runtime_verified"):
        need(receipt[k] is False,"no premature publication flag")
    for k in ("signed_release_runtime_verified","signed_apk_payload_verified","android_emulator_runtime_verified","clean_archive_rebuild_preflight_verified","source_bundle_digest_verified","verification_only"):
        need(p[k] is True,"actual provenance "+k)
    for k in ("publication_authorized","public_release_approved","physical_device_runtime_verified"):
        need(p[k] is False,"no premature provenance flags")
    need(p["source_bundle_sha256"]==SOURCE_BUNDLE and p["notices_sha256"]==NOTICES,"reviewed corresponding source")
    assets=receipt["verified_exact_bytes"]; need(set(assets)==(b.ASSETS if held else FOUR),"exact asset set")
    need(assets["DarkLine-Phone.apk"]["sha256"]==p["signed_apk_sha256"] and assets["sdk-build-provenance.json"]=={"size":len(files["sdk-verification-provenance.json"]),"sha256":sha(files["sdk-verification-provenance.json"])},"asset proof bytes")
    need(assets["DarkLine-Phone-1.0.0-corresponding-source.tar.gz"]["sha256"]==SOURCE_BUNDLE and assets["THIRD_PARTY_NOTICES.txt"]["sha256"]==NOTICES,"actual source assets")
    need(set(receipt["retained_files"])==PROOFS-{"signed-verification-receipt.json"},"exact proof filenames")
    for k,v in receipt["retained_files"].items():
        need(v=={"size":len(files[k]),"sha256":sha(files[k])},"exact retained member "+k)
    t=p["signed_apk_toolchain_proof"]
    need(t["application_id"]=="com.darkline.phone" and t["version_code"]==1 and t["version_name"]=="1.0.0" and t["min_sdk"]==29 and t["signed_apk_sha256"]==p["signed_apk_sha256"] and t["signing_certificate_sha256"]==CERT and t["signed_apk_size"]==assets["DarkLine-Phone.apk"]["size"],"actual package identity")
    for k in ("normal_manifest_range_v3_verified","v2_block_verified","v2_v3_certificates_match","zipalign_16k_verified"):need(t[k] is True,"toolchain "+k)
    need(t["api24_27_runtime_verified"] is False and t["v2_block_verification_range"]==[24,27],"verification-only legacy range")
    need(sha((json.dumps(t,indent=2)+"\n").encode())==p["signed_apk_toolchain_proof_sha256"],"toolchain proof bytes")
    e=p["evidence"]
    need(e["sdk-build-provenance.json"]["complete_abi_set"] is True and set(e["sdk-build-provenance.json"]["abis"])=={"arm64-v8a","armeabi-v7a","x86","x86_64"},"four ABI SDK")
    need(e["source-sdk-emulator-acceptance.json"]["android_emulator_runtime_verified"] is True,"actual source SDK runtime")
    need(e["alias-class-source-correlation.json"]["alias_count"]==7 and e["alias-class-source-correlation.json"]["all_aliases_have_no_own_runtime_payload"] is True,"aliases")
    need(e["installed-ndk-notices-proof.json"]["required_installed_notice_and_version_texts_exact_match"] is True,"actual installed NDK notices")
    for api_level in ("29","37.2"):
        s=b.strict_json(files[f"signed-smoke-{api_level}.json"]); need(p["signed_smoke_results"][api_level]==s,"same signed smoke proof")
        need(s["api"]==api_level and s["source_commit"]==SOURCE and s["signed_apk_sha256"]==p["signed_apk_sha256"] and s["role_install_smoke_passed"] is True,"actual signed smoke")
        x=s["extra"]
        for k in ("role_revoke_reacquire_verified","launcher_without_roles_verified","same_version_signed_reinstall_setting_persisted","wrong_signature_same_version_rejected","installed_signed_apk_hash_verified"):need(x[k] is True,"actual signed probe "+k)
        for k in ("in_call_lock_screen_redaction_verified","higher_version_update_verified","physical_device_runtime_verified"):need(x[k] is False,"scope "+k)
        m=x["vibration_setting_marker"];need(m["before"] in ("true","false") and m["changed"] in ("true","false") and m["before"]!=m["changed"]==m["after_same_version_reinstall"]==m["after_wrong_signature_attempt"] and m["restored"]==m["before"],"actual reinstall marker")
        d=e[f"release-sip-probe/{api_level}/release-sip-privacy-proof.json"]
        for k in ("actual_stale_dtmf_record_and_active_keyguard_test_passed","production_and_debug_apk_bytes_unchanged","test_overlay_restored"):need(d[k] is True,"actual overlay "+k)
        need(d["privacy_overlay_patch_sha256"]=="e9b432448719fa3aae74c933c112d182fc185c6bda4a7c2e3b04ac155c6856fa" and d["exit_status"]==0,"exact overlay")
    return receipt,p

def prior():
    head=os.environ["GITHUB_SHA"]
    need(b.hexstr(head,40) and ref("main")==head,"current controls")
    controls_only(head)
    no_existing()
    print("Preflight exact default-target control diff and authenticated release inventory checked.")
    ancestry=api(f"compare/{PRIOR_CONTROL}...{head}")
    need(ancestry["status"]=="ahead" and ancestry["merge_base_commit"]["sha"]==PRIOR_CONTROL,"previous verified controls ancestry")
    r=run(PRIOR_RUN); trusted_run(r,".github/workflows/release-verification.yml",PRIOR_CONTROL,"main","1")
    need(r["status"]=="completed" and r["conclusion"]=="success","previous actual signed success")
    j=job_by_name(jobs(PRIOR_RUN,"1"),"assemble");need(j["conclusion"]=="success","previous actual build success")
    step_success(j,BASE_STEPS+["Retain completed verification evidence only (no binary assets)"])
    metadata,f=zip_read(PRIOR_ARTIFACT,PRIOR_ARCHIVE,PROOFS)
    w=metadata["workflow_run"];need(str(w["id"])==PRIOR_RUN and str(w["repository_id"])==str(w["head_repository_id"])==RID and w["head_sha"]==PRIOR_CONTROL,"previous artifact run")
    need(sha(f["signed-verification-receipt.json"])==PRIOR_RECEIPT and sha(f["sdk-verification-provenance.json"])==PRIOR_PROVENANCE,"previous exact receipt/provenance")
    receipt,p=proof_verify(f);need(receipt["verification_run_id"]==PRIOR_RUN and receipt["verification_run_attempt"]=="1" and receipt["verification_control_commit"]==PRIOR_CONTROL and receipt["signed_apk_retained"] is False,"previous nonpublishing gate")
    print("Independent previously completed signed verification evidence verified; no publication decision.")
    return receipt

def preflight():
    controls_only(os.environ["APPROVAL_SHA"])
    no_existing()
    print("Read-only authenticated exact release target and no existing draft/tag verified.")

def challenge_create():
    scratch=P.Path(os.environ["RUNNER_TEMP"])/"dlp-final-release"; out=P.Path("verification-evidence")
    proof={k:(out/k).read_bytes() for k in PROOFS}; receipt,p=proof_verify(proof)
    control=os.environ["APPROVAL_SHA"]; rid=os.environ["GITHUB_RUN_ID"]; attempt=os.environ["GITHUB_RUN_ATTEMPT"]
    need(p["approval_commit"]==control and receipt["verification_run_id"]==rid and receipt["verification_run_attempt"]==attempt,"current exact run")
    changed=controls_only(control)
    # Record exact distinction before constructing the new six-asset challenge.
    p["release_tag_target_commit"]=control
    p["release_target_scope"]="combined reviewed release controls at exact default branch; APK source remains immutable app_commit"
    p["release_target_controls_only_paths"]=changed
    prov=(json.dumps(p,indent=2)+"\n").encode()
    (out/"sdk-verification-provenance.json").write_bytes(prov)
    (P.Path("release-source")/"sdk-build-provenance.json").write_bytes(prov)
    receipt["retained_files"]["sdk-verification-provenance.json"]=row(out/"sdk-verification-provenance.json")
    receipt["verified_exact_bytes"]["sdk-build-provenance.json"]=row(P.Path("release-source")/"sdk-build-provenance.json")
    for n in FOUR-{"DarkLine-Phone.apk"}:shutil.copyfile(P.Path("release-source")/n,scratch/n)
    assets={k:row(scratch/k) for k in FOUR};need(assets==receipt["verified_exact_bytes"],"held assets exact")
    (scratch/"DarkLine-Phone.apk.sha256").write_text(assets["DarkLine-Phone.apk"]["sha256"]+"  DarkLine-Phone.apk\n")
    order=["DarkLine-Phone.apk","DarkLine-Phone-1.0.0-corresponding-source.tar.gz","THIRD_PARTY_NOTICES.txt","sdk-build-provenance.json"]
    (scratch/"SHA256SUMS").write_text("".join(assets[n]["sha256"]+"  "+n+"\n" for n in order))
    for n in b.ASSETS-FOUR:assets[n]=row(scratch/n)
    notes_bytes=final_notes(P.Path("release-approval/docs/RELEASE-NOTES-1.0.md"),control)
    (scratch/"FINAL-RELEASE-NOTES.md").write_bytes(notes_bytes);notes=sha(notes_bytes)
    receipt["schema"]="darkline-held-release-verified-evidence-v1"; del receipt["signed_apk_retained"]
    receipt["signed_apk_retained_in_ci_workspace_only"]=True;receipt["signed_apk_publicly_uploaded"]=False;receipt["verified_exact_bytes"]=assets
    receipt["release_target_commit"]=control
    f=out/"signed-verification-receipt.json";f.write_text(json.dumps(receipt,indent=2)+"\n")
    j=job_by_name(jobs(rid,attempt),"assemble");need(j["status"]=="in_progress","real held job")
    opened=now(); end=opened+b.MAX_HOLD
    c={"schema":"darkline-held-release-challenge-v1","repo":REPO,"repository_id":RID,"source_commit":SOURCE,"control_commit":control,"release_target_commit":control,
       "run_id":rid,"attempt":attempt,"job_id":str(j["id"]),"nonce":secrets.token_hex(32),"opened_utc":stamp(opened),"expires_utc":stamp(end),
       "signed_receipt_sha256":row(f)["sha256"],"certificate_sha256":CERT,"release_notes_sha256":notes,"assets":assets,
       "publication_authorized":False,"public_release_approved":False}
    b.validate_challenge(c,now()); b.validate_hold_receipt(c,f.read_bytes())
    (out/"held-release-challenge.json").write_text(json.dumps(c,indent=2)+"\n")
    print("Actual held evidence ready for independent post-test review; no publication authorization.")

def held_evidence(record):
    id=record["hold_artifact_id"]; dig=record["hold_artifact_sha256"];need(b.idstr(id) and b.hexstr(dig,64),"artifact identity")
    meta,f=zip_read(id,dig,PROOFS|{"held-release-challenge.json"})
    raw=f["held-release-challenge.json"];c=b.strict_json(raw)
    created=b.validate_record(c,raw,record,meta,now()); b.validate_hold_receipt(c,f["signed-verification-receipt.json"]);proof_verify(f,held=True)
    need(c["repo"]==REPO and c["repository_id"]==RID and c["source_commit"]==SOURCE and c["certificate_sha256"]==CERT and c["release_target_commit"]==c["control_commit"],"exact held identity")
    v=b.strict_json(f["sdk-verification-provenance.json"]);need(v["release_tag_target_commit"]==c["release_target_commit"] and v["release_target_controls_only_paths"]==controls_only(c["release_target_commit"]),"exact combined target provenance")
    r=run(c["run_id"]);trusted_run(r,b.HELD_WORKFLOW,c["control_commit"],"main",c["attempt"])
    j=job_by_name(jobs(c["run_id"],c["attempt"]),"assemble")
    need(str(j["id"])==c["job_id"] and j["status"]=="in_progress","actual held job active")
    step_success(j,HOLD_STEPS)
    return c,r,j,created

def commit_diff(head,control):
    need(b.hexstr(head,40),"approval commit")
    commit=api("commits/"+head)
    need(commit["sha"]==head and [x["sha"] for x in commit["parents"]]==[control],"exact post-test commit parent")
    fs=commit["files"];need(len(fs)==1 and fs[0]["filename"]==b.AUTH_PATH and fs[0]["status"]=="added","authorization-only commit")
    return commit

def get_record(head):
    d=api("contents/"+b.AUTH_PATH+"?ref="+head)
    need(d["type"]=="file" and d["encoding"]=="base64" and d["size"]<=100_000,"bounded approval bytes")
    raw=base64.b64decode(d["content"].replace("\n",""),validate=True)
    need(len(raw)==d["size"],"exact approval bytes")
    return b.strict_json(raw)

def owner_validate():
    need(os.environ["GITHUB_EVENT_NAME"]=="push" and os.environ["GITHUB_ACTOR_ID"]==str(b.OWNER),"owner authenticated push")
    event=b.strict_json(P.Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes());head=os.environ["GITHUB_SHA"]
    record=get_record(head)
    c,r,j,created=held_evidence(record); commit=commit_diff(head,c["control_commit"])
    b.validate_owner_event(c,event,commit,[b.AUTH_PATH],created,now())
    need(ref("main")==c["control_commit"] and ref(b.branch(c))==head,"current refs exact")
    need(sha(final_notes(P.Path("docs/RELEASE-NOTES-1.0.md"),c["release_target_commit"]))==c["release_notes_sha256"],"exact final notes bytes")
    no_existing()
    print("Owner-only post-test exact-byte authorization validated; this workflow has no write permissions.")

def no_existing():
    releases=api("releases?per_page=100")
    need(len(releases)<100 and not any(x["tag_name"]==TAG for x in releases),"existing release or incomplete listing")
    need(api("git/ref/tags/"+TAG,absent=True) is None,"existing tag")

def owner_run(c,head):
    q=urllib.parse.urlencode({"branch":b.branch(c),"event":"push","head_sha":head,"per_page":100})
    x=api("actions/workflows/held-release-owner-authorization.yml/runs?"+q)
    need(x["total_count"]==len(x["workflow_runs"])<=1,"ambiguous owner workflow")
    if not x["workflow_runs"]:return None
    r=x["workflow_runs"][0]
    if r["status"]!="completed":return None
    need(r["conclusion"]=="success","owner validation did not succeed")
    j=job_by_name(jobs(str(r["id"]),str(r["run_attempt"])),"validate-owner-decision")
    need(j["conclusion"]=="success","owner validation job not successful")
    step_success(j,["Validate actual owner decision against held evidence"])
    return r

def check_assets(c,scratch):
    need({k:row(scratch/k) for k in b.ASSETS}==c["assets"],"held assets changed")
    notes=final_notes(P.Path("release-approval/docs/RELEASE-NOTES-1.0.md"),c["release_target_commit"])
    need((scratch/"FINAL-RELEASE-NOTES.md").read_bytes()==notes and sha(notes)==c["release_notes_sha256"],"notes changed")

def hold():
    scratch=P.Path(os.environ["RUNNER_TEMP"])/"dlp-final-release"; out=P.Path("verification-evidence")
    raw=(out/"held-release-challenge.json").read_bytes(); c=b.strict_json(raw)
    artifact_id=os.environ["HOLD_ARTIFACT_ID"]; artifact_digest=os.environ["HOLD_ARTIFACT_DIGEST"].removeprefix("sha256:")
    need(b.idstr(artifact_id) and b.hexstr(artifact_digest,64),"actual upload ID/digest")
    meta,files=zip_read(artifact_id,artifact_digest,PROOFS|{"held-release-challenge.json"})
    need(files["held-release-challenge.json"]==raw and all(files[k]==(out/k).read_bytes() for k in PROOFS),"remote exact challenge and proof bytes")
    b.validate_hold_receipt(c,files["signed-verification-receipt.json"])
    deadline=time.monotonic()+max(0,(b.utc(c["expires_utc"])-now()).total_seconds())
    def poll():
        b.validate_challenge(c,now()); need(ref("main")==c["control_commit"],"main moved")
        head=ref(b.branch(c))
        if head is None or head==c["control_commit"]:return None
        commit_diff(head,c["control_commit"]); rec=get_record(head)
        need(rec["hold_artifact_id"]==artifact_id and rec["hold_artifact_sha256"]==artifact_digest,"approval actual held artifact")
        c2,r,j,created=held_evidence(rec);need(c2==c,"exact challenge mismatch")
        auth=owner_run(c,head)
        if auth is None:return None
        b.validate_owner_run(c,auth,head,created,now())
        return head,rec,auth
    print("Awaiting independent owner post-test decision, bounded by exact challenge expiry.",flush=True)
    head,rec,auth=b.wait_bounded(poll,time.monotonic,time.sleep,deadline)
    # Every consequential write remains below this independent authorization.
    # Reacquire actual owner status, held run status, current branch, prior
    # proof, exact current assets and absence of existing release/tag.
    c2,r,j,created=held_evidence(rec);need(c2==c,"held evidence changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    no_existing();b.validate_held_run(c,r,j,ref("main"),ref(b.branch(c)),head,now(),False,False)
    check_assets(c,scratch)
    subprocess.run(["python3","-B","release-approval/scripts/verify-signed-apk-toolchain.py",
        "--tools",os.environ["ANDROID_HOME"]+"/build-tools/36.0.0","--apk",str(scratch/"DarkLine-Phone.apk"),
        "--expected-certificate",CERT,"--out",str(scratch/"post-owner-toolchain-proof.json")],check=True)
    need(row(scratch/"post-owner-toolchain-proof.json")==row(scratch/"signed-toolchain-proof.json"),"same signed toolchain proof")
    b.validate_challenge(c,now());need(ref("main")==c["control_commit"] and ref(b.branch(c))==head,"owner/repo changed")
    no_existing()
    # Owner now expressly approved these exact six byte identities and notes.
    target=c["release_target_commit"];controls_only(target)
    notes=(scratch/"FINAL-RELEASE-NOTES.md").read_text(encoding="utf-8")
    print("Create draft for exact owner-authorized default controls target",flush=True)
    created_release=write_release("POST","releases",{"tag_name":TAG,"target_commitish":target,"name":"DarkLine Phone 1.0.0","body":notes,"draft":True,"prerelease":False},"create exact target draft")
    release_id=str(created_release["id"])
    need(b.idstr(release_id) and created_release["draft"] is True and created_release["tag_name"]==TAG and created_release["target_commitish"]==target,"created exact draft metadata")
    for name in sorted(b.ASSETS):
        b.validate_challenge(c,now());need(ref("main")==target and ref(b.branch(c))==head,"approval or target ref changed before upload")
        upload_release_asset(release_id,name,scratch/name,c["assets"][name])
    def release_state(draft):
        rows=api("releases?per_page=100"); matches=[x for x in rows if x["tag_name"]==TAG]
        need(len(rows)<100 and len(matches)==1,"exact remote release record")
        info=api("releases/"+str(matches[0]["id"]))
        need(info["draft"] is draft and info["prerelease"] is False and info["target_commitish"]==target and info["tag_name"]==TAG and str(info["id"])==release_id and sha(info["body"].encode("utf-8"))==c["release_notes_sha256"],"exact remote release state")
        assets=info["assets"];need(len(assets)==len(b.ASSETS) and {a["name"] for a in assets}==b.ASSETS,"exact remote asset set")
        for a in assets:
            x=c["assets"][a["name"]];need(a["state"]=="uploaded" and a["size"]==x["size"] and a["digest"]=="sha256:"+x["sha256"],"remote asset digest")
        return info
    draft=release_state(True)
    # Distinct final check after upload: no stale/ref-revoked/expired approval.
    c2,r,j,created=held_evidence(rec);need(c2==c,"held evidence changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    need(ref("main")==c["control_commit"] and ref(b.branch(c))==head,"owner/repo changed")
    check_assets(c,scratch)
    tagref=api("git/ref/tags/"+TAG,absent=True);need(tagref is None or (tagref["object"]["type"]=="commit" and tagref["object"]["sha"]==target),"unexpected release tag")
    print("Publish exact remotely verified draft",flush=True)
    result=write_release("PATCH",f"releases/{release_id}",{"draft":False},"publish exact verified draft")
    need(str(result["id"])==release_id and result["draft"] is False,"actual publish result")
    final=release_state(False);tagref=api("git/ref/tags/"+TAG)
    need(tagref["object"]["type"]=="commit" and tagref["object"]["sha"]==target,"published exact combined controls tag")
    need(final["id"]==draft["id"],"release identity changed")
    print("Published exact independently authorized release: https://github.com/"+REPO+"/releases/tag/"+TAG,flush=True)

if __name__=="__main__":
    try:
        mode=sys.argv[1]
        {"prior":prior,"preflight":preflight,"challenge":challenge_create,"owner":owner_validate,"hold":hold}[mode]()
    except (b.Denied,KeyError,ValueError,OSError,subprocess.SubprocessError,zipfile.BadZipFile) as e:
        print("Held release control failed closed: "+(str(e) if type(e) is b.Denied else type(e).__name__),file=sys.stderr)
        raise SystemExit(1)
