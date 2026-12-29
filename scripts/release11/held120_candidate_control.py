#!/usr/bin/env python3
"""Exact held candidate; writes only to separately authorized OWNER-ACCESS DRAFT. Stable publish is separate."""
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
import held120_candidate_binding as b
import held120_candidate_evidence as e
from release_profile import require_patch
require_patch()
REPO=b.REPO
RID=e.RID
CERT=e.CERT
TAG="v1.2.0"
need=b.need
REQUEST="docs/RELEASE-1.2.0-CANDIDATE-VERIFY-REQUEST.json"
NOTES="docs/RELEASE-NOTES-1.2.0-CANDIDATE.md"
CONTROL_ALLOWED={REQUEST,NOTES,".github/workflows/held-release120-candidate.yml",
 ".github/workflows/held-release120-candidate-owner.yml","scripts/release11/held120_candidate_binding.py",
 "scripts/release11/held120_candidate_control.py","scripts/release11/held120_candidate_evidence.py",
 "scripts/release11/sign_candidate120.sh","scripts/release11/test_candidate120.py"}
HOLD_STEPS=[
 "Read-only exact patch release target preflight",
 "Actual one app compile, JVM tests, lint and one lean unsigned universal APK",
 "Actual offline dependency/native/source and selected original license texts",
 "Actual targeted changed-feature API29",
 "Actual targeted changed-feature API34",
 "Actual targeted changed-feature API37.2",
 "Bind actual patch scope and source before signing",
 "Retain exact same-run source-only archive and review inventory",
 "Retain isolated synthetic Prism visual proof only",
 "Sign one disposable universal APK with reviewed owner certificate",
 "Verify exact public 1.1.2 APK for real manual upgrade fixture",
 "Actual signed manual higher-version upgrade API37.2",
 "Create actual held patch challenge after same-run signed tests",
 "Retain exact held patch proof text only"]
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

def fresh_artifact_read(id,binary=False,deadline=None,*,api_fn=api,clock=time.monotonic,sleep=time.sleep):
    # Upload finalization can precede REST visibility by a few seconds.
    # Only the freshly uploaded exact artifact GET may retry a fixed 404.
    # Never substitute an artifact, change the digest, or infer authorization.
    need(b.idstr(id),"exact artifact identity")
    path="actions/artifacts/"+id+("/zip" if binary else "")
    for attempt in range(1,7):
        if deadline is not None:need(clock()<deadline,"fresh artifact visibility deadline")
        try:return api_fn(path,binary=binary)
        except b.Denied as err:
            if deadline is None or str(err)!="read Actions artifact failed: exit=1, HTTP=404" or attempt==6:raise
            remaining=deadline-clock()
            if remaining<=0:raise
            delay=min(2**attempt,8,remaining)
            print("Fresh held artifact visibility retry",id,"download" if binary else "metadata","attempt",attempt,flush=True)
            sleep(delay)
    raise b.Denied("fresh artifact visibility exhausted")

def zip_read(id,digest,names,retry_deadline=None):
    meta=fresh_artifact_read(id,deadline=retry_deadline)
    need(str(meta["id"])==id and meta["expired"] is False and meta["digest"]=="sha256:"+digest and 0<meta["size_in_bytes"]<=2_000_000,"exact text artifact metadata")
    raw=fresh_artifact_read(id,binary=True,deadline=retry_deadline)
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
    x=api("actions/workflows/held-release120-candidate-owner.yml/runs?"+q)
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
    need(b.hexstr(source,40) and b.hexstr(target,40) and source!=target and ref(b.VERIFY_BRANCH)==target,"exact release source/control/verification branch")
    need(ref("main") in ("270d7ebbbaa943e571bb36bfd571437e54981245",target),"default branch moved unexpectedly; no automatic main update")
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


def file_bytes(path,commit):
    need(b.hexstr(commit,40) and all(x not in ("..",".") for x in P.PurePosixPath(path).parts) and not path.startswith("/"),"safe fixed source file")
    d=api("contents/"+path+"?ref="+commit)
    need(d["type"]=="file" and d["encoding"]=="base64" and d["path"]==path and 0<d["size"]<=1000000,"exact source file")
    raw=base64.b64decode(d["content"].replace("\n",""),validate=True)
    need(len(raw)==d["size"],"exact source file bytes")
    return raw

