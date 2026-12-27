#!/usr/bin/env python3
"""Fetch explicit regular text blobs for reviewed native voice subsets, never a tree/ref checkout."""
import argparse, hashlib, json, os, pathlib, re, subprocess, tempfile
BASE = pathlib.Path(__file__).resolve().parent
MANIFESTS = {"bctoolbox": "bctoolbox-reviewed-source.json", "belle-sip": "belle-sip-reviewed-source.json",
             "srtp-mbedtls-extension": "srtp-mbedtls-extension-provenance.json"}
PINS = {"bctoolbox": ("https://github.com/BelledonneCommunications/linphone-sdk.git","40a0da77344ad3a25e2d71dd72154239ba4cb4fe",63,725227),
        "belle-sip": ("https://github.com/BelledonneCommunications/linphone-sdk.git","40a0da77344ad3a25e2d71dd72154239ba4cb4fe",99,1935137),
        "srtp-mbedtls-extension": ("https://gitlab.linphone.org/BC/public/external/srtp.git","930ec54bf0c5b63b7e319d8551028af897127f8c",4,34044)}
MANIFEST_DIGESTS = {"bctoolbox":"48b61388df20d0b905ebaf2792d1ae627a34722e0e88c8568b1159d8bc7ea892", "belle-sip":"04aeba9537221422966fd1f048b91242032526544271eba124616bec8cd88c66", "srtp-mbedtls-extension":"6285aeac7d328b018be021bf423e409839a1662334a624654dee78b1d24cfb73"}
def run(args, **kwargs):
    return subprocess.run(args, check=True, capture_output=True, timeout=240, **kwargs).stdout
def load(name):
    raw=(BASE/MANIFESTS[name]).read_bytes()
    if hashlib.sha256(raw).hexdigest()!=MANIFEST_DIGESTS[name]: raise ValueError("Reviewed manifest changed")
    m=json.loads(raw)
    origin,commit,count,total=PINS[name]
    if (m["source_git_url"],m["commit"],len(m["files"]),m["materialized_bytes"])!=(origin,commit,count,total):
        raise ValueError("Pinned batch changed")
    seen=set()
    for x in m["files"]:
        p=pathlib.PurePosixPath(x["path"])
        if p.is_absolute() or ".." in p.parts or p in seen or str(p)!=x["path"]:
            raise ValueError("Invalid or duplicate path")
        if any(s in ("tester","test","tools","wp8","MSVC") or s.startswith(".") for s in p.parts):
            raise ValueError("Non-production path")
        if p.suffix not in (".c",".cc",".cpp",".h",".hh",".txt",".cmake",".in") and str(p)!="AUTHORS.md":
            raise ValueError("Not approved regular text source")
        if not re.fullmatch(r"[0-9a-f]{40}",x["git_blob_sha"]):raise ValueError("Invalid blob ID")
        if "size" in x and not 0<x["size"]<1024*1024:raise ValueError("Invalid size")
        seen.add(p)
    return m
def record(x,payload):
    n=len(payload)
    if not 0<n<1024*1024 or b"\0" in payload or payload.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ValueError("Not regular bounded text: "+x["path"])
    payload.decode("utf-8")
    if hashlib.sha1(f"blob {n}\0".encode()+payload).hexdigest()!=x["git_blob_sha"]:
        raise ValueError("Git object ID mismatch")
    digest=hashlib.sha256(payload).hexdigest()
    if x.get("size",n)!=n or x.get("sha256",digest)!=digest:raise ValueError("Pinned content mismatch")
    return {**x,"size":n,"sha256":digest}
def verify(m,dest):
    source=dest/"source"
    if source.is_symlink():raise ValueError("Source root is symlink")
    actual=set()
    for f in source.rglob("*"):
        if f.is_symlink():raise ValueError("Unexpected symlink")
        if f.is_file():actual.add(f.relative_to(source).as_posix())
    if actual!={x["path"] for x in m["files"]}:raise ValueError("Source inventory mismatch")
    rows=[record(x,(source/x["path"]).read_bytes()) for x in m["files"]]
    if sum(x["size"] for x in rows)!=m["materialized_bytes"]:raise ValueError("Wrong aggregate size")
    proof=json.loads((dest/"provenance.json").read_text())
    if proof["commit"]!=m["commit"] or proof["files"]!=rows:raise ValueError("Cache proof mismatch")
    return rows
def retrieve(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir():raise ValueError("Fresh destination with existing parent required")
    remote=m["source_git_url"]
    env=dict(os.environ,GIT_TERMINAL_PROMPT="0",GIT_TRACE_PACKET="1")
    refs=["refs/tags/5.5.52","refs/tags/5.5.52^{}"] if m.get("tag") else ["HEAD"]
    advert=subprocess.run(["git","-c","protocol.version=2","ls-remote",remote,*refs],check=True,capture_output=True,env=env,timeout=120)
    if not re.search(br"fetch=[^\n]*\bfilter\b",advert.stderr):raise ValueError("Filtered fetch capability absent")
    if m.get("tag") and m["commit"].encode() not in advert.stdout:raise ValueError("Tag pin mismatch")
    with tempfile.TemporaryDirectory(prefix=".voice-explicit-blobs-",dir=dest.parent) as work:
        root=pathlib.Path(work); git=root/"git"; git.mkdir()
        run(["git","-C",str(git),"init","-q"]); run(["git","-C",str(git),"remote","add","origin",remote])
        ids=sorted({x["git_blob_sha"] for x in m["files"]})
        for i in range(0,len(ids),50):
            run(["git","-C",str(git),"-c","protocol.version=2","fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids[i:i+50]],env=dict(os.environ,GIT_TERMINAL_PROMPT="0"))
        objlist=run(["git","-C",str(git),"cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"]).decode("ascii")
        actual={}
        for line in objlist.splitlines():
            kind,oid,n=line.split()
            if kind!="blob" or oid in actual:raise ValueError("Unexpected object kind or duplicate")
            actual[oid]=int(n)
        if set(actual)!=set(ids):raise ValueError("Object set mismatch")
        stage=root/"stage"; source=stage/"source"; source.mkdir(parents=True)
        rows=[]
        for x in m["files"]:
            payload=run(["git","-C",str(git),"cat-file","blob",x["git_blob_sha"]])
            y=record(x,payload)
            if actual[x["git_blob_sha"]]!=y["size"]:raise ValueError("Object size mismatch")
            f=source/x["path"]; f.parent.mkdir(parents=True,exist_ok=True); f.write_bytes(payload);rows.append(y)
        if sum(x["size"] for x in rows)!=m["materialized_bytes"]:raise ValueError("Wrong aggregate size")
        proof={**m,"files":rows,"all_objects_blob_and_exact_allowlist":True}
        (stage/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
        verify(m,stage)
        stage.rename(dest)
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("component",choices=MANIFESTS)
    g=p.add_mutually_exclusive_group();g.add_argument("--retrieve",type=pathlib.Path);g.add_argument("--verify-cache",type=pathlib.Path)
    a=p.parse_args();m=load(a.component)
    if a.retrieve:retrieve(m,a.retrieve.absolute())
    if a.verify_cache:verify(m,a.verify_cache.absolute())
    print(json.dumps({"component":a.component,"files":len(m["files"]),"bytes":m["materialized_bytes"],"source_package_complete":False,"public_release_approved":False}))
