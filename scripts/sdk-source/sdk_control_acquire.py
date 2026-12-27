#!/usr/bin/env python3
"""Exact reviewed Android SDK text controls only. No source tree checkout."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import tempfile

REVIEW=Path(__file__).with_name("reviewed-android-control-batch.json")
REVIEW_SHA="d242c6333fd7a1982a3028dc91b37c1d1fa268343e862ed532acc485332edc70"
REMOTE="https://github.com/BelledonneCommunications/linphone-sdk.git"
COMMIT="40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
def run(cmd, **kwargs):
    return subprocess.run(cmd,check=True,capture_output=True,timeout=180,**kwargs)
def reviewed():
    raw=REVIEW.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=REVIEW_SHA:
        raise ValueError("reviewed batch changed")
    m=json.loads(raw); rows=m["files"]
    if m["commit"]!=COMMIT or m["source_git_url"]!=REMOTE or len(rows)!=78:
        raise ValueError("unexpected reviewed metadata")
    paths=set()
    for x in rows:
        p=PurePosixPath(x["path"])
        if p.is_absolute() or ".." in p.parts or str(p)!=x["path"] or p in paths:
            raise ValueError("unsafe path")
        paths.add(p)
        if not re.fullmatch(r"[0-9a-f]{40}",x["git_blob_sha"]) or not (0<x["size"]<=2000000):
            raise ValueError("invalid approved object")
        if p.suffix.lower() not in (".txt",".cmake",".json",".in",".py",".mustache",".proto",".pem",".belr",".properties") and p.name not in (".gitmodules","gradlew"):
            raise ValueError("not approved text source/control")
    return m
def acquire(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir(): raise ValueError("fresh destination required")
    env=dict(os.environ,GIT_TRACE_PACKET="1")
    q=run(["git","-c","protocol.version=2","ls-remote",REMOTE,"refs/tags/5.5.52","refs/tags/5.5.52^{}"],env=env)
    if not re.search(br"fetch=[^\n]*\bfilter\b",q.stderr): raise ValueError("filter capability absent")
    if COMMIT.encode() not in q.stdout: raise ValueError("pinned tag mismatch")
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix=".sdk-control-") as work:
        root=Path(work); git=root/"objects"; git.mkdir()
        run(["git","-C",str(git),"init","-q"]); run(["git","-C",str(git),"remote","add","origin",REMOTE])
        ids=sorted({x["git_blob_sha"] for x in m["files"]})
        run(["git","-C",str(git),"-c","protocol.version=2","fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids])
        inventory=run(["git","-C",str(git),"cat-file","--batch-all-objects",
                       "--batch-check=%(objecttype) %(objectname) %(objectsize)"]).stdout
        data={}
        for line in inventory.decode("ascii").splitlines():
            kind,oid,n=line.split()
            if kind!="blob" or oid in data: raise ValueError("unexpected object")
            data[oid]=int(n)
        if set(data)!=set(ids): raise ValueError("object set mismatch")
        stage=root/"stage"; source=stage/"source"; source.mkdir(parents=True)
        evidence=[]
        for x in m["files"]:
            oid=x["git_blob_sha"]; n=x["size"]; payload=run(["git","-C",str(git),"cat-file","blob",oid]).stdout
            if data[oid]!=n or len(payload)!=n or hashlib.sha1(f"blob {n}\0".encode()+payload).hexdigest()!=oid:
                raise ValueError("wrong exact object")
            if b"\0" in payload or payload.startswith(b"version https://git-lfs.github.com/spec/v1"): raise ValueError(f"non-text or LFS: {x['path']}")
            payload.decode("utf-8")
            path=source/x["path"]; path.parent.mkdir(parents=True,exist_ok=True); path.write_bytes(payload)
            evidence.append({**x,"sha256":hashlib.sha256(payload).hexdigest()})
        meta={**m,"files":evidence,"source_package_complete":False,"public_release_approved":False,"materialized_bytes":sum(x["size"] for x in evidence)}
        (stage/"provenance.json").write_text(json.dumps(meta,indent=2)+"\n")
        stage.rename(dest)
        print(json.dumps({"materialized":len(evidence),"bytes":meta["materialized_bytes"],"source_package_complete":False,"public_release_approved":False}))
if __name__=="__main__":
    p=argparse.ArgumentParser(); p.add_argument("--execute",action="store_true");p.add_argument("--destination",type=Path)
    args=p.parse_args();m=reviewed()
    if args.execute:
        if args.destination is None:p.error("destination required")
        acquire(m,args.destination.absolute())
    else: print(json.dumps({"reviewed_controls":len(m["files"]),"source_package_complete":False,"public_release_approved":False}))
