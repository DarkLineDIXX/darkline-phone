#!/usr/bin/env python3
"""Verify or retrieve the exact reviewed Speex vendor source-only scope.

No network unless --retrieve is explicitly selected. Never fetch a commit,
branch, tag, tree, archive, test vector, media or binary. A clean result verifies
source identity, not Android linkage or full Corresponding Source.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
PLAN = HERE / "speex-source-plan.json"
PROOF = HERE / "speex-pilot-provenance.json"
COMMIT = "52f01d5a680efd0433df5e130997f01e1976939a"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fspeex/repository"
URL = "https://gitlab.linphone.org/BC/public/external/speex.git"
MAX_FILE = 1024 * 1024
MAX_TOTAL = 4 * MAX_FILE

def read_manifests():
    plan = json.loads(PLAN.read_text())
    proof = json.loads(PROOF.read_text())
    for m in (plan, proof):
        if (m["commit"], m["vendor_api"], m["vendor_url"], m["tree_entries"]) != (COMMIT, API, URL, 364):
            raise ValueError("unexpected pinned source identity")
    selected = {r["path"]: r for r in plan["files"]}
    verified = {r["path"]: r for r in proof["files"]}
    if len(selected) != len(plan["files"]) or len(verified) != len(proof["files"]) or selected.keys() != verified.keys():
        raise ValueError("duplicate/missing manifest path")
    for path, rec in selected.items():
        p = PurePosixPath(path)
        if p.is_absolute() or ".." in p.parts or not re.fullmatch(r"[A-Za-z0-9_./-]+", path):
            raise ValueError(f"unsafe path: {path}")
        if path != "test_inline.c" and p.name.lower().startswith("test"):
            raise ValueError("test program/fixture excluded")
        if not (path in {"COPYING","AUTHORS","README","CMakeLists.txt","config.h.cmake","speex.pc.in","speexdsp.pc.in","test_inline.c","include/CMakeLists.txt","libspeex/CMakeLists.txt"} or
                (path.startswith("include/speex/") and path.endswith((".h",".h.cmake"))) or
                (path.startswith("libspeex/") and path.endswith((".c",".h")))):
            raise ValueError(f"not reviewed source/build/notice: {path}")
        v = verified[path]
        if not re.fullmatch(r"[0-9a-f]{40}", rec["blob"]) or (rec["mode"] != "100644" and (path, rec["mode"]) != ("libspeex/scal.c","100755")):
            raise ValueError("invalid Git identity/mode")
        if any(v[k]!=rec[k] for k in ("path","blob","mode")) or not re.fullmatch(r"[0-9a-f]{64}",v["sha256"]) or not 0<v["size"]<=MAX_FILE:
            raise ValueError(f"invalid proof: {path}")
    if sum(r["size"] for r in verified.values()) != proof["materialized_bytes"] or proof["materialized_bytes"] > MAX_TOTAL:
        raise ValueError("invalid total bytes")
    if verified["COPYING"]["sha256"] != plan["license_sha256"] or plan["license_sha256"] != proof["license_sha256"]:
        raise ValueError("license hash discrepancy")
    return verified, proof

def check_bytes(data, row):
    raw = b"blob " + str(len(data)).encode() + b"\0" + data
    if (len(data),hashlib.sha1(raw).hexdigest(),hashlib.sha256(data).hexdigest()) != (row["size"],row["blob"],row["sha256"]):
        raise ValueError(f"byte identity mismatch: {row['path']}")
    if b"\0" in data or data.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ValueError(f"not plain regular source: {row['path']}")
    data.decode("utf-8")

def verify_cache(path, records):
    source=path/"source"
    if source.is_symlink() or not source.is_dir():
        raise ValueError("missing regular source directory")
    actual=set()
    for r in source.rglob("*"):
        if r.is_symlink():
            raise ValueError(f"symlink in cache: {r}")
        if r.is_dir():
            continue
        if not r.is_file():
            raise ValueError(f"nonregular source: {r}")
        name=r.relative_to(source).as_posix()
        if name not in records or r.stat().st_size != records[name]["size"]:
            raise ValueError(f"unexpected file: {name}")
        check_bytes(r.read_bytes(),records[name])
        actual.add(name)
    if actual != records.keys():
        raise ValueError("missing approved source")
    print(f"Verified {len(actual)} exact regular source files")

def verify_tree(records):
    all_entries={}
    for page in range(1,5):
        url=f"{API}/tree?ref={COMMIT}&recursive=true&per_page=100&page={page}"
        raw=subprocess.check_output(["curl","--fail","--silent","--show-error","--proto","=https","--max-time","60","--max-filesize","1000000",url])
        entries=json.loads(raw)
        if len(entries)!=(100 if page<4 else 64):
            raise ValueError("unexpected exact tree pagination")
        for e in entries:
            if e["path"] in all_entries:
                raise ValueError("duplicate vendor tree path")
            all_entries[e["path"]]=e
    for path,row in records.items():
        e=all_entries[path]
        if (e["type"],e["mode"],e["id"]) != ("blob",row["mode"],row["blob"]):
            raise ValueError(f"vendor Git tree mismatch: {path}")

def retrieve(dest, records, proof):
    if dest.exists() or dest.is_symlink():
        raise ValueError("retrieve destination must be fresh")
    verify_tree(records)
    env=dict(os.environ,GIT_TERMINAL_PROMPT="0")
    with tempfile.TemporaryDirectory(prefix="speex-reviewed-objects-") as temp:
        git=["git","-C",temp,"-c","protocol.version=2","-c","http.followRedirects=false","-c","credential.helper="]
        subprocess.run(git+["init","-q"],check=True,env=env)
        subprocess.run(git+["remote","add","origin",URL],check=True,env=env)
        probe=subprocess.run(git+["ls-remote","origin","HEAD"],check=True,capture_output=True,env=dict(env,GIT_TRACE_PACKET="1"),timeout=90)
        if not re.search(rb"fetch=[^\r\n]*\bfilter\b",probe.stderr):
            raise ValueError("Git remote did not advertise required blob filter")
        ids=sorted({r["blob"] for r in records.values()})
        subprocess.run(git+["fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],check=True,env=env,timeout=180)
        listed=subprocess.check_output(git+["cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env).decode().splitlines()
        objects={}
        for line in listed:
            typ,oid,size=line.split()
            if typ!="blob" or oid in objects or oid not in ids or not 0<int(size)<=MAX_FILE:
                raise ValueError("unexpected downloaded Git object")
            objects[oid]=int(size)
        if set(objects)!=set(ids) or sum(objects.values())>MAX_TOTAL:
            raise ValueError("incomplete or excess downloaded Git objects")
        result={}
        for name,row in records.items():
            if objects[row["blob"]]!=row["size"]:
                raise ValueError("unexpected Git blob size")
            data=subprocess.check_output(git+["cat-file","blob",row["blob"]],env=dict(env,GIT_NO_LAZY_FETCH="1"))
            check_bytes(data,row)
            result[name]=data
        dest.mkdir()
        for name,data in result.items():
            f=dest/"source"/name
            f.parent.mkdir(parents=True,exist_ok=True)
            with f.open("xb") as out:
                out.write(data)
        (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    verify_cache(dest,records)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    mode=p.add_mutually_exclusive_group()
    mode.add_argument("--verify-cache",type=Path)
    mode.add_argument("--retrieve",type=Path)
    args=p.parse_args()
    records,proof=read_manifests()
    if args.retrieve is not None:
        retrieve(args.retrieve,records,proof)
    elif args.verify_cache is not None:
        verify_cache(args.verify_cache,records)
    else:
        print(json.dumps({"commit":COMMIT,"reviewed_paths":len(records),"verified_bytes":proof["materialized_bytes"],"network":False},indent=2))

if __name__=="__main__":
    main()
