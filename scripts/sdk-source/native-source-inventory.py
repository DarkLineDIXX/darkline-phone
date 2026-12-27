#!/usr/bin/env python3
"""Record/check exact patched local source-tree byte inventory, no binary output.
A shared source tree must not be modified by any per-ABI configure or build."""
import argparse, hashlib, json, pathlib, stat

def snapshot(root):
    files={}
    for p in sorted(root.rglob("*")):
        mode=p.lstat().st_mode
        if stat.S_ISDIR(mode):continue
        if not stat.S_ISREG(mode) or p.is_symlink():
            raise ValueError("non-regular source entry: "+str(p))
        h=hashlib.sha256();n=0
        with p.open("rb") as f:
            for chunk in iter(lambda:f.read(1024*1024),b""):
                h.update(chunk);n+=len(chunk)
        files[p.relative_to(root).as_posix()]={"size":n,"sha256":h.hexdigest()}
    if not files:raise ValueError("empty source stage")
    return {"schema":1,"files":files,"source_package_complete":False,"public_release_approved":False}
def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--source",type=pathlib.Path,required=True)
    g=ap.add_mutually_exclusive_group(required=True);g.add_argument("--record",type=pathlib.Path);g.add_argument("--check",type=pathlib.Path)
    a=ap.parse_args();root=a.source.resolve()
    if not root.is_dir():raise ValueError("missing source stage")
    path=(a.record or a.check).resolve()
    if path.is_relative_to(root):raise ValueError("proof must reside outside source stage")
    now=snapshot(root)
    if a.record:
        with path.open("x") as f:json.dump(now,f,indent=2,sort_keys=True);f.write("\n")
    else:
        before=json.loads(path.read_text())
        if now!=before:
            old=before["files"];new=now["files"]
            changed=sorted(k for k in old.keys()&new.keys() if old[k]!=new[k])
            raise ValueError("source mutated: added="+str(sorted(new.keys()-old.keys())[:20])+" removed="+str(sorted(old.keys()-new.keys())[:20])+" changed="+str(changed[:20]))
    print(f"Verified source stage inventory: {len(now['files'])} regular files")
if __name__=="__main__":main()
