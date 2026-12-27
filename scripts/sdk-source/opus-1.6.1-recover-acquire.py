#!/usr/bin/env python3
"""Acquire only reviewed immutable source bytes; no checkout, models or media."""
import argparse, importlib.util, json, os, pathlib, subprocess, tempfile, urllib.request
from concurrent.futures import ThreadPoolExecutor
HERE=pathlib.Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("review_plan",HERE/"opus-1.6.1-reconstruct-plan.py")
P=importlib.util.module_from_spec(spec);spec.loader.exec_module(P)
def run(args,**kw):
    return subprocess.run(args,check=True,capture_output=True,timeout=600,**kw)
def acquire(dest,transport):
    rows=P.construct(); P.require(not dest.exists() and not dest.is_symlink(),"fresh destination required")
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix=".opus161-") as tmp:
        work=pathlib.Path(tmp);stage=work/"stage";source=stage/"source";source.mkdir(parents=True)
        extra={}
        if transport=="git":
            import re
            r=run(["git","-c","protocol.version=2","ls-remote",P.LOCK["repository"],"refs/tags/v1.6.1","refs/tags/v1.6.1^{}"],env=dict(os.environ,GIT_TRACE_PACKET="1"))
            P.require(re.search(br"fetch=[^\n]*\bfilter\b",r.stderr),"filter unavailable")
            P.require(P.LOCK["commit"].encode() in r.stdout and P.LOCK["annotated_tag_object"].encode() in r.stdout,"tag changed")
            repo=work/"objects";repo.mkdir()
            run(["git","-C",str(repo),"init","-q"])
            run(["git","-C",str(repo),"remote","add","origin",P.LOCK["repository"]])
            ids=sorted({x["git_blob_sha"] for x in rows})
            git=["git","-C",str(repo),"-c","protocol.version=2","-c","maintenance.auto=false","-c","gc.auto=0","-c","fetch.negotiationAlgorithm=noop"]
            env=dict(os.environ,GIT_NO_LAZY_FETCH="1")
            run(git+["fetch","--no-auto-maintenance","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],env=env)
            data={};metadata={"commit":0,"tree":0}
            for line in run(git+["cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env).stdout.decode().splitlines():
                typ,oid,n=line.split()
                if typ=="blob":data[oid]=int(n)
                elif typ in metadata:metadata[typ]+=1
                else:raise ValueError("unexpected Git object type")
            P.require(set(data)==set(ids),"unexpected or absent Git blobs")
            extra={"received_unique_blobs":len(data),"ignored_metadata_objects":metadata}
            def read(x):
                P.require(data[x["git_blob_sha"]]==x["size"],"object size mismatch")
                return run(git+["cat-file","blob",x["git_blob_sha"]],env=env).stdout
        else:
            def read(x):
                with urllib.request.urlopen(P.RAW+x["path"],timeout=45) as h:return h.read(x["size"]+1)
        def write(x):
            b=read(x);sha=P.verify_bytes(x,b);p=source/x["path"]
            p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b)
            if x["mode"]=="100755":p.chmod(0o755)
            return {**x,"sha256":sha}
        with ThreadPoolExecutor(max_workers=8 if transport=="raw" else 2) as e:evidence=list(e.map(write,rows))
        (stage/"provenance.json").write_text(json.dumps({**P.LOCK,"transport":transport,"files":evidence,"materialized":True,**extra},indent=2)+"\n")
        stage.rename(dest)
    print("Verified and materialized 353 exact text files; release gate unchanged")
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("--retrieve",required=True,type=pathlib.Path);p.add_argument("--transport",choices=("git","raw"),default="git")
    a=p.parse_args();acquire(a.retrieve.absolute(),a.transport)
