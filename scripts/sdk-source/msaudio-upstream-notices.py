#!/usr/bin/env python3
"""Recover only three exact upstream WebRTC legal notices tied to vendor README revision."""
from __future__ import annotations
import argparse, base64, hashlib, json, pathlib, subprocess, tempfile, shutil
HERE = pathlib.Path(__file__).resolve().parent
REV = "ca932cbe20e11eca8f29b48ba4e4967a9c4d556a"
BASE = "https://webrtc.googlesource.com/src"
def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("--retrieve",type=pathlib.Path)
    args=a.parse_args()
    p=json.loads((HERE/"msaudio-upstream-notices.json").read_text())
    assert p["commit"]==REV and p["source"]==BASE
    assert {x["path"] for x in p["files"]}=={"LICENSE","AUTHORS","PATENTS"} and len(p["files"])==3
    if args.retrieve is None: print(json.dumps(p,indent=2));return
    dest=args.retrieve
    assert not dest.exists() and not dest.is_symlink()
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".notices-",dir=dest.parent) as work:
        out=pathlib.Path(work)/"notices";out.mkdir()
        for e in p["files"]:
            assert 0<e["size"]<16384
            url=f"{BASE}/+/{REV}/{e['path']}?format=TEXT"
            b64=subprocess.check_output(["curl","--fail","--silent","--show-error","--proto","=https","--max-time","60","--max-filesize","32768",url])
            b=base64.b64decode(b64,validate=True)
            assert len(b)==e["size"] and hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()==e["git_blob_sha"]
            assert hashlib.sha256(b).hexdigest()==e["sha256"] and b"\0" not in b
            b.decode("utf-8")
            (out/e["path"]).write_bytes(b)
        (out/"provenance.json").write_text(json.dumps(p,indent=2)+"\n")
        shutil.move(str(out),dest)
if __name__=="__main__":
    main()
