#!/usr/bin/env python3
"""Source-only GitLab component acquisition, pinned and explicit. Default offline dry-run.
Only the checked-in reviewed MbedTLS SHA256 manifest is eligible; no arbitrary URL/path.
"""
from __future__ import annotations
import argparse,base64,concurrent.futures,hashlib,json,pathlib,re,subprocess,time,urllib.parse
HERE=pathlib.Path(__file__).resolve().parent
PIN=HERE/"mbedtls-reviewed-sha256.json"
MAX_FILE=2*1024*1024
MAX_TOTAL=8*1024*1024

def request(url,head=False):
    if not url.startswith("https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fmbedtls/repository/"):
        raise RuntimeError("unapproved origin")
    for i in range(3):
        args=["curl","-sS","--proto","=https","--max-time","45","--max-filesize",str(MAX_FILE*2),"-w","\n%{http_code}"]
        if head: args+=["-I"]
        r=subprocess.run(args+[url],capture_output=True)
        body,_,code=r.stdout.rpartition(b"\n")
        if r.returncode==0 and code==b"200": return body
        if code!=b"429" and r.returncode!=28: raise RuntimeError(f"HTTP={code!r}, curl={r.returncode} {url}")
        if i!=2: time.sleep(5*(i+1))
    raise RuntimeError(f"request timed out or rate limited: {url}")

def load_plan():
    j=json.loads(PIN.read_text())
    assert j["schema"]==1 and j["project"]=="BC/public/external/mbedtls" and j["commit"]=="bd38a8932dd6ffb12d5916e6303115456f3346f1"
    assert j["license_sha256"]=="9b405ef4c89342f5eae1dd828882f931747f71001cfba7d114801039b52ad09b"
    assert "LICENSE" in j["files"] and len(j["files"]) <= 50
    allowed_root={"LICENSE","CMakeLists.txt",".gitmodules"}
    for path,sha in j["files"].items():
        p=pathlib.PurePosixPath(path)
        assert not p.is_absolute() and ".." not in p.parts and str(p)==path and "\\" not in path
        assert (path in allowed_root or (
            len(p.parts)==3 and p.parts[:2]==("include","mbedtls") and p.suffix==".h"
        ) or (len(p.parts)==2 and p.parts[0]=="library" and (p.suffix in (".c",".h") or p.name=="CMakeLists.txt")))
        assert re.fullmatch("[a-f0-9]{40}",sha)
    assert j["tree_dirs"]==["","include/mbedtls","library"]
    return j

def verify_dirs(api,plan):
    seen={}
    for d in plan["tree_dirs"]:
        for page in range(1,5):
            query=urllib.parse.urlencode({"ref":plan["commit"],"path":d,"per_page":100,"page":page})
            arr=json.loads(request(f"{api}/tree?{query}"))
            for x in arr:
                if x["path"] in seen: raise RuntimeError(f"duplicate path {x['path']}")
                seen[x["path"]]=x
            if len(arr)<100: break
        else: raise RuntimeError(f"metadata pages incomplete {d}")
    for path,h in plan["files"].items():
        e=seen[path]
        if (e["mode"],e["type"],e["id"])!=("100644","blob",h): raise RuntimeError(f"unreviewed tree mode/id {path}")
    return seen

def acquire(api,plan,path):
    commit=plan["commit"]; blob=plan["files"][path]
    url=f"{api}/files/{urllib.parse.quote(path,safe='')}?ref={commit}"
    headers={}
    for l in request(url,head=True).decode().splitlines():
        if ":" in l:
            k,v=l.split(":",1)
            if k.lower().startswith("x-gitlab-"): headers[k.lower()]=v.strip()
    expected={"x-gitlab-blob-id":blob,"x-gitlab-commit-id":commit,"x-gitlab-ref":commit,"x-gitlab-file-path":path,"x-gitlab-encoding":"base64","x-gitlab-execute-filemode":"false"}
    if any(headers.get(k)!=v for k,v in expected.items()): raise RuntimeError(f"HEAD identity mismatch {path}")
    size=int(headers["x-gitlab-size"]);digest=headers["x-gitlab-content-sha256"]
    if not (0<size<=MAX_FILE) or not re.fullmatch("[a-f0-9]{64}",digest):raise RuntimeError(f"invalid size/hash {path}")
    if path=="LICENSE" and digest!=plan["license_sha256"]:raise RuntimeError("license identity mismatch")
    data=json.loads(request(url))
    if (data["file_path"],data["commit_id"],data["blob_id"],data["size"],data["content_sha256"],data["encoding"])!=(path,commit,blob,size,digest,"base64"):raise RuntimeError(f"GET identity mismatch {path}")
    b=base64.b64decode(data["content"],validate=True)
    if (len(b),hashlib.sha256(b).hexdigest(),hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest())!=(size,digest,blob): raise RuntimeError(f"invalid decoded data {path}")
    if b"\0" in b or b.startswith(b"version https://git-lfs.github.com/spec/v1"): raise RuntimeError(f"non-text source {path}")
    b.decode("utf-8")
    return path,b,{"path":path,"git_blob_sha":blob,"sha256":digest,"size":size}

def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("--retrieve",type=pathlib.Path)
    args=a.parse_args(); plan=load_plan()
    if args.retrieve is None:print(json.dumps(plan,indent=2));return
    dest=args.retrieve
    if dest.exists() or dest.is_symlink():raise RuntimeError("new destination required")
    api="https://gitlab.linphone.org/api/v4/projects/"+urllib.parse.quote(plan["project"],safe="")+"/repository"
    tree=verify_dirs(api,plan)
    license=acquire(api,plan,"LICENSE")
    if b"Apache-2.0" not in license[1] or b"GPL-2.0-or-later" not in license[1]:raise RuntimeError("unexpected license")
    results=[license]
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        for item in pool.map(lambda x:acquire(api,plan,x),[p for p in plan["files"] if p!="LICENSE"]):
            results.append(item);print("verified",item[0],item[2]["size"],flush=True)
    total=sum(x[2]["size"] for x in results)
    if total>MAX_TOTAL:raise RuntimeError("source cap")
    dest.mkdir()
    for name,data,_ in results:
        p=dest/"source"/name;p.parent.mkdir(parents=True,exist_ok=True)
        with p.open("xb") as f:f.write(data)
    proof={k:v for k,v in plan.items() if k!="files"}
    proof.update({"files":[x[2] for x in sorted(results)],"materialized_bytes":total,"reviewed_tree_entries":len(tree),"scope":"listed directories only, not full repository","nested_gitlinks":[{"path":e["path"],"commit":e["id"]} for e in tree.values() if e["mode"]=="160000"],"source_package_complete":False,"android_build_verified":False,"source_git_url":"https://gitlab.linphone.org/BC/public/external/mbedtls.git"})
    (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    print("verified files",len(results),"bytes",total,"output",dest)
if __name__=="__main__":main()
