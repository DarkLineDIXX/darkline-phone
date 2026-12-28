#!/usr/bin/env python3
"""Exact lean held verification; no writes before independent actual same-run owner decision."""
import base64
import datetime as dt
import hashlib
import http.client
import io
import json
import os
import pathlib as P
import re
import stat
import subprocess
import sys
import tarfile
import time
import urllib.parse
import zipfile
import held111_lean_binding as b
import held111_lean_evidence as e
from release_profile import require_patch
require_patch()
REPO=b.REPO
RID=e.RID
CERT=e.CERT
TAG="v1.1.1"
need=b.need
REQUEST="docs/RELEASE-1.1.1-LEAN-VERIFY-REQUEST.json"
NOTES="docs/RELEASE-NOTES-1.1.1-LEAN.md"
CONTROL_ALLOWED={REQUEST,NOTES,".github/workflows/held-release111-lean.yml",
 ".github/workflows/held-release111-lean-owner.yml","scripts/release11/held111_lean_binding.py",
 "scripts/release11/held111_lean_control.py","scripts/release11/held111_lean_evidence.py",
 "scripts/release11/sign_lean111.sh","scripts/release11/test_held111_lean.py"}
ENGINEERING_STEPS=[
"Verify explicit lean engineering scope and exact immutable source",
"Actual app compile, JVM tests, lint and one lean unsigned universal APK",
"Actual offline dependency/native/source and selected original license texts",
"Actual clean offline compile from deterministic source archive",
"Actual API29 baseline, diagnostics, UI and process-death backup",
"Actual API37.2 baseline, diagnostics, UI and process-death backup",
"Require both actual lean emulator outcomes and verified receipts"]
HOLD_STEPS=ENGINEERING_STEPS[1:]+["Read-only exact lean release target preflight",
 "Bind actual same-run source and clean review evidence before signing",
 "Sign one disposable universal APK with reviewed owner certificate",
 "Verify exact public 1.1.0 APK for real manual upgrade fixture",
 "Actual signed manual higher-version upgrade API29",
 "Actual signed manual higher-version upgrade API37.2",
 "Create actual held lean challenge after all same-run signed tests",
 "Retain exact held lean proof text only"]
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

def no_existing():
    releases=api("releases?per_page=100")
    need(len(releases)<100 and not any(x["tag_name"]==TAG for x in releases),"existing release or incomplete listing")
    need(api("git/ref/tags/"+TAG,absent=True) is None,"existing tag")

def owner_run(c,head):
    q=urllib.parse.urlencode({"branch":b.branch(c),"event":"push","head_sha":head,"per_page":100})
    x=api("actions/workflows/held-release111-lean-owner.yml/runs?"+q)
    need(x["total_count"]==len(x["workflow_runs"])<=1,"ambiguous owner workflow")
    if not x["workflow_runs"]:return None
    r=x["workflow_runs"][0]
    if r["status"]!="completed":return None
    need(r["conclusion"]=="success","owner validation did not succeed")
    j=job_by_name(jobs(str(r["id"]),str(r["run_attempt"])),"validate-owner-decision")
    need(j["conclusion"]=="success","owner validation job not successful")
    step_success(j,["Validate actual owner decision against held evidence"])
    return r

def controls_only(request, target):
    source=request["source_commit"]
    need(b.hexstr(source,40) and b.hexstr(target,40) and source!=target and ref("main")==target,"exact release source/control/default branch")
    change=request["control_paths"]
    need(type(change) is list and len(change)==len(set(change)) and set(change)<=CONTROL_ALLOWED and REQUEST in change and NOTES in change,"explicit reviewed control-only path allowlist")
    cmp=b.strict_json(gh(["api",f"repos/{REPO}/compare/{source}...{target}","--jq",
        '{status:.status,behind_by:.behind_by,merge_base_commit:{sha:.merge_base_commit.sha},files:[.files[]|{filename,status,previous_filename}]}'],label="read compact 1.1 source/control diff"))
    need(cmp["status"]=="ahead" and cmp["behind_by"]==0 and cmp["merge_base_commit"]["sha"]==source and len(cmp["files"])<100,"exact control-only ancestry")
    actual={x["filename"] for x in cmp["files"]}
    need(len(actual)==len(cmp["files"]) and actual==set(change) and all(x["status"] in ("added","modified") and not x.get("previous_filename") for x in cmp["files"]),"exact reviewed 1.1 controls only")
    return sorted(actual)


