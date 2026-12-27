#!/usr/bin/env python3
"""Acquire exact reviewed Opus v1.6.1 regular text blobs only. No checkout or model/media archives."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor
from opus_161_http import request_bytes

PLAN=Path(__file__).with_name("opus-1.6.1-reviewed.json")
COMMIT="22244de5a79bd1d6d623c32e72bf1954b56235be"
TAG="a5d6c1b6f4e582df97390f9ac5c6e7c51cbffffe"
REMOTE="https://github.com/xiph/opus.git"
ALLOWED_EXT={".c",".h",".s",".in",".txt",".cmake",".mk",".am"}
ALLOWED_ROOT={"COPYING","AUTHORS","README","LICENSE_PLEASE_READ.txt","CMakeLists.txt","configure.ac"}
def fail(condition,message):
    if not condition: raise ValueError(message)
def plan():
    m=json.loads(PLAN.read_text())
    fail((m["commit"],m["repository"],m["annotated_tag_object"])==(COMMIT,REMOTE,TAG),"unreviewed revision")
    seen=set()
    for x in m["files"]:
        p=PurePosixPath(x["path"])
        fail(not p.is_absolute() and ".." not in p.parts and str(p)==x["path"] and p not in seen,"unsafe path")
        fail(p.suffix in ALLOWED_EXT or str(p) in ALLOWED_ROOT,"non-production extension")
        fail(not any(i in {"test","tests","training","torch","examples","demo","dump_modes"} for i in p.parts),"unapproved scope")
        fail(not str(p).startswith("dnn/") or (len(p.parts)==2 and p.suffix==".h"),"no DNN implementation or weights")
        fail(x["mode"] in {"100644","100755"} and 0<x["size"]<=5_000_000 and re.fullmatch("[0-9a-f]{40}",x["git_blob_sha"]),"invalid object metadata")
        seen.add(p)
    fail(len(seen)==m["path_count"]==354 and m["bytes"]==3795338,"reviewed inventory changed")
    return m
def valid(x,data):
    n=x["size"];sha=x["git_blob_sha"]
    fail(len(data)==n and hashlib.sha1(f"blob {n}\0".encode()+data).hexdigest()==sha, f"wrong object {x['path']}")
    fail(b"\0" not in data and not data.startswith(b"version https://git-lfs"),f"non-text or LFS: {x['path']}")
    data.decode("utf8")
    h=hashlib.sha256(data).hexdigest()
    fail("sha256" not in x or h==x["sha256"],f"wrong reviewed SHA256: {x['path']}")
    return h
def verify(dest):
    m=plan(); meta=json.loads((dest/"provenance.json").read_text())
    fail(meta["commit"]==COMMIT,"wrong revision")
    proof={x["path"]:x for x in meta["files"]}
    current={str(p.relative_to(dest/"source")) for p in (dest/"source").rglob("*") if p.is_file() or p.is_symlink()}
    fail(current==set(proof)=={x["path"] for x in m["files"]},"source inventory mismatch")
    for x in m["files"]:
        p=dest/"source"/x["path"]
        fail(not p.is_symlink() and p.is_file(),"unsafe source file")
        fail(valid(x,p.read_bytes())==proof[x["path"]]["sha256"],"SHA256 proof mismatch")
    print(f"Verified {len(proof)} exact Opus v1.6.1 text files")
class TransportUnavailable(RuntimeError): pass

def run(args,**kw): return subprocess.run(args,check=True,capture_output=True,timeout=300,**kw)
def retrieve(dest,transport):
    m=plan();fail(not dest.exists() and not dest.is_symlink(),"fresh destination required")
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix=".opus161-") as work:
        work=Path(work);stage=work/"stage";source=stage/"source";source.mkdir(parents=True)
        rows=m["files"];meta_extra={}
        selected_transport=transport
        if transport in {"git","auto"}:
            # A failed protocol probe/fetch can fall back to the exact raw paths.
            # Tag identity mismatch, unexpected objects and hash mismatches cannot.
            try:
                trace=dict(os.environ,GIT_TRACE_PACKET="1",GIT_TERMINAL_PROMPT="0")
                q=run(["git","-c","protocol.version=2","ls-remote",REMOTE,"refs/tags/v1.6.1","refs/tags/v1.6.1^{}"],env=trace)
                fail(TAG.encode() in q.stdout and COMMIT.encode() in q.stdout,"tag changed")
                if not re.search(br"fetch=[^\n]*\bfilter\b",q.stderr):
                    raise TransportUnavailable("server lacks blob filter")
                repo=work/"objects";repo.mkdir()
                run(["git","-C",str(repo),"init","-q"])
                run(["git","-C",str(repo),"remote","add","origin",REMOTE])
                ids=sorted({x["git_blob_sha"] for x in rows})
                git=["git","-C",str(repo),"-c","protocol.version=2","-c","maintenance.auto=false","-c","gc.auto=0","-c","fetch.negotiationAlgorithm=noop"]
                env=dict(os.environ,GIT_NO_LAZY_FETCH="1",GIT_TERMINAL_PROMPT="0")
                run(git+["fetch","--no-auto-maintenance","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],env=env)
            except (TransportUnavailable,subprocess.CalledProcessError,subprocess.TimeoutExpired) as err:
                if transport!="auto": raise
                selected_transport="raw"
                meta_extra={"git_transport_unavailable":type(err).__name__}
                print("Filtered blob transport unavailable; using exact immutable raw source paths",flush=True)
            else:
                selected_transport="git"
                data={};metadata={"commit":0,"tree":0}
                for line in run(git+["cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env).stdout.decode().splitlines():
                    kind,oid,n=line.split()
                    if kind=="blob": data[oid]=int(n)
                    elif kind in metadata: metadata[kind]+=1
                    else: raise ValueError("unexpected Git object")
                fail(set(data)==set(ids),"unexpected or missing blob; no materialization")
                meta_extra={"received_unique_blobs":len(data),"ignored_metadata_objects":metadata}
                def read(x):
                    fail(data[x["git_blob_sha"]]==x["size"],"object metadata size mismatch")
                    return run(git+["cat-file","blob",x["git_blob_sha"]],env=env).stdout
        if selected_transport=="raw":
            # Explicit reviewed URL per exact immutable path. No crawling or archive.
            def read(x):
                return request_bytes(f"https://raw.githubusercontent.com/xiph/opus/{COMMIT}/{x['path']}",x["size"]+1)
        def write(x):
            b=read(x);h=valid(x,b);p=source/x["path"];p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b)
            if x["mode"]=="100755":p.chmod(0o755)
            return {**x,"sha256":h}
        with ThreadPoolExecutor(max_workers=2) as pool:
            evidence=list(pool.map(write,rows))
        (stage/"provenance.json").write_text(json.dumps({"schema":1,"commit":COMMIT,"transport":selected_transport,"files":evidence,"materialized_bytes":sum(x["size"] for x in evidence),"source_package_complete":False,"android_build_verified":False,**meta_extra},indent=2)+"\n")
        stage.rename(dest)
    verify(dest)
if __name__=="__main__":
    p=argparse.ArgumentParser();g=p.add_mutually_exclusive_group()
    g.add_argument("--retrieve",type=Path);g.add_argument("--verify-cache",type=Path)
    p.add_argument("--transport",choices=("auto","git","raw"),default="auto")
    a=p.parse_args()
    if a.retrieve: retrieve(a.retrieve.absolute(),a.transport)
    elif a.verify_cache: verify(a.verify_cache.absolute())
    else:
        m=plan();print(f"Reviewed {m['path_count']} paths ({m['bytes']} bytes); no acquisition")
