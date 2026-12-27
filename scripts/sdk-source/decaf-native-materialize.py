#!/usr/bin/env python3
"""Materialize the explicitly reviewed pinned Decaf native build-source blob set.
No checkout, commit/ref fetch, recursion, submodule fetch, test vector or media download.
Default dry run; --verify-cache is offline. --retrieve writes only verified source bytes.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
import pathlib
import subprocess
import tempfile

M = json.loads(pathlib.Path(__file__).with_name("decaf-pilot-manifest.json").read_text())
COMMIT = "e5cc6240690d3ffdfcbdb1e4e851954b789cd5d9"
ORIGIN = "https://gitlab.linphone.org/BC/public/external/decaf.git"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fdecaf/repository"
FILES = M["native_build_source_allowlist"]
LIMIT = 1024 * 1024
TOTAL_LIMIT = 8 * LIMIT
assert M["commit"] == COMMIT and M["repository"] == ORIGIN
assert len(FILES) == len(set(FILES.values())) == 72
assert all((p.startswith("src/") or p in {"LICENSE.txt","README.md","CMakeLists.txt","Doxyfile.in","cmake/DecafConfig.cmake.in"}) and not pathlib.PurePosixPath(p).is_absolute() and ".." not in pathlib.PurePosixPath(p).parts for p in FILES)


def check_blob(name: str, data: bytes) -> dict:
    if not 0 < len(data) < LIMIT or b"\x00" in data or data.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ValueError(f"Not bounded regular text: {name}")
    data.decode("utf-8")
    sha1 = hashlib.sha1(f"blob {len(data)}\0".encode()+data).hexdigest()
    if sha1 != FILES[name]: raise ValueError(f"Git blob mismatch: {name}")
    digest=hashlib.sha256(data).hexdigest()
    if name == "LICENSE.txt" and digest != M["license"]["sha256"]: raise ValueError("License mismatch")
    return {"path":name,"git_blob_sha":sha1,"sha256":digest,"size":len(data)}


def verify_cache(root: pathlib.Path) -> list[dict]:
    source=root/"source"
    paths=set()
    if source.is_symlink(): raise ValueError("Source root symlink")
    for p in source.rglob("*"):
        if p.is_symlink(): raise ValueError(f"Symlink forbidden: {p}")
        if p.is_file(): paths.add(p.relative_to(source).as_posix())
    if paths != set(FILES): raise ValueError(f"Missing/extra paths: {set(FILES)-paths}, {paths-set(FILES)}")
    proof=json.loads((root/"provenance.json").read_text())
    if proof["commit"] != COMMIT or not proof.get("all_objects_blob_and_exact_allowlist"): raise ValueError("Incorrect provenance")
    expected={f["path"]:f for f in proof["files"]}
    if set(expected)!=paths: raise ValueError("Provenance paths mismatch")
    checked=[]
    for name in sorted(paths):
        x=check_blob(name,(source/name).read_bytes())
        if any(expected[name][k]!=v for k,v in x.items()): raise ValueError(f"Provenance mismatch: {name}")
        checked.append(x)
    if sum(x["size"] for x in checked) > TOTAL_LIMIT: raise ValueError("Total extent exceeded")
    return checked


def exact_tree() -> None:
    seen={}
    lengths=[]
    for page in (1,2,3):
        b=subprocess.check_output(["curl","-fsS","--proto","=https","--max-time","40","--max-filesize",str(LIMIT),"--retry","2",f"{API}/tree?ref={COMMIT}&recursive=true&per_page=100&page={page}"])
        arr=json.loads(b);lengths.append(len(arr))
        for e in arr:
            if e["path"] in seen: raise ValueError("Duplicate tree path")
            seen[e["path"]]=e
    if lengths != [100,45,0] or len(seen)!=145 or any(e["mode"]=="160000" for e in seen.values()): raise ValueError("Unexpected pinned tree")
    for name,sha in FILES.items():
        e=seen[name]
        if (e["mode"],e["type"],e["id"]) != ("100644","blob",sha): raise ValueError(f"Unreviewed file: {name}")


def retrieve(dest: pathlib.Path) -> None:
    if dest.exists() or dest.is_symlink(): raise ValueError("Fresh destination required")
    exact_tree()
    with tempfile.TemporaryDirectory(prefix="decaf-explicit-blobs-") as t:
        subprocess.check_call(["git","-C",t,"init","-q"])
        subprocess.check_call(["git","-C",t,"remote","add","origin",ORIGIN])
        # ls-remote reads protocol negotiation/ref metadata only; it does not download objects.
        env=dict(os.environ,GIT_TRACE_PACKET="1",GIT_TERMINAL_PROMPT="0")
        advert=subprocess.run(["git","-C",t,"-c","protocol.version=2","ls-remote","origin","HEAD"],env=env,capture_output=True,check=True)
        trace=advert.stderr.decode("utf-8",errors="replace")
        if not any("fetch=" in line and "filter" in line for line in trace.splitlines()): raise ValueError("Vendor did not advertise filtered protocol-v2 fetch; refusing")
        ids=sorted(set(FILES.values()))
        subprocess.check_call(["git","-C",t,"-c","protocol.version=2","fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],env=dict(os.environ,GIT_TERMINAL_PROMPT="0"))
        objlist=subprocess.check_output(["git","-C",t,"cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],text=True)
        entries=[line.split() for line in objlist.splitlines()]
        if len(entries)!=len(ids) or {x[1] for x in entries}!=set(ids) or any(x[0]!="blob" for x in entries): raise ValueError("Fetched objects differ from exact approved blobs")
        sizes={x[1]:int(x[2]) for x in entries}
        if any(not 0<n<LIMIT for n in sizes.values()) or sum(sizes.values())>TOTAL_LIMIT: raise ValueError("Object extent exceeds review")
        saved=[]
        for name,sha in FILES.items():
            raw=subprocess.check_output(["git","-C",t,"cat-file","blob",sha])
            if len(raw)!=sizes[sha]:raise ValueError("Object size mismatch")
            p=check_blob(name,raw);saved.append((name,raw,p))
        # No destination output until the entire approved set has been verified.
        dest.mkdir()
        for name,raw,_ in saved:
            p=dest/"source"/name;p.parent.mkdir(parents=True,exist_ok=True)
            with p.open("xb") as f:f.write(raw)
        proof={"schema":1,"commit":COMMIT,"repository":ORIGIN,"tree_entries":145,"tree_pages":[100,45,0],"license":M["license"],"files":[p for _,_,p in saved],"materialized_bytes":sum(len(raw) for _,raw,_ in saved),"explicit_blob_object_count":len(entries),"all_objects_blob_and_exact_allowlist":True,"native_build_source_allowlist_complete":True,"source_package_complete":False,"host_build_verified":False,"android_build_verified":False}
        (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    print(f"Materialized {len(verify_cache(dest))} exact native source files")


def main() -> None:
    p=argparse.ArgumentParser(description=__doc__);g=p.add_mutually_exclusive_group();g.add_argument("--retrieve",type=pathlib.Path);g.add_argument("--verify-cache",type=pathlib.Path);a=p.parse_args()
    if a.retrieve:retrieve(a.retrieve)
    elif a.verify_cache:
        files=verify_cache(a.verify_cache);print(f"Verified {len(files)} exact source files ({sum(x['size'] for x in files)} bytes)")
    else:print(json.dumps({"commit":COMMIT,"reviewed_allowlist":FILES,"retrieved":False},indent=2))

if __name__=="__main__":main()