def exact_prior_artifact(id,dig,run_row,expected_name,limit):
    need(b.idstr(id) and b.hexstr(dig,64),"reviewed engineering artifact identity")
    meta=api("actions/artifacts/"+id)
    w=meta["workflow_run"]
    need(str(meta["id"])==id and meta["name"]==expected_name and meta["digest"]=="sha256:"+dig and meta["expired"] is False and
         str(w["id"])==str(run_row["id"]) and str(w["repository_id"])==str(w["head_repository_id"])==RID and
         w["head_sha"]==run_row["head_sha"] and w["head_branch"]==run_row["head_branch"] and
         0<meta["size_in_bytes"]<=limit,"exact actual engineering artifact metadata")
    raw=api("actions/artifacts/"+id+"/zip",binary=True)
    need(len(raw)==meta["size_in_bytes"] and sha(raw)==dig,"actual artifact ZIP bytes")
    return raw


def archive_members(raw,max_member,max_total):
    result={};total=0
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        for m in z.infolist():
            p=P.PurePosixPath(m.filename)
            need(not p.is_absolute() and p.as_posix()==m.filename and ".." not in p.parts and "\\" not in m.filename and
                 m.filename not in result and not m.is_dir() and not m.flag_bits&1 and
                 (m.external_attr>>16 & 0o170000) in (0,stat.S_IFREG) and 0<m.file_size<=max_member,"regular bounded artifact ZIP entry")
            total+=m.file_size;need(total<=max_total,"artifact expanded byte limit")
            data=z.read(m);need(len(data)==m.file_size,"artifact member size")
            result[m.filename]=data
    return result


def unique_member(files,suffix):
    matches=[data for name,data in files.items() if name==suffix or name.endswith("/"+suffix)]
    need(len(matches)==1,"exact artifact member "+suffix)
    return matches[0]


