#!/usr/bin/env python3
"""Offline check of reviewed source-cache component layout and exact content.
This checks identity and completeness against one partial manifest, not legal
sufficiency or full-SDK Corresponding Source. No archive, publishing or networking.
"""
import argparse,hashlib,json,pathlib,re,stat
MAX_FILES=20000; MAX_FILE=16*1024*1024; MAX_TOTAL=512*1024*1024

def verify(root):
    root=pathlib.Path(root)
    manifest=root/"provenance.json"; source=root/"source"
    if root.is_symlink() or manifest.is_symlink() or source.is_symlink() or not source.is_dir() or not manifest.is_file():
        raise ValueError("unexpected cache layout")
    payload=json.loads(manifest.read_bytes())
    files=payload["files"]
    if not isinstance(files,list) or not files or len(files)>MAX_FILES:raise ValueError("invalid manifest count")
    expected={};total=0
    for x in files:
        name=x["path"]; p=pathlib.PurePosixPath(name)
        if p.is_absolute() or ".." in p.parts or str(p)!=name or name in expected or "\\" in name or not name:
            raise ValueError(f"unsafe path {name!r}")
        if not re.fullmatch(r"[a-f0-9]{40}",x["git_blob_sha"]) or not re.fullmatch(r"[a-f0-9]{64}",x["sha256"]):
            raise ValueError(f"invalid hash {name}")
        size=x["size"]
        if not isinstance(size,int) or size<1 or size>MAX_FILE:raise ValueError(f"invalid size {name}")
        total+=size
        if total>MAX_TOTAL:raise ValueError("manifest total exceeds cap")
        expected[name]=x
    found=set()
    for path in source.rglob("*"):
        if path.is_symlink():raise ValueError(f"symlink {path}")
        mode=path.lstat().st_mode
        if stat.S_ISDIR(mode):continue
        if not stat.S_ISREG(mode):raise ValueError(f"nonregular file {path}")
        name=path.relative_to(source).as_posix()
        if name not in expected:raise ValueError(f"unreviewed file {name}")
        x=expected[name]
        if path.stat().st_size!=x["size"]:raise ValueError(f"size mismatch {name}")
        with path.open("rb") as f:
            b=f.read(MAX_FILE+1)
        if len(b)!=x["size"] or hashlib.sha256(b).hexdigest()!=x["sha256"] or hashlib.sha1(b"blob "+str(len(b)).encode()+b"\x00"+b).hexdigest()!=x["git_blob_sha"]:
            raise ValueError(f"hash mismatch {name}")
        found.add(name)
    if found!=set(expected):raise ValueError(f"missing files: {sorted(set(expected)-found)}")
    if payload.get("materialized_bytes")!=total:raise ValueError("manifest byte count mismatch")
    canonical="".join(f'{expected[p]["sha256"]}  {p}\n' for p in sorted(expected))
    return {"component":payload.get("component","unknown"),"commit":payload.get("commit"),"verified_files":len(found),"verified_bytes":total,"content_manifest_sha256":hashlib.sha256(canonical.encode()).hexdigest(),"source_package_complete":False,"public_release_approved":False}

def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("cache",type=pathlib.Path)
    print(json.dumps(verify(p.parse_args().cache),indent=2))
if __name__=="__main__":main()