def review_preflight(request,control):
    e.validate_request(request);controls_only(request,control);no_existing()
    source=request["source_commit"];old="270d7ebbbaa943e571bb36bfd571437e54981245"
    cmp=b.strict_json(gh(["api",f"repos/{REPO}/compare/{old}...{source}","--jq",
        '{status:.status,behind_by:.behind_by,merge_base_commit:{sha:.merge_base_commit.sha},files:[.files[]|{filename,status,previous_filename}]}'],label="read compact 1.2 reviewed source diff"))
    need(cmp["status"]=="ahead" and cmp["behind_by"]==0 and cmp["merge_base_commit"]["sha"]==old and len(cmp["files"])<300,"exact patch ancestry")
    paths={x["filename"] for x in cmp["files"]}
    need(len(paths)==len(cmp["files"]) and paths==set(request["reviewed_source_paths"]) and all(x["status"] in ("added","modified") and not x.get("previous_filename") for x in cmp["files"]),"exact independently reviewed patch source paths")
    for path,digest in request["legal_document_sha256"].items():need(sha(file_bytes(path,source))==digest,"exact reviewed legal source document")
    m=file_bytes(e.LEGAL_MANIFEST,source);need(sha(m)==request["legal_policy_manifest_sha256"],"exact reviewed legal manifest")
    e.legal.validate_legal_manifest(request,b.strict_json(m))
    doc_commit=request["diagnostics_document_url"].split("/blob/")[1].split("/")[0]
    need(sha(file_bytes("docs/legal/diagnostics-consent-v6.md",doc_commit))==request["legal_document_sha256"]["docs/legal/diagnostics-consent-v6.md"],"immutable versioned legal document bytes")
    policy=file_bytes("app/src/main/java/com/darkline/phone/diagnostics/DiagnosticConsent.kt",source).decode("utf-8")
    check_policy(request,policy)
    notice=file_bytes("app/src/main/java/com/darkline/phone/ui/LegalInformation.kt",source).decode("utf-8")
    need(len(re.findall(r"\bconst\s+val\s+REVISION\s*=\s*3\b",notice))==1,"actual notice revision3 source")
    verify_manifest_scope(file_bytes("app/src/main/AndroidManifest.xml",old),file_bytes("app/src/main/AndroidManifest.xml",source))
    version=file_bytes("app/build.gradle.kts",source).decode("utf-8")
    need(version.count("com.google.zxing:core:3.5.3")==1,"exact reviewed ZXing source dependency pin")
    need(re.search(r"\bversionCode\s*=\s*5\b",version) is not None and re.search(r'\bversionName\s*=\s*"1\.2\.0"',version) is not None,"exact patch version source")
    print("Independent patch source and versioned document preflight; verification only, no prior full engineering claim.")
def verify_manifest_scope(old_raw,new_raw):
    import xml.etree.ElementTree as ET
    a="{http://schemas.android.com/apk/res/android}"
    old,new=ET.fromstring(old_raw),ET.fromstring(new_raw)
    perms=lambda m:{x.get(a+"name") for x in m.findall("uses-permission")}
    before,after=perms(old),perms(new)
    need(after==before,"no new source permissions permitted for this candidate")
    kinds=("activity","activity-alias","service","receiver","provider")
    exported=lambda m:{(k,x.get(a+"name")) for k in kinds for x in m.findall("./application/"+k) if x.get(a+"exported")=="true"}
    need(exported(new)==exported(old),"no new source-exported component")
    added={(k,x.get(a+"name")) for k in kinds for x in new.findall("./application/"+k)}-{(k,x.get(a+"name")) for k in kinds for x in old.findall("./application/"+k)}
    for k,n in added:
        need(any(x.get(a+"name")==n and x.get(a+"exported")=="false" for x in new.findall("./application/"+k)),"added component explicitly not exported")
    need(not after&{"android.permission.CAPTURE_AUDIO_OUTPUT","android.permission.FOREGROUND_SERVICE_MICROPHONE","android.permission.READ_SMS","android.permission.SEND_SMS"},"no privileged audio capture, SMS or microphone FGS")
    features={x.get(a+"name"):x.get(a+"required") for x in new.findall("uses-feature")}
    need(all(features.get(n)=="false" for n in ("android.hardware.nfc","android.hardware.nfc.hce")),"source NFC/HCE optional")
    services=new.findall("./application/service")
    hce=[x for x in services if x.get(a+"name")==".businesscard.BusinessCardNfcService"]
    need(len(hce)==1 and hce[0].get(a+"permission")=="android.permission.BIND_NFC_SERVICE" and hce[0].get(a+"exported")=="true" and
         any(x.get(a+"name")=="android.nfc.cardemulation.action.HOST_APDU_SERVICE" for x in hce[0].findall("./intent-filter/action")),"only reviewed OS protected HCE service")
    need(not any("microphone" in (x.get(a+"foregroundServiceType") or "").split("|") for x in services),"no background microphone service")