def review_prior(request,control):
    need(request["schema"]=="darkline-1.1.1-lean-held-verification-request-v1" and request["verification_only"] is True and
         request["verification_signing_authorized"] is True and request["source_reviewed_after_actual_engineering"] is True and
         request["public_release_approved"] is False and request["launch_stable_release"] is False and request["publication_authorized"] is False,"verification-only prior review")
    controls_only(request,control);no_existing()
    runid=request["engineering_run_id"];attempt=request["engineering_attempt"];jid=request["engineering_job_id"]
    need(all(b.idstr(x) for x in (runid,attempt,jid)),"exact engineering run identity")
    r=run(runid)
    need(request["engineering_workflow_path"]==".github/workflows/release111-lean-engineering.yml" and request["engineering_branch"]=="work/1.1.1-integration","expected lean workflow")
    trusted_run(r,request["engineering_workflow_path"],request["source_commit"],request["engineering_branch"],attempt)
    need(r["status"]=="completed" and r["conclusion"]=="success","actual prior engineering succeeded")
    j=job_by_name(jobs(runid,attempt),"verify");need(str(j["id"])==jid and j["conclusion"]=="success","actual prior verify job")
    step_success(j,ENGINEERING_STEPS+["Retain sanitized actual engineering text evidence only","Retain exact source-only archive and review inventory (not APK)"])
    raw=exact_prior_artifact(request["engineering_text_artifact_id"],request["engineering_text_artifact_sha256"],r,"1.1.1-lean-engineering-text-evidence",20_000_000)
    sr=exact_prior_artifact(request["engineering_source_artifact_id"],request["engineering_source_artifact_sha256"],r,"1.1.1-lean-source-review-candidate",100_000_000)
    text=archive_members(raw,10_000_000,100_000_000);sources=archive_members(sr,100_000_000,130_000_000)
    need(all(n.endswith(".json") for n in text),"text only engineering report")
    pr=unique_member(text,"SOURCE-REVIEW-PREVIEW.json");cr=unique_member(text,"clean-rebuild-proof.json")
    need(sha(pr)==request["engineering_preview_sha256"] and sha(cr)==request["engineering_clean_proof_sha256"] and pr==unique_member(sources,"SOURCE-REVIEW-PREVIEW.json"),"exact reviewed source/clean preview")
    p=b.strict_json(pr);c=b.strict_json(cr);e.validate_source(request,p,c)
    expected={n:unique_member(sources,n) for n in ("RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json","THIRD_PARTY_NOTICES.txt","NOTICE-ORIGIN-INDEX.json","SOURCE-REVIEW-PREVIEW.json","DarkLine-Phone-1.1.1-corresponding-source-CANDIDATE.tar.gz")}
    need(len(sources)==len(expected)==7,"exact source-only ZIP member set")
    tar=expected["DarkLine-Phone-1.1.1-corresponding-source-CANDIDATE.tar.gz"]
    need({"size":len(tar),"sha256":sha(tar)}==p["source_archive"],"actual source archive")
    metadata={n:expected[n] for n in p["metadata_sha256"]}
    need(set(metadata)=={"RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json","THIRD_PARTY_NOTICES.txt","NOTICE-ORIGIN-INDEX.json"} and {n:sha(v) for n,v in metadata.items()}==p["metadata_sha256"],"exact source metadata")
    manifest=json.loads(metadata["RELEASE-SOURCE-INVENTORY.json"]);need(manifest["schema"]=="darkline-1.1-lean-source-inventory-v1" and manifest["app_commit"]==request["source_commit"] and manifest["source_package_complete"] is False and manifest["public_release_approved"] is False,"source manifest scope")
    listed={x["path"]:x for x in manifest["files"]};need(len(listed)==len(manifest["files"])==p["source_files"] and all(n.startswith(("app/","supplement/")) for n in listed),"source inventory count/scope")
    e.validate_legal_review(request)
    need(all(listed.get("app/"+path,{}).get("sha256")==digest for path,digest in request["legal_document_sha256"].items()),"exact reviewed legal documents in corresponding source")
    doc_commit=request["diagnostics_document_url"].split("/blob/")[1].split("/")[0]
    doc=b.strict_json(gh(["api",f"repos/{REPO}/contents/docs/legal/diagnostics-consent-v6.md?ref={doc_commit}"],label="read exact immutable reviewed diagnostics document"))
    need(doc["type"]=="file" and doc["encoding"]=="base64" and doc["path"]=="docs/legal/diagnostics-consent-v6.md","immutable diagnostics document identity")
    doc_raw=base64.b64decode(doc["content"].replace("\n",""),validate=True)
    need(len(doc_raw)==doc["size"] and sha(doc_raw)==request["legal_document_sha256"]["docs/legal/diagnostics-consent-v6.md"],"immutable diagnostics document exact bytes")
    need(listed.get("app/"+e.LEGAL_MANIFEST,{}).get("sha256")==request["legal_policy_manifest_sha256"],"exact versioned legal-status manifest in source")
    policy_path="app/app/src/main/java/com/darkline/phone/diagnostics/DiagnosticConsent.kt"
    need(policy_path in listed,"exact diagnostics policy source included")
    seen=set();total=0
    with tarfile.open(fileobj=io.BytesIO(tar),mode="r:gz") as t:
        for m in t:
            q=P.PurePosixPath(m.name)
            need(m.isreg() and not m.issparse() and not q.is_absolute() and q.as_posix()==m.name and ".." not in q.parts and m.name not in seen and 0<=m.size<=100_000_000 and m.mode in (420,493),"bounded regular source row")
            seen.add(m.name);total+=m.size;need(total<=380_000_000,"source size limit")
            data=t.extractfile(m).read()
            if m.name in metadata:need(data==metadata[m.name] and m.mode==420,"source metadata exact")
            else:
                row=listed[m.name];need(len(data)==row["size"] and sha(data)==row["sha256"] and m.mode==row["mode"],"actual source member")
                need(b"\0" not in data and not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$",data),"nontext/private key source")
                data.decode("utf-8")
                if m.name=="app/"+e.LEGAL_MANIFEST:
                    e.validate_legal_manifest(request,b.strict_json(data))
                if m.name==policy_path:
                    policy=data.decode("utf-8")
                    literals={"DOCUMENT_ID":"DP-DIAG-6","DOCUMENT_URL":request["diagnostics_document_url"],
                        "DOCUMENT_SHA256":request["legal_document_sha256"]["docs/legal/diagnostics-consent-v6.md"]}
                    for key,value in literals.items():
                        need(len(re.findall(r"\b"+key+r'\s*(?::\s*String)?\s*=\s*"'+re.escape(value)+r'"',policy))==1,"exact diagnostics policy literal "+key)
                    enabled="true" if request["diagnostics_external_handoff_enabled"] else "false"
                    need(len(re.findall(r"\bEXTERNAL_MAIL_AVAILABLE\s*(?::\s*Boolean)?\s*=\s*"+enabled+r"\b",policy))==1,"actual diagnostics external handoff policy")
                    need(len(re.findall(r"\bREVISION\s*(?::\s*Int)?\s*=\s*6\b",policy))==1,"actual diagnostics document revision")
        need(seen==set(listed)|set(metadata),"all source members")
    for key,name in (("native_origin_proof_sha256","native-origin-proof.json"),("alias_proof_sha256","alias-proof.json")):need(sha(unique_member(text,name))==p[key],"actual source/native alias proof")
    static=b.strict_json(unique_member(text,"universal-static-proof.json"))
    need(static["source_commit"]==request["source_commit"] and static["unsigned"]==p["current_unsigned"] and static["all_signed_static_verified"] is False and static["exact_reviewed_native_origins"] is True and static["generated_vcs_metadata_absent"] is True and static["no_sip_sdk_runtime"] is True,"actual current unsigned proof")
    cov=b.strict_json(unique_member(text,"runtime-coverage-precheck.json"))
    need(cov["source_commit"]==request["source_commit"] and cov["actual_selected_byte_source_coverage_precheck_passed"] is True and cov["selected_component_count"]==p["actual_components"] and cov["selected_unique_artifact_count"]==p["actual_artifacts"] and not cov["unknown_or_forbidden_selected_coordinates"] and not cov["unknown_selected_artifact_ids"] and not cov["changed_component_artifact_sets"],"actual reviewed lean source coverage")
    for api in e.APIS:
        rr=unique_member(text,f"runtime/{api}/runtime-acceptance.json");bb=unique_member(text,f"runtime/{api}/baseline-proof.json")
        rt=b.strict_json(rr);base=b.strict_json(bb);e.validate_runtime(rt,base,api,request["source_commit"],request["diagnostics_external_handoff_enabled"]);need(rt["baseline_proof_sha256"]==sha(bb),"actual baseline bytes")
        need(request["engineering_runtime_proof_sha256"][api]==sha(rr),"independent actual runtime proof binding")
    print("Actual prior lean source/runtime and clean engineering artifact bytes independently verified; no publication authorization.")
    return request

def held_evidence(record,request):
    id=record["hold_artifact_id"]; dig=record["hold_artifact_sha256"]
    need(b.idstr(id) and b.hexstr(dig,64),"held artifact identity")
    meta,f=zip_read(id,dig,e.PROOF_FILES|{e.RECEIPT,e.CHALLENGE})
    raw=f[e.CHALLENGE];c=b.strict_json(raw)
    created=b.validate_record(c,raw,record,meta,now())
    c2,receipt,p=e.validate_artifact(f,now());need(c2==c,"exact held challenge")
    e.validate_source(request,p["source_review_preview"],p["clean_rebuild_proof"])
    e.validate_legal_provenance(request,p)
    need(c["repo"]==REPO and c["repository_id"]==RID and c["source_commit"]==request["source_commit"] and c["certificate_sha256"]==CERT,
         "held actual source/cert")
    controls_only(request,c["control_commit"])
    r=run(c["run_id"]);trusted_run(r,b.HELD_WORKFLOW,c["control_commit"],"main",c["attempt"])
    actual_jobs=jobs(c["run_id"],c["attempt"])
    gate=job_by_name(actual_jobs,"gate");need(gate["conclusion"]=="success","actual independent held preflight success")
    step_success(gate,["Verify independently reviewed actual 1.1 source and clean engineering evidence"])
    j=job_by_name(actual_jobs,"assemble")
    need(str(j["id"])==c["job_id"] and j["status"]=="in_progress","actual held job active")
    step_success(j,HOLD_STEPS)
    return c,r,j,created


def owner_validate():
    need(os.environ["GITHUB_EVENT_NAME"]=="push" and os.environ["GITHUB_ACTOR_ID"]==str(b.OWNER),"owner-only push")
    event=b.strict_json(P.Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes());head=os.environ["GITHUB_SHA"]
    request=e.read(P.Path(REQUEST));record=get_record(head)
    c,r,j,created=held_evidence(record,request);commit=commit_diff(head,c["control_commit"])
    b.validate_owner_event(c,event,commit,[b.AUTH_PATH],created,now())
    need(ref("main")==c["control_commit"] and ref(b.branch(c))==head,"exact refs")
    need(sha(e.final_notes(P.Path(NOTES),request,c["release_target_commit"]))==c["release_notes_sha256"],"exact final notes")
    no_existing()
    print("Independent current 1.1 owner exact-byte decision validated; this workflow has no write permission.")


def check_assets(c,scratch,request,notes):
    need({k:row(scratch/k) for k in b.ASSETS}==c["assets"],"held exact 6 assets changed")
    need((scratch/"FINAL-RELEASE-NOTES.md").read_bytes()==e.final_notes(notes,request,c["release_target_commit"]) and
         row(scratch/"FINAL-RELEASE-NOTES.md")["sha256"]==c["release_notes_sha256"],"reviewed exact final notes changed")


def hold_draft():
    # Local draft deliberately NOT invoked or committed before actual 1.1
    # engineering proof is independently reviewed; owner approval cannot be
    # provided by this script. All REST writes below require actual separate
    # post-test owner workflow success and repeated exact asset/ref checks.
    request=e.read(P.Path(os.environ["RELEASE11_REQUEST"]))
    notes=P.Path(os.environ["RELEASE11_NOTES"])
    scratch=P.Path(os.environ["RELEASE11_SCRATCH"])
    out=P.Path(os.environ["RELEASE11_EVIDENCE"])
    raw=(out/e.CHALLENGE).read_bytes();c=b.strict_json(raw)
    artifact_id=os.environ["HOLD_ARTIFACT_ID"];artifact_digest=os.environ["HOLD_ARTIFACT_DIGEST"].removeprefix("sha256:")
    need(b.idstr(artifact_id) and b.hexstr(artifact_digest,64),"actual held artifact upload")
    meta,files=zip_read(artifact_id,artifact_digest,e.PROOF_FILES|{e.RECEIPT,e.CHALLENGE})
    need(files[e.CHALLENGE]==raw and all(files[k]==(out/k).read_bytes() for k in files),"remote exact locally retained text proof")
    e.validate_artifact(files,now())
    deadline=time.monotonic()+max(0,(b.utc(c["expires_utc"])-now()).total_seconds())
    def poll():
        b.validate_challenge(c,now());need(ref("main")==c["control_commit"],"main changed")
        head=ref(b.branch(c))
        if head is None or head==c["control_commit"]:return None
        commit_diff(head,c["control_commit"]);rec=get_record(head)
        need(rec["hold_artifact_id"]==artifact_id and rec["hold_artifact_sha256"]==artifact_digest,"owner approval exact artifact")
        c2,r,j,created=held_evidence(rec,request);need(c2==c,"held challenge changed")
        auth=owner_run(c,head)
        if auth is None:return None
        b.validate_owner_run(c,auth,head,created,now())
        return head,rec,auth
    print("Await exact post-test owner authorization; bounded deadline; no early writes.",flush=True)
    head,rec,auth=b.wait_bounded(poll,time.monotonic,time.sleep,deadline)
    c2,r,j,created=held_evidence(rec,request);need(c2==c,"held challenge changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    no_existing();b.validate_held_run(c,r,j,ref("main"),ref(b.branch(c)),head,now(),False,False)
    check_assets(c,scratch,request,notes)
    # Reverify same exact universal signed APK against actual unsigned and resolved native proof.
    subprocess.run([sys.executable,"-B","scripts/release11/lean_apk.py","--metadata",os.environ["RELEASE11_UNSIGNED_METADATA"],
        "--native-origin",os.environ["RELEASE11_NATIVE_ORIGIN"],"--tools",os.environ["ANDROID_HOME"]+"/build-tools/36.0.0","--checkout",os.getcwd(),"--source",c["source_commit"],
        "--signed",str(scratch/e.APK),"--output",str(scratch/"post-owner-static-proof.json")],check=True)
    need(row(scratch/"post-owner-static-proof.json")==row(scratch/e.STATIC),"identical post-owner universal signed proof")
    b.validate_challenge(c,now());need(ref("main")==c["control_commit"] and ref(b.branch(c))==head,"current approval and main exact")
    no_existing();target=c["release_target_commit"];controls_only(request,target)
    # All verification and actual separate owner authorization above. No
    # invocation of this local draft is permitted before independent review.
    created_release=write_release("POST","releases",{"tag_name":TAG,"target_commitish":target,
        "name":"DarkLine Phone 1.1.1","body":(scratch/"FINAL-RELEASE-NOTES.md").read_text(),"draft":True,"prerelease":False},
        "create exact authorized 1.1 draft")
    release_id=str(created_release["id"])
    need(b.idstr(release_id) and created_release["draft"] is True and created_release["tag_name"]==TAG and created_release["target_commitish"]==target,"exact created draft")
    for name in sorted(b.ASSETS):
        b.validate_challenge(c,now());need(ref("main")==target and ref(b.branch(c))==head,"owner decision/target revoked")
        upload_release_asset(release_id,name,scratch/name,c["assets"][name])
    def release_state(draft):
        info=api("releases/"+release_id)
        need(info["draft"] is draft and info["prerelease"] is False and info["target_commitish"]==target and
             info["tag_name"]==TAG and str(info["id"])==release_id and sha(info["body"].encode())==c["release_notes_sha256"],"exact remote release state")
        assets=info["assets"]
        need(len(assets)==len(b.ASSETS) and {x["name"] for x in assets}==b.ASSETS,"exact remote release asset set")
        for x in assets:
            v=c["assets"][x["name"]];need(x["state"]=="uploaded" and x["size"]==v["size"] and x["digest"]=="sha256:"+v["sha256"],"remote exact asset digest")
        return info
    draft=release_state(True)
    c2,r,j,created=held_evidence(rec,request);need(c2==c,"held proof changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    need(ref("main")==target and ref(b.branch(c))==head,"current refs exact")
    check_assets(c,scratch,request,notes)
    tagref=api("git/ref/tags/"+TAG,absent=True)
    need(tagref is None or tagref["object"]["type"]=="commit" and tagref["object"]["sha"]==target,"unexpected tag")
    result=write_release("PATCH","releases/"+release_id,{"draft":False},"publish exact verified 1.1 draft")
    need(str(result["id"])==release_id and result["draft"] is False,"actual publish result")
    final=release_state(False);tagref=api("git/ref/tags/"+TAG)
    need(final["id"]==draft["id"] and tagref["object"]["type"]=="commit" and tagref["object"]["sha"]==target,"final public release exact")
    print("Actual independently authorized public release: https://github.com/"+REPO+"/releases/tag/"+TAG)



# The exact previously reviewed signed-upgrade probe has a one-snapshot
# resume race. Keep its source, all install/UID/role/marker/signature checks
# and receipt unchanged; replace only Device.launch with bounded observation.
UPGRADE_HARNESS="scripts/release11/signed_upgrade111_acceptance.py"
UPGRADE_BLOB="bd17d920c532daaf353d4224d4aea472b3166ee2"
UPGRADE_SHA256="8102a42ab259b70c5f3e088cff0c5fc7529dbf80b6c296a65f817e1995d21eac"
UPGRADE_PKG="com.darkline.phone"
MAIN_RESUMED=re.compile(r"(?:mResumedActivity|topResumedActivity)\s*[:=]\s*ActivityRecord\{[^\r\n]*\bcom\.darkline\.phone/(?:\.ui\.MainActivity|com\.darkline\.phone\.ui\.MainActivity)(?=[\s}])")
APP_CRASH_EVENT=re.compile(r"\b(?:am_crash|am_anr)\b.*(?:^|[,\s:\[])com\.darkline\.phone(?:[,\s:\]]|$)")
def upgrade_harness_bytes(path):
    need(path.is_file() and not path.is_symlink(),"exact upgrade harness regular file")
    raw=path.read_bytes()
    need(sha(raw)==UPGRADE_SHA256 and hashlib.sha1(b"blob "+str(len(raw)).encode()+b"\0"+raw).hexdigest()==UPGRADE_BLOB,"exact immutable upgrade harness bytes")
    return raw

def crash_events(device,timeout=10):
    # Do not render raw logcat or app data. Only compare newly observed
    # exact package crash/ANR event lines from a bounded disposable AVD buffer.
    return {x for x in device.adb("logcat","-b","events","-d","-t","400",timeout=timeout).stdout.splitlines()
            if APP_CRASH_EVENT.search(x)}

def resume_main_activity(device,clock=time.monotonic,sleep=time.sleep):
    before=crash_events(device)
    device.shell("am","force-stop",UPGRADE_PKG)
    start=device.shell("am","start","-W","-f","0x10008000","-n",UPGRADE_PKG+"/.ui.MainActivity")
    statuses=re.findall(r"(?m)^Status:\s*([^\r\n]+)\s*$",start.stdout)
    ok=statuses==["ok"] and not re.search(r"(?mi)^\s*(?:Error|Exception)(?:\b|:)",start.stdout+start.stderr)
    print("Upgrade launch: am_start_ok="+str(ok).lower(),flush=True)
    need(ok,"signed upgrade MainActivity start failed")
    began=clock();deadline=began+30;observations=0
    while clock()<deadline:
        left=deadline-clock()
        if left<=0:break
        state=device.shell("dumpsys","activity","activities",timeout=min(5,left)).stdout
        left=deadline-clock()
        if left<=0:break
        crash=bool(crash_events(device,timeout=min(5,left))-before)
        observations+=1
        if crash:
            print("Upgrade launch: new_app_crash_or_anr=true observations="+str(observations),flush=True)
            raise b.Denied("signed upgrade observed app crash or ANR")
        if MAIN_RESUMED.search(state) and clock()<=deadline:
            print("Upgrade launch: exact_main_resumed=true observations="+str(observations)+" elapsed_ms="+str(int((clock()-began)*1000)),flush=True)
            return
        sleep(min(.5,max(0,deadline-clock())))
    print("Upgrade launch: exact_main_resumed=false observations="+str(observations),flush=True)
    raise b.Denied("signed upgrade MainActivity did not resume within 30 seconds")

def revised_upgrade(args):
    # The immutable checkout and runner are still independently verified by the
    # untouched harness itself. No source edits or additional launch retries.
    path=P.Path.cwd()/UPGRADE_HARNESS
    raw=upgrade_harness_bytes(path)
    namespace={"__name__":"__exact_reviewed_upgrade__","__file__":str(path)}
    exec(compile(raw,str(path),"exec"),namespace)
    need(namespace["PKG"]==UPGRADE_PKG and len(args)>0,"reviewed upgrade invocation")
    namespace["Device"].launch=resume_main_activity
    sys.argv=[str(path),*args]
    return namespace["main"]()

if __name__=="__main__":
    # No default action; explicit phase must match actual GitHub runner context.
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")==REPO,"reviewed runner only")
    need(len(sys.argv)>=2,"exact phase")
    phase=sys.argv[1]
    if phase=="upgrade":
        try:raise SystemExit(revised_upgrade(sys.argv[2:]))
        except b.Denied as err:
            print("Higher-version upgrade failed closed:",str(err),flush=True);raise SystemExit(1)
    need(len(sys.argv)==2,"exact phase")
    if phase=="prior":review_prior(e.read(P.Path(REQUEST)),os.environ["GITHUB_SHA"])
    elif phase=="preflight":
        controls_only(e.read(P.Path(os.environ["RELEASE11_REQUEST"])),os.environ["GITHUB_SHA"]);no_existing()
    elif phase=="owner":owner_validate()
    elif phase=="hold":hold_draft()
    else:raise b.Denied("unknown phase")
