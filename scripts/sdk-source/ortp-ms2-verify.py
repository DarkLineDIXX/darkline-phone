#!/usr/bin/env python3
"""Exact reviewed oRTP/Mediastreamer2 source-only verification/retrieval; offline by default."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import materialize_sdk_source as common
import verify_sdk_source as pinned

HERE = Path(__file__).resolve().parent
COMMIT = "40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
URL = "https://gitlab.linphone.org/BC/public/linphone-sdk.git"
COMPONENTS = {"ortp", "mediastreamer2"}
MAX_TOTAL = 8 * 1024 * 1024

# Exact plain source-text exceptions: required CMake header-generation inputs.
TEXT_GENERATOR_INPUTS = frozenset({
    "mediastreamer2/define-filters.awk",
    "mediastreamer2/define-ms_base_filter_descs.awk",
    "mediastreamer2/define-ms_voip_filter_descs.awk",
    "mediastreamer2/extract-filters-names.awk",
    "mediastreamer2/src/YCbCr_to_RGB.frag",
    "mediastreamer2/src/YCbCr_to_RGB_es.frag",
    "mediastreamer2/src/screen_transform.vert",
    "mediastreamer2/src/screen_transform_es.vert",
    "mediastreamer2/src/yuv2rgb.fs",
    "mediastreamer2/src/yuv2rgb.vs",
})

def manifests():
    plan = json.loads((HERE/"ortp-ms2-source-plan.json").read_text())
    proof = json.loads((HERE/"ortp-ms2-source-provenance.json").read_text())
    for m in (plan, proof):
        if (m["commit"],m["source_git_url"],m["mirror_tree_api"],m["tree_entries"],set(m["components"])) != (
                COMMIT,URL,pinned.TREE_URL,6633,COMPONENTS):
            raise ValueError("wrong SDK source identity")
    rows = {r["path"]:r for r in plan["files"]}
    verified = {r["path"]:r for r in proof["files"]}
    if len(rows)!=len(plan["files"]) or len(verified)!=len(proof["files"]) or rows.keys()!=verified.keys() or len(rows)!=336:
        raise ValueError("duplicate/missing reviewed source path")
    for path,row in rows.items():
        if path.split("/",1)[0] not in COMPONENTS or not (common.allowed_source_path(path) or path in TEXT_GENERATOR_INPUTS):
            raise ValueError("unsafe source path")
        if row["mode"]!="100644" or not re.fullmatch(r"[0-9a-f]{40}",row["git_blob_sha"]) or not 0<row["size"]<=common.MAX_FILE:
            raise ValueError("invalid source metadata")
        v=verified[path]
        if any(v[k]!=row[k] for k in ("path","mode","size","git_blob_sha")) or not re.fullmatch(r"[0-9a-f]{64}",v["sha256"]):
            raise ValueError("invalid source digest")
    if sum(r["size"] for r in verified.values())!=proof["materialized_bytes"] or proof["materialized_bytes"]!=3598888:
        raise ValueError("invalid source-byte budget")
    return verified,proof

def check_bytes(row,data):
    if common.check_text(row,data)!=row["sha256"]:
        raise ValueError("SHA256 mismatch: "+row["path"])

def verify_cache(root,records):
    for c in sorted(COMPONENTS):
        source=root/c/"source"
        if not source.is_dir() or source.is_symlink():
            raise ValueError("missing source directory")
        expected={p for p in records if p.startswith(c+"/")}
        actual=set()
        for f in source.rglob("*"):
            if f.is_symlink():
                raise ValueError("symlink found: "+str(f))
            if f.is_dir():
                continue
            name=c+"/"+f.relative_to(source).as_posix()
            if not f.is_file() or name not in expected or f.stat().st_size!=records[name]["size"]:
                raise ValueError("unexpected cache file: "+name)
            check_bytes(records[name],f.read_bytes())
            actual.add(name)
        if actual!=expected:
            raise ValueError("missing exact source file")
        print(f"{c}: verified {len(actual)} exact source files")

def retrieve(root,records,proof):
    if root.exists() or root.is_symlink():
        raise ValueError("destination must be fresh")
    tree=pinned.parse_json(pinned.fetch_metadata(pinned.TREE_URL))
    manifest=json.loads((HERE.parent.parent/"docs/linphone-5.5.52-source-manifest.json").read_text())
    indexed=common.checked_tree(tree,manifest)
    for path,row in records.items():
        e=indexed[path]
        if (e["type"],e["mode"],e["sha"],e["size"])!=("blob",row["mode"],row["git_blob_sha"],row["size"]):
            raise ValueError("vendor source metadata mismatch")
    ids={r["git_blob_sha"] for r in records.values()}
    env=dict(os.environ,GIT_TERMINAL_PROMPT="0")
    with tempfile.TemporaryDirectory(prefix="ortp-ms2-reviewed-") as temp:
        git=["git","-C",temp,"-c","protocol.version=2","-c","http.followRedirects=false","-c","credential.helper="]
        subprocess.run(git+["init","-q"],check=True,env=env)
        subprocess.run(git+["remote","add","origin",URL],check=True,env=env)
        probe=subprocess.run(git+["ls-remote","origin","HEAD"],check=True,capture_output=True,env=dict(env,GIT_TRACE_PACKET="1"),timeout=90)
        if not re.search(rb"fetch=[^\r\n]*\bfilter\b",probe.stderr):
            raise ValueError("required Git filter capability missing")
        subprocess.run(git+["fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*sorted(ids)],check=True,env=env,timeout=180)
        lines=subprocess.check_output(git+["cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env).decode().splitlines()
        objects={}
        for line in lines:
            typ,oid,size=line.split()
            if typ!="blob" or oid in objects or oid not in ids or not 0<int(size)<=common.MAX_FILE:
                raise ValueError("unexpected Git object")
            objects[oid]=int(size)
        if objects.keys()!=ids or sum(objects.values())>MAX_TOTAL:
            raise ValueError("incomplete or excessive Git transfer")
        result={}
        for path,row in records.items():
            if objects[row["git_blob_sha"]]!=row["size"]:
                raise ValueError("Git object size differs")
            data=subprocess.check_output(git+["cat-file","blob",row["git_blob_sha"]],env=dict(env,GIT_NO_LAZY_FETCH="1"))
            check_bytes(row,data)
            result[path]=data
        root.mkdir()
        for path,data in result.items():
            c,name=path.split("/",1)
            f=root/c/"source"/name
            f.parent.mkdir(parents=True,exist_ok=True)
            with f.open("xb") as out:
                out.write(data)
        for c in COMPONENTS:
            local=[row for row in records.values() if row["path"].startswith(c+"/")]
            (root/c/"provenance.json").write_text(json.dumps({**proof,"components":[c],"files":local,"materialized_bytes":sum(r["size"] for r in local)},indent=2)+"\n")
    verify_cache(root,records)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    modes=p.add_mutually_exclusive_group()
    modes.add_argument("--verify-cache",type=Path)
    modes.add_argument("--retrieve",type=Path)
    args=p.parse_args()
    records,proof=manifests()
    if args.retrieve is not None:
        retrieve(args.retrieve,records,proof)
    elif args.verify_cache is not None:
        verify_cache(args.verify_cache,records)
    else:
        print(json.dumps({"commit":COMMIT,"reviewed_files":len(records),"materialized_bytes":proof["materialized_bytes"],"network":False},indent=2))
if __name__=="__main__":
    main()
