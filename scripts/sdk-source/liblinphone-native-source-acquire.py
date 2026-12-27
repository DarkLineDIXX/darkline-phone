#!/usr/bin/env python3
"""Materialize explicit reviewed pinned regular source objects only, never a source checkout."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path, PurePosixPath

if not __debug__:
    raise RuntimeError("verification requires Python assertions enabled")

PLAN = Path(__file__).with_name("liblinphone-native-source-plan.json")
COMMIT = "40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
REMOTE = "https://gitlab.linphone.org/BC/public/linphone-sdk.git"
FORBIDDEN = {".wav", ".mp3", ".mkv", ".mp4", ".ogg", ".opus", ".flac", ".aac", ".amr", ".mid", ".midi", ".jar", ".zip", ".gz", ".tar", ".xz", ".7z", ".belr", ".so", ".a", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".pdf", ".m", ".mm"}
def approved():
    plan=json.loads(PLAN.read_text())
    assert plan["sdk_commit"] == COMMIT and plan["repository"] == REMOTE
    out=[]
    for p,x in plan["native_reviewed_allowlist"].items():
        out.append({"path":"source/"+p, **x})
    ident=plan["identity_grammar_input"]
    out.append({"path":"grammar-inputs/identitygrammar.txt", **{k:ident[k] for k in ("git_blob_sha","size","mode")}})
    seen=set()
    for row in out:
        p=PurePosixPath(row["path"])
        assert not p.is_absolute() and ".." not in p.parts and str(p)==row["path"] and p not in seen
        assert p.suffix.lower() not in FORBIDDEN and not any(i.lower() in {"tester","wrappertests","test","examples","demo","samples"} for i in p.parts)
        assert row["mode"] in {"100644","100755"} and 0<row["size"]<=5_000_000
        assert re.fullmatch("[0-9a-f]{40}",row["git_blob_sha"])
        seen.add(p)
    assert len(out)==1069 and len({x["git_blob_sha"] for x in out})==1066
    assert sum(x["size"] for x in out)==16408880
    return out
def validate(payload,row):
    size=row["size"]; oid=row["git_blob_sha"]
    assert len(payload)==size and hashlib.sha1(f"blob {size}\0".encode()+payload).hexdigest()==oid
    assert b"\0" not in payload and not payload.startswith(b"version https://git-lfs")
    payload.decode("utf-8")
    return hashlib.sha256(payload).hexdigest()
def verify(dest):
    rows=approved()
    meta=json.loads((dest/"provenance.json").read_text())
    assert meta["sdk_commit"]==COMMIT and meta["all_fetched_blobs_exact_approved"] is True
    proof={x["path"]:x for x in meta["files"]}
    assert len(proof)==len(rows)==len(meta["files"])
    current={str(p.relative_to(dest)) for p in dest.rglob("*") if p.is_file() or p.is_symlink()}
    assert current == set(proof)|{"provenance.json"}
    for row in rows:
        p=dest/row["path"]
        assert p.is_file() and not p.is_symlink()
        h=validate(p.read_bytes(),row)
        assert h==proof[row["path"]]["sha256"]
    print(f"Verified {len(rows)} reviewed source-only files incl. identity grammar text")
def acquire(dest):
    rows=approved()
    if dest.exists(): raise ValueError("fresh destination required")
    dest.parent.mkdir(parents=True,exist_ok=True)
    env=dict(os.environ,GIT_TRACE_PACKET="1")
    def run(args,**kwargs): return subprocess.run(args,check=True,capture_output=True,timeout=600,**kwargs)
    remote=run(["git","-c","protocol.version=2","ls-remote",REMOTE,"refs/tags/5.5.52","refs/tags/5.5.52^{}"],env=env)
    if not re.search(br"fetch=[^\n]*\bfilter\b",remote.stderr):
        raise ValueError("explicit filtered fetch unavailable")
    if COMMIT.encode() not in remote.stdout: raise ValueError("pinned tag mismatch")
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix=".liblinphone-") as tmp:
        repo=Path(tmp)/"objects"; repo.mkdir()
        run(["git","-C",str(repo),"init","-q"]); run(["git","-C",str(repo),"remote","add","origin",REMOTE])
        ids=sorted({x["git_blob_sha"] for x in rows})
        cmd=["git","-C",str(repo),"-c","protocol.version=2","-c","maintenance.auto=false","-c","gc.auto=0","-c","fetch.negotiationAlgorithm=noop"]
        env=dict(os.environ,GIT_NO_LAZY_FETCH="1")
        run(cmd+["fetch","--no-auto-maintenance","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],env=env)
        inv=run(cmd+["cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env).stdout.decode()
        blobs={}; metadata={"commit":0,"tree":0}
        for line in inv.splitlines():
            typ,oid,n=line.split()
            if typ=="blob": blobs[oid]=int(n)
            elif typ in metadata: metadata[typ]+=1
            else: raise ValueError(f"unexpected object type {typ}")
        assert set(blobs)==set(ids), "unexpected or missing blob; no source materialized"
        stage=Path(tmp)/"stage"; stage.mkdir()
        proof=[]
        for row in rows:
            oid=row["git_blob_sha"]; assert blobs[oid]==row["size"]
            payload=run(cmd+["cat-file","blob",oid],env=env).stdout
            sha256=validate(payload,row)
            p=stage/row["path"];p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(payload)
            if row["mode"]=="100755": p.chmod(0o755)
            proof.append({**row,"sha256":sha256})
        meta={"schema":1,"sdk_commit":COMMIT,"source_inventory_only":True,"all_fetched_blobs_exact_approved":True,"explicit_blob_object_count":len(blobs),"ignored_metadata_objects":metadata,"files":proof,"materialized_bytes":sum(x["size"] for x in proof),"android_build_verified":False,"complete_corresponding_source_verified":False}
        (stage/"provenance.json").write_text(json.dumps(meta,indent=2)+"\n")
        stage.rename(dest)
    verify(dest)
if __name__=="__main__":
    parser=argparse.ArgumentParser(); group=parser.add_mutually_exclusive_group()
    group.add_argument("--retrieve",type=Path); group.add_argument("--verify-cache",type=Path)
    args=parser.parse_args()
    if args.retrieve: acquire(args.retrieve.absolute())
    elif args.verify_cache: verify(args.verify_cache.absolute())
    else:
        rows=approved(); print(f"Reviewed {len(rows)} source-only paths (includes exact identity grammar input; no acquisition)")
