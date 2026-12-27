#!/usr/bin/env python3
"""Explicit source text blob retrieval only. No branch fetching, checkout, archive or vendor build."""
from __future__ import annotations
import argparse, hashlib, json, os, pathlib, re, shutil, subprocess, tempfile

HERE = pathlib.Path(__file__).resolve().parent
COMPONENTS = {
    "msaudio": ("msaudio-source-plan.json", "https://gitlab.linphone.org/BC/public/linphone-sdk.git", "40a0da77344ad3a25e2d71dd72154239ba4cb4fe", 576),
    "rnnoise": ("rnnoise-source-plan.json", "https://gitlab.linphone.org/BC/public/external/rnnoise.git", "d107462bff3bcda43d8115487959d1e66da905dc", 42),
}
def git(repo: pathlib.Path, *args: str) -> bytes:
    return subprocess.check_output(["git", "-C", str(repo), *args])
def checked_plan(component):
    name, remote, commit, cardinality = COMPONENTS[component]
    p = json.loads((HERE/name).read_text())
    assert p["remote"] == remote and p["commit"] == commit and len(p["files"]) == cardinality
    seen = set()
    for e in p["files"]:
        path = pathlib.PurePosixPath(e["path"])
        assert not path.is_absolute() and ".." not in path.parts and str(path) == e["path"] and "\\" not in e["path"]
        assert e["path"] not in seen and re.fullmatch("[a-f0-9]{40}", e["git_blob_sha"]) and re.fullmatch("[a-f0-9]{64}", e["sha256"])
        assert 0 <= e["size"] <= 2*1024*1024
        assert path.suffix.lower() not in {".wav", ".mp3", ".ogg", ".flac", ".opus", ".raw", ".pcm", ".pth", ".zip", ".gz", ".bin", ".mp4", ".webm"}
        assert component != "msaudio" or path.parts[0] in {"msaaudio", "mswebrtc"}
        seen.add(e["path"])
    assert sum(e["size"] for e in p["files"]) == p["materialized_bytes"] <= 8*1024*1024
    return p

def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("component", choices=COMPONENTS)
    a.add_argument("--retrieve", type=pathlib.Path)
    args = a.parse_args()
    plan = checked_plan(args.component)
    if args.retrieve is None:
        print(json.dumps(plan, indent=2)); return
    dest = args.retrieve
    assert not dest.exists() and not dest.is_symlink()
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".source-acquire-",dir=dest.parent) as staging:
        root = pathlib.Path(staging); repo = root/"objects"; repo.mkdir()
        git(repo,"init","-q");git(repo,"remote","add","origin",plan["remote"])
        env=dict(os.environ,GIT_TRACE_PACKET="1")
        probe=subprocess.run(["git","-C",str(repo),"-c","protocol.version=2","ls-remote","origin"],capture_output=True,env=env,check=True,timeout=90)
        assert re.search(rb"fetch=[^\r\n]*\bfilter\b",probe.stderr), "server lacks filter support"
        ids=sorted({x["git_blob_sha"] for x in plan["files"]})
        subprocess.run(["git","-C",str(repo),"-c","protocol.version=2","-c","gc.auto=0","-c","fetch.fsckObjects=true",
                        "fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids],check=True,timeout=300)
        rows=[line.split() for line in git(repo,"cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)").decode().splitlines()]
        assert all(x[0]=="blob" for x in rows) and sorted(x[1] for x in rows)==ids, "unapproved Git object"
        sizes={x[1]:int(x[2]) for x in rows}
        out=root/"out";out.mkdir()
        for e in plan["files"]:
            b=git(repo,"cat-file","blob",e["git_blob_sha"])
            assert len(b)==e["size"]==sizes[e["git_blob_sha"]]
            assert hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()==e["git_blob_sha"]
            assert hashlib.sha256(b).hexdigest()==e["sha256"] and b"\0" not in b
            assert not b.startswith(b"version https://git-lfs.github.com/spec/v1")
            b.decode("utf-8")
            f=out/"source"/e["path"];f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(b)
        (out/"provenance.json").write_text(json.dumps(plan,indent=2)+"\n")
        shutil.move(str(out), dest)
        print("verified",len(plan["files"]),"source files",plan["materialized_bytes"],"bytes")

if __name__ == "__main__":
    main()