def check_policy(request,policy):
    literals={"DOCUMENT_ID":"DP-DIAG-6","DOCUMENT_URL":request["diagnostics_document_url"],
      "DOCUMENT_SHA256":request["legal_document_sha256"]["docs/legal/diagnostics-consent-v6.md"]}
    for key,value in literals.items():
        need(len(re.findall(r"\b"+key+r'\s*(?::\s*String)?\s*=\s*"'+re.escape(value)+r'"',policy))==1,"exact diagnostics policy literal "+key)
    need(len(re.findall(r"\bEXTERNAL_MAIL_AVAILABLE\s*(?::\s*Boolean)?\s*=\s*true\b",policy))==1 and len(re.findall(r"\bREVISION\s*(?::\s*Int)?\s*=\s*6\b",policy))==1,"actual restricted active document revision")

def verify_source_artifact(request,p,run_row,source_artifact):
    e.validate_source(request,p)
    raw=exact_prior_artifact(source_artifact["id"],source_artifact["sha256"],run_row,"held-release120-candidate-source-only",100_000_000)
    sources=archive_members(raw,100_000_000,130_000_000)
    need(b.strict_json(unique_member(sources,"SOURCE-REVIEW-PREVIEW.json"))==p,"actual same-run exact source preview")
    expected={n:unique_member(sources,n) for n in ("RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json","THIRD_PARTY_NOTICES.txt","NOTICE-ORIGIN-INDEX.json","SOURCE-REVIEW-PREVIEW.json","DarkLine-Phone-1.2.0-corresponding-source-CANDIDATE.tar.gz")}
    need(len(sources)==len(expected)==7,"exact source-only ZIP member set")
    tar=expected["DarkLine-Phone-1.2.0-corresponding-source-CANDIDATE.tar.gz"]
    need({"size":len(tar),"sha256":sha(tar)}==p["source_archive"],"actual source archive")
    metadata={n:expected[n] for n in p["metadata_sha256"]}
    need(set(metadata)=={"RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json","THIRD_PARTY_NOTICES.txt","NOTICE-ORIGIN-INDEX.json"} and {n:sha(v) for n,v in metadata.items()}==p["metadata_sha256"],"exact source metadata")
    manifest=json.loads(metadata["RELEASE-SOURCE-INVENTORY.json"]);need(manifest["schema"]=="darkline-1.1-lean-source-inventory-v1" and manifest["app_commit"]==request["source_commit"] and manifest["source_package_complete"] is False and manifest["public_release_approved"] is False,"source manifest scope")
    listed={x["path"]:x for x in manifest["files"]};need(len(listed)==len(manifest["files"])==p["source_files"] and all(n.startswith(("app/","supplement/")) for n in listed),"source inventory count/scope")
    e.legal.validate_legal_review(request)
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
                    e.legal.validate_legal_manifest(request,b.strict_json(data))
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
    print("Exact retained same-run source-only archive independently verified.")

def verify_visual_artifact(prov,run_row):
    from patch120_targeted import PRISM_VISUAL,png_dimensions
    visual=prov["actual_synthetic_visual_artifact"]
    raw=exact_prior_artifact(visual["id"],visual["sha256"],run_row,"held-release120-candidate-synthetic-prism",40_000_000)
    rows=[x for x in prov["actual_targeted_runtime"]["37.2"]["actual_test_results"] if x["case"]=="CALL_VISUAL"]
    need(len(rows)==1,"exact actual visual fixture")
    wanted=rows[0]["prism_synthetic_pngs"];b.exact(wanted,PRISM_VISUAL,"exact synthetic PNG manifest")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        need(set(z.namelist())==PRISM_VISUAL and len(z.infolist())==len(PRISM_VISUAL),"exact synthetic images only")
        for item in z.infolist():
            need(not item.is_dir() and not item.flag_bits&1 and (item.external_attr>>16&0o170000) in (0,stat.S_IFREG) and 24<item.file_size<=10_000_000,"bounded regular visual PNG")
            image=z.read(item);w,h=png_dimensions(image)
            need(wanted[item.filename]=={"size":len(image),"sha256":sha(image),"width":w,"height":h},"actual synthetic image digest/dimensions")
    print("Actual four synthetic Prism renderer PNGs verified; visual proof is not physical.")
