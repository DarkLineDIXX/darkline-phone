#!/usr/bin/env python3
"""Fetch only exact reviewed Git objects, write a source-only development cache.

No checkout, no ref/commit fetch, no submodule recursion, no archives/media.
The lock comes from committed, reviewed per-file provenance. Unexpected blobs
abort. Git commits/trees returned as negotiation metadata are never extracted.
"""
import argparse, collections, hashlib, json, os, pathlib, re, subprocess, tempfile
from urllib.parse import urlparse
SAFE_REMOTE=re.compile(r"https://(?:gitlab\.linphone\.org/BC/public/(?:external/)?[A-Za-z0-9_.-]+\.git|github\.com/BelledonneCommunications/linphone-sdk\.git|github\.com/Mbed-TLS/mbedtls-framework\.git|github\.com/GNOME/libxml2\.git)\Z")
FORBIDDEN={".wav",".mp3",".ogg",".flac",".m4a",".aac",".mp4",".mkv",".webm",".avi",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".belr",".blr",".png",".jpg",".jpeg",".gif",".webp"}
def path_ok(name):
 p=pathlib.PurePosixPath(name)
 return bool(name) and not p.is_absolute() and ".." not in p.parts and str(p)==name and p.suffix.lower() not in FORBIDDEN
def sha(b): return hashlib.sha256(b).hexdigest()
def blob(b): return hashlib.sha1(f'blob {len(b)}\0'.encode()+b).hexdigest()
def run(c,**kw): return subprocess.run(c,check=True,capture_output=True,timeout=600,**kw)
def validate(lock):
 if lock.get("schema")!="darkline-reviewed-blob-lock-v1" or lock.get("source_package_complete") is not False or lock.get("public_release_approved") is not False:
  raise ValueError("not an approved development lock schema")
 components=lock["components"]; names=set(); total=0
 for component in components:
  name=component["component"]
  if name in names or not re.fullmatch(r"[a-z0-9-]+",name):raise ValueError("invalid component name")
  names.add(name);files=component["files"];paths=set()
  for f in files:
   path=f["path"]
   if not path_ok(path) or path in paths or not SAFE_REMOTE.fullmatch(f["remote"]):
    raise ValueError(f"unreviewed source path/remote: {name}/{path}")
   paths.add(path)
   if not re.fullmatch(r"[0-9a-f]{40}",f["git_blob_sha"]) or not re.fullmatch(r"[0-9a-f]{64}",f["sha256"]) or not isinstance(f["size"],int) or not 0<=f["size"]<=16*1024*1024:
    raise ValueError("invalid exact source identity")
   total+=f["size"]
 if total>200*1024*1024:raise ValueError("reviewed cache size exceeds bound")
 return components
def fetch(components,destination):
 if destination.exists() or destination.is_symlink() or not destination.parent.is_dir():raise ValueError("fresh destination required")
 remote_to_items=collections.defaultdict(list)
 for c in components:
  for f in c["files"]: remote_to_items[f["remote"]].append((c,f))
 with tempfile.TemporaryDirectory(prefix=".reviewed-cache-",dir=destination.parent) as work:
  root=pathlib.Path(work);stage=root/"stage";stage.mkdir()
  transports=[]
  for index,(remote,items) in enumerate(sorted(remote_to_items.items())):
   q=run(["git","-c","protocol.version=2","ls-remote",remote,"HEAD"],env={**os.environ,"GIT_TRACE_PACKET":"1"})
   if not re.search(br"fetch=[^\n]*\bfilter\b",q.stderr):raise ValueError("protocol-v2 filter capability missing")
   expected={f["git_blob_sha"] for _,f in items}
   ids=sorted(expected)
   meta=collections.Counter()
   # Isolate bounded object batches to avoid negotiating unrelated refs.
   for start in range(0,len(ids),250):
    batch=ids[start:start+250];g=root/f"repo-{index}-{start}";g.mkdir()
    run(["git","-C",str(g),"init","-q"])
    run(["git","-C",str(g),"remote","add","origin",remote])
    run(["git","-C",str(g),"-c","protocol.version=2","-c","gc.auto=0","-c","maintenance.auto=false",
         "-c","fetch.negotiationAlgorithm=noop","fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*batch],
        env={**os.environ,"GIT_NO_LAZY_FETCH":"1"})
    inventory=run(["git","-C",str(g),"cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"]).stdout
    actual={}
    for line in inventory.decode("ascii").splitlines():
     kind,oid,n=line.split()
     if kind=="blob":
      if oid in actual:raise ValueError("duplicate blob in inventory")
      actual[oid]=int(n)
     elif kind in {"commit","tree","tag"}:meta[kind]+=1
     else:raise ValueError("unexpected object kind")
    if set(actual)!=set(batch):raise ValueError("received blob set differs from approved set")
    for c,f in items:
     oid=f["git_blob_sha"]
     if oid not in actual:continue
     b=run(["git","-C",str(g),"cat-file","blob",oid],env={**os.environ,"GIT_NO_LAZY_FETCH":"1"}).stdout
     if len(b)!=f["size"] or actual[oid]!=len(b) or blob(b)!=oid or sha(b)!=f["sha256"] or b"\0" in b or b.startswith(b"version https://git-lfs.github.com/spec/v1"):
      raise ValueError(f"invalid approved bytes: {c['component']}/{f['path']}")
     if any(v<32 and v not in (9,10,12,13) for v in b):raise ValueError("non-text control character")
     out=stage/c["component"]/"source"/f["path"]
     out.parent.mkdir(parents=True,exist_ok=True)
     if out.exists():raise ValueError("duplicate cache file")
     out.write_bytes(b)
    # explicit objects only; no repo metadata in deliverable
   transports.append({"remote":remote,"approved_blob_count":len(expected),"nonmaterialized_metadata_counts":dict(meta)})
  for c in components:
   path=stage/c["component"]
   actual={str(p.relative_to(path/"source")) for p in (path/"source").rglob("*") if p.is_file()}
   if actual!={f["path"] for f in c["files"]}:raise ValueError("incomplete materialization")
   (path/"provenance.json").write_text(json.dumps({**c,"source_package_complete":False,"public_release_approved":False},indent=2)+"\n")
  (stage/"transport-provenance.json").write_text(json.dumps({"transports":transports,"source_package_complete":False,"public_release_approved":False},indent=2)+"\n")
  stage.rename(destination)
  print("Materialized exactly",sum(len(c["files"]) for c in components),"reviewed source/control/notice paths.")
if __name__=="__main__":
 p=argparse.ArgumentParser();p.add_argument("--lock",type=pathlib.Path,required=True);p.add_argument("--destination",type=pathlib.Path);p.add_argument("--execute",action="store_true");a=p.parse_args()
 components=validate(json.loads(a.lock.read_text()))
 if a.execute:
  if a.destination is None:p.error("destination required")
  fetch(components,a.destination.absolute())
 else: print("Offline verified lock structure:",len(components),"components,",sum(len(c["files"]) for c in components),"paths; not release approval")
