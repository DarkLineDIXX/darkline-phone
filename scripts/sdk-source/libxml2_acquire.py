#!/usr/bin/env python3
"""Acquire only the 111 inspected regular build/source/notice paths of vendor XML2.
Default is offline manifest audit; --execute is required for exact blob retrieval.
No ref fetching, checkout, archives, tests, corpus or media.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import tempfile

MANIFEST=Path(__file__).with_name("libxml2-reviewed-source.json")
MANIFEST_SHA256="2be0ff6c71714296dc7ba6db7cabe4d715374c1e672650a66b2f0bb857443241"
REMOTE="https://gitlab.linphone.org/BC/public/external/libxml2.git"
COMMIT="d6131eb375dd507006ed4d3541915cb1b3da5aa2"
def run(cmd, **kw):
    return subprocess.run(cmd,check=True,capture_output=True,timeout=180,**kw)
def load():
    raw=MANIFEST.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=MANIFEST_SHA256:
        raise ValueError("reviewed path list changed")
    m=json.loads(raw); rows=m["files"]
    if (m["commit"],m["source_git_url"],len(rows))!=(COMMIT,REMOTE,111):
        raise ValueError("unexpected review scope")
    seen=set()
    for x in rows:
        p=PurePosixPath(x["path"])
        if (p.is_absolute() or ".." in p.parts or str(p)!=x["path"] or x["mode"]!="100644" or
            not re.fullmatch(r"[0-9a-f]{40}",x["git_blob_sha"]) or x["git_blob_sha"] in seen):
            raise ValueError("unsafe/duplicate source path")
        if not (p.name in ("Copyright","CMakeLists.txt","config.h.cmake","libxml2.syms") or
                (p.suffix in (".c",".h") and (len(p.parts)==1 or str(p).startswith("include/libxml/"))) or
                (str(p).startswith("include/libxml/") and str(p).endswith(".h.in"))):
            raise ValueError("non-reviewed source class")
        seen.add(x["git_blob_sha"])
    return m
def acquire(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir():
        raise ValueError("destination must be fresh with existing parent")
    # ls-remote only reads refs/capabilities; no source objects fetched here.
    env=dict(os.environ,GIT_TRACE_PACKET="1")
    q=run(["git","-c","protocol.version=2","ls-remote",REMOTE,"HEAD"],env=env)
    if not re.search(br"fetch=[^\n]*\bfilter\b",q.stderr):
        raise ValueError("remote did not advertise protocol v2 filtering")
    if COMMIT.encode() not in q.stdout:
        raise ValueError("vendor HEAD no longer exact reviewed commit; review pinned refs")
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix=".xml2-reviewed-") as temp:
        root=Path(temp); git=root/"objects"; git.mkdir()
        run(["git","-C",str(git),"init","-q"])
        run(["git","-C",str(git),"remote","add","origin",REMOTE])
        ids=[x["git_blob_sha"] for x in m["files"]]
        run(["git","-C",str(git),"-c","protocol.version=2","fetch","--no-tags",
             "--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids])
        catalog={}
        objects=run(["git","-C",str(git),"cat-file","--batch-all-objects",
                     "--batch-check=%(objecttype) %(objectname) %(objectsize)"]).stdout
        for line in objects.decode("ascii").splitlines():
            kind,oid,size=line.split()
            if kind!="blob" or oid in catalog:
                raise ValueError("unexpected object type/duplicate")
            catalog[oid]=int(size)
        if set(catalog)!=set(ids) or sum(catalog.values())>40*1024*1024:
            raise ValueError("received object set does not equal reviewed list")
        stage=root/"stage"; files=stage/"source"; files.mkdir(parents=True)
        evidence=[]
        for item in m["files"]:
            oid=item["git_blob_sha"]; n=catalog[oid]
            data=run(["git","-C",str(git),"cat-file","blob",oid]).stdout
            if len(data)!=n or hashlib.sha1(f"blob {n}\0".encode()+data).hexdigest()!=oid or b"\0" in data:
                raise ValueError(f"wrong object: {item['path']}")
            if data.startswith(b"version https://git-lfs.github.com/spec/v1"):
                raise ValueError("LFS pointer is not source")
            # The reviewed legacy C source may contain ISO-8859-1 comments.
            # Reject binary control characters, except normal source whitespace.
            if any(v<32 and v not in (9,10,12,13) for v in data):
                raise ValueError("unexpected non-text control character")
            try: data.decode("utf-8"); encoding="utf-8"
            except UnicodeDecodeError: data.decode("iso-8859-1"); encoding="iso-8859-1-source"
            output=files/item["path"]; output.parent.mkdir(parents=True,exist_ok=True); output.write_bytes(data)
            evidence.append({"path":item["path"],"git_blob_sha":oid,"sha256":hashlib.sha256(data).hexdigest(),
                             "size":n,"encoding":encoding})
        if hashlib.sha256((files/"Copyright").read_bytes()).hexdigest()!="c5c63674f8a83c4d2e385d96d1c670a03cb871ba2927755467017317878574bd":
            raise ValueError("license digest mismatch")
        provenance={**{k:v for k,v in m.items() if k!="files"},"files":evidence,
                    "materialized_bytes":sum(x["size"] for x in evidence),"source_package_complete":False,
                    "public_release_approved":False,"native_host_build_verified":False}
        (stage/"provenance.json").write_text(json.dumps(provenance,indent=2)+"\n")
        stage.rename(dest)
        print(json.dumps({"materialized":len(evidence),"bytes":provenance["materialized_bytes"],
                          "source_package_complete":False,"public_release_approved":False}))
if __name__=="__main__":
    p=argparse.ArgumentParser(); p.add_argument("--execute",action="store_true"); p.add_argument("--destination",type=Path)
    args=p.parse_args(); manifest=load()
    if args.execute:
        if args.destination is None: p.error("--destination is required for execute")
        acquire(manifest,args.destination.absolute())
    else:
        print(json.dumps({"reviewed_paths":len(manifest["files"]),"source_package_complete":False,"public_release_approved":False}))