def held_evidence(record,request):
    id=record["hold_artifact_id"]; dig=record["hold_artifact_sha256"]
    need(b.idstr(id) and b.hexstr(dig,64),"held artifact identity")
    meta,f=zip_read(id,dig,e.PROOF_FILES|{e.RECEIPT,e.CHALLENGE})
    raw=f[e.CHALLENGE];c=b.strict_json(raw)
    created=b.validate_record(c,raw,record,meta,now())
    c2,receipt,p=e.validate_artifact(f,now(),request);need(c2==c,"exact held challenge")
    e.validate_source(request,p["source_review_preview"])
    e.legal.validate_legal_provenance(request,p)
    need(c["repo"]==REPO and c["repository_id"]==RID and c["source_commit"]==request["source_commit"] and c["certificate_sha256"]==CERT,
         "held actual source/cert")
    controls_only(request,c["control_commit"])
    r=run(c["run_id"]);trusted_run(r,b.HELD_WORKFLOW,c["control_commit"],b.VERIFY_BRANCH,c["attempt"])
    actual_jobs=jobs(c["run_id"],c["attempt"])
    gate=job_by_name(actual_jobs,"gate");need(gate["conclusion"]=="success","actual independent held preflight success")
    step_success(gate,["Verify independently reviewed patch source and legal policy"])
    j=job_by_name(actual_jobs,"assemble")
    need(str(j["id"])==c["job_id"] and j["status"]=="in_progress","actual held job active")
    step_success(j,HOLD_STEPS)
    verify_source_artifact(request,p["source_review_preview"],r,p["actual_source_only_artifact"])
    verify_visual_artifact(p,r)
    return c,r,j,created


def owner_validate():
    need(os.environ["GITHUB_EVENT_NAME"]=="push" and os.environ["GITHUB_ACTOR_ID"]==str(b.OWNER),"owner-only push")
    event=b.strict_json(P.Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes());head=os.environ["GITHUB_SHA"]
    request=e.read(P.Path(REQUEST));record=get_record(head)
    c,r,j,created=held_evidence(record,request);commit=commit_diff(head,c["control_commit"])
    b.validate_owner_event(c,event,commit,[b.AUTH_PATH],created,now())
    need(ref(b.VERIFY_BRANCH)==c["control_commit"] and ref(b.branch(c))==head,"exact refs")
    need(sha(e.final_notes(P.Path(NOTES),request,c["release_target_commit"]))==c["release_notes_sha256"],"exact final notes")
    no_existing()
    print("Independent current 1.2 draft owner exact-byte decision validated; this workflow has no write permission.")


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
    b.validate_challenge(c,now())
    deadline=time.monotonic()+max(0,(b.utc(c["expires_utc"])-now()).total_seconds())
    meta,files=zip_read(artifact_id,artifact_digest,e.PROOF_FILES|{e.RECEIPT,e.CHALLENGE},retry_deadline=deadline)
    need(files[e.CHALLENGE]==raw and all(files[k]==(out/k).read_bytes() for k in files),"remote exact locally retained text proof")
    e.validate_artifact(files,now(),request)
    def poll():
        b.validate_challenge(c,now());need(ref(b.VERIFY_BRANCH)==c["control_commit"],"verification branch changed")
        head=ref(b.branch(c))
        if head is None or head==c["control_commit"]:return None
        commit_diff(head,c["control_commit"]);rec=get_record(head)
        need(rec["hold_artifact_id"]==artifact_id and rec["hold_artifact_sha256"]==artifact_digest,"owner approval exact artifact")
        c2,r,j,created=held_evidence(rec,request);need(c2==c,"held challenge changed")
        auth=owner_run(c,head)
        if auth is None:return None
        b.validate_owner_run(c,auth,head,created,now())
        return head,rec,auth
    print("Await exact post-test owner-only DRAFT authorization; bounded deadline; no early writes.",flush=True)
    head,rec,auth=b.wait_bounded(poll,time.monotonic,time.sleep,deadline)
    c2,r,j,created=held_evidence(rec,request);need(c2==c,"held challenge changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    no_existing();b.validate_held_run(c,r,j,ref(b.VERIFY_BRANCH),ref(b.branch(c)),head,now(),False,False)
    check_assets(c,scratch,request,notes)
    # Reverify same exact universal signed APK against actual unsigned and resolved native proof.
    subprocess.run([sys.executable,"-B","scripts/release11/lean_apk.py","--metadata",os.environ["RELEASE11_UNSIGNED_METADATA"],
        "--native-origin",os.environ["RELEASE11_NATIVE_ORIGIN"],"--tools",os.environ["ANDROID_HOME"]+"/build-tools/36.0.0","--checkout",os.getcwd(),"--source",c["source_commit"],
        "--signed",str(scratch/e.APK),"--output",str(scratch/"post-owner-static-proof.json")],check=True)
    need(row(scratch/"post-owner-static-proof.json")==row(scratch/e.STATIC),"identical post-owner universal signed proof")
    b.validate_challenge(c,now());need(ref(b.VERIFY_BRANCH)==c["control_commit"] and ref(b.branch(c))==head,"current approval and verification branch exact")
    no_existing();target=c["release_target_commit"];controls_only(request,target)
    # All verification and actual separate owner authorization above. No
    # invocation of this local draft is permitted before independent review.
    payload={"tag_name":TAG,"target_commitish":target,"name":"DarkLine Phone 1.2.0 — private physical-test candidate",
        "body":(scratch/"FINAL-RELEASE-NOTES.md").read_text(),"draft":True,"prerelease":True}
    try:
        created_release=write_release("POST","releases",payload,"create exact authorized 1.2 private draft")
    except b.Denied as err:
        # GitHub may require workflow-write authorization for target commits
        # modifying workflows relative to default branch, even for a draft.
        # This runner CANNOT update main. Only if the owner separately decides
        # and advances main to this exact already-verified control SHA, allow a
        # single retry of the SAME draft creation within the original deadline.
        # Any ambiguous response or existing release/tag fails closed.
        if str(err) not in {"create exact authorized 1.2 private draft failed: exit=1, HTTP=403",
                            "create exact authorized 1.2 private draft failed: exit=1, HTTP=404"} or ref("main")==target:
            raise
        no_existing()
        print("OWNER_INPUT_REQUIRED: GitHub rejected draft target while main differs. No draft created. "
              "Do not update main without separate explicit owner approval; waiting only for an exact authorized ref change.",flush=True)
        def wait_for_default():
            b.validate_challenge(c,now());need(ref(b.VERIFY_BRANCH)==target and ref(b.branch(c))==head,"draft approval or verification ref changed")
            actual=ref("main")
            need(actual in ("270d7ebbbaa943e571bb36bfd571437e54981245",target),"unexpected default branch")
            return True if actual==target else None
        b.wait_bounded(wait_for_default,time.monotonic,time.sleep,deadline)
        c2,r,j,created=held_evidence(rec,request);need(c2==c,"held proof changed")
        b.validate_owner_run(c,owner_run(c,head),head,created,now())
        no_existing();check_assets(c,scratch,request,notes)
        created_release=write_release("POST","releases",payload,"create exact authorized 1.2 private draft")
    release_id=str(created_release["id"])
    need(b.idstr(release_id) and created_release["draft"] is True and created_release["tag_name"]==TAG and created_release["target_commitish"]==target,"exact created draft")
    for name in sorted(b.ASSETS):
        b.validate_challenge(c,now());need(ref(b.VERIFY_BRANCH)==target and ref(b.branch(c))==head,"owner decision/target revoked")
        upload_release_asset(release_id,name,scratch/name,c["assets"][name])
    def release_state(draft):
        info=api("releases/"+release_id)
        need(info["draft"] is draft and info["prerelease"] is True and info["target_commitish"]==target and
             info["tag_name"]==TAG and str(info["id"])==release_id and sha(info["body"].encode())==c["release_notes_sha256"],"exact remote release state")
        assets=info["assets"]
        need(len(assets)==len(b.ASSETS) and {x["name"] for x in assets}==b.ASSETS,"exact remote release asset set")
        for x in assets:
            v=c["assets"][x["name"]];need(x["state"]=="uploaded" and x["size"]==v["size"] and x["digest"]=="sha256:"+v["sha256"],"remote exact asset digest")
        return info
    draft=release_state(True)
    c2,r,j,created=held_evidence(rec,request);need(c2==c,"held proof changed")
    b.validate_owner_run(c,owner_run(c,head),head,created,now())
    need(ref(b.VERIFY_BRANCH)==target and ref(b.branch(c))==head,"current refs exact")
    check_assets(c,scratch,request,notes)
    # GitHub draft-only candidate, never flip draft to false in this runner.
    # The later separate stable workflow requires actual user physical acceptance.
    need(api("git/ref/tags/"+TAG,absent=True) is None,"draft must not publish a tag")
    draft=release_state(True)
    # Independently retrieve the exact auth-only signed APK before handoff.
    apk_id=str(next(x["id"] for x in draft["assets"] if x["name"]==e.APK));need(b.idstr(apk_id),"exact private APK asset identity")
    private_apk=gh(["api","--header","Accept: application/octet-stream","--allow-escape-sequences","repos/"+REPO+"/releases/assets/"+apk_id],label="verify owner-access draft APK")
    need({"size":len(private_apk),"sha256":sha(private_apk)}==c["assets"][e.APK],"actual retrieved private draft APK")
    del private_apk
    # Public API without credentials must not expose the draft. Treat rate limit
    # and transport errors as unknown, not proof of privacy.
    for url in ("https://api.github.com/repos/"+REPO+"/releases/"+release_id,
                "https://github.com/"+REPO+"/releases/download/"+TAG+"/"+e.APK):
        proc=subprocess.run(["curl","-sS","-L","--max-time","30","--max-filesize","1000000","-o","/dev/null","-w","%{http_code}",url],capture_output=True,timeout=40)
        need(proc.returncode==0 and proc.stdout==b"404","unauthenticated owner-only draft access not verified")
    # Only text evidence is retained publicly; no draft APK or signed URLs.
    ids={x["name"]:str(x["id"]) for x in draft["assets"]}
    need(set(ids)==b.ASSETS and all(b.idstr(v) for v in ids.values()) and len(set(ids.values()))==len(ids),"exact unique draft asset ids")
    receipt={"schema":"darkline-120-owner-only-draft-receipt-v1","release_id":release_id,"source_commit":c["source_commit"],
        "control_commit":target,"tag":TAG,"run_id":c["run_id"],"attempt":c["attempt"],"job_id":c["job_id"],
        "challenge_sha256":sha(raw),"hold_artifact_id":artifact_id,"hold_artifact_sha256":artifact_digest,
        "owner_draft_authorization_commit":head,"owner_draft_workflow_run_id":str(auth["id"]),
        "assets":c["assets"],"asset_ids":ids,"release_notes_sha256":c["release_notes_sha256"],
        "certificate_sha256":CERT,"draft_only":True,"physical_device_verified":False,"public_release_approved":False,
        "unauthenticated_draft_api_and_apk_hidden":True,"actual_authenticated_draft_apk_bytes_verified":True,"created_utc":draft["created_at"],"verified_utc":stamp(now())}
    # Bind actual draft creation inside the live challenge window; the stable
    # validator will verify this historical timestamp even after the hold expires.
    b.validate_challenge(c,b.utc(receipt["verified_utc"]))
    path=out/"owner-only-draft-receipt.json"
    with path.open("xb") as f:f.write(e.js(receipt))
    print("Exact owner-authorized private draft ready; physical acceptance still REQUIRED. Draft release id:",release_id)
    print("Sign in to GitHub with repository write access and open https://github.com/"+REPO+"/releases")


if __name__=="__main__":
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")==REPO,"reviewed runner only")
    need(len(sys.argv)==2,"exact phase")
    phase=sys.argv[1]
    if phase=="prior":review_preflight(e.read(P.Path(REQUEST)),os.environ["GITHUB_SHA"])
    elif phase=="preflight":review_preflight(e.read(P.Path(os.environ["RELEASE11_REQUEST"])),os.environ["GITHUB_SHA"])
    elif phase=="owner":owner_validate()
    elif phase=="hold":hold_draft()
    else:raise b.Denied("unknown phase")
