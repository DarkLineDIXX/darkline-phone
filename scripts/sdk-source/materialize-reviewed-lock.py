#!/usr/bin/env python3
"""Fetch only exact reviewed Git objects, write a source-only development cache.

No checkout, no ref/commit fetch, no submodule recursion, no archives/media.
The lock comes from committed, reviewed per-file provenance. Unexpected blobs
abort. Git commits/trees returned as negotiation metadata are never extracted.
"""
import argparse, collections, hashlib, json, os, pathlib, re, subprocess, tempfile
from urllib.parse import urlparse
SAFE_REMOTE=re.compile(r"https://(?:gitlab\.linphone\.org/BC/public/(?:external/)?[A-Za-z0-9_.-]+\.git|github\.com/BelledonneCommunications/linphone-sdk\.git|github\.com/Mbed-TLS/mbedtls-framework\.git|github\.com/GNOME/libxml2\.git|github\.com/xiph/opus\.git)\Z")
FORBIDDEN={".wav",".mp3",".ogg",".flac",".m4a",".aac",".mp4",".mkv",".webm",".avi",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".belr",".blr",".png",".jpg",".jpeg",".gif",".webp"}
OPUS_COMPONENT="opus-1.6.1"
OPUS_REMOTE="https://github.com/xiph/opus.git"
OPUS_COMMIT="22244de5a79bd1d6d623c32e72bf1954b56235be"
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
  if name in names or (name!=OPUS_COMPONENT and not re.fullmatch(r"[a-z0-9-]+",name)):raise ValueError("invalid component name")
  names.add(name);files=component["files"];paths=set()
  if name==OPUS_COMPONENT and (component["commit"]!=OPUS_COMMIT or component["prefix"]!="external/opus" or len(files)!=354):raise ValueError("maintained Opus component scope mismatch")
  for f in files:
   path=f["path"]
   if not path_ok(path) or path in paths or not SAFE_REMOTE.fullmatch(f["remote"]):
    raise ValueError(f"unreviewed source path/remote: {name}/{path}")
   paths.add(path)
   if name==OPUS_COMPONENT or f["remote"]==OPUS_REMOTE:
    if name!=OPUS_COMPONENT or f["remote"]!=OPUS_REMOTE or component["commit"]!=OPUS_COMMIT or component["prefix"]!="external/opus" or len(files)!=354:
     raise ValueError("maintained Opus source scope mismatch")
   if not re.fullmatch(r"[0-9a-f]{40}",f["git_blob_sha"]) or not re.fullmatch(r"[0-9a-f]{64}",f["sha256"]) or not isinstance(f["size"],int) or not 0<=f["size"]<=16*1024*1024:
    raise ValueError("invalid exact source identity")
   total+=f["size"]
 if OPUS_COMPONENT in names and names.intersection({"opus","opus-android-extension"}):raise ValueError("maintained and legacy Opus must never overlap")
 if total>200*1024*1024:raise ValueError("reviewed cache size exceeds bound")
 return components
def fetch(components,destination):
 if destination.exists() or destination.is_symlink() or not destination.parent.is_dir():raise ValueError("fresh destination required")
 remote_to_items=collections.defaultdict(list)
 for c in components:
  if c["component"]==OPUS_COMPONENT:continue
  for f in c["files"]: remote_to_items[f["remote"]].append((c,f))
 with tempfile.TemporaryDirectory(prefix=".reviewed-cache-",dir=destination.parent) as work:
  root=pathlib.Path(work);stage=root/"stage";stage.mkdir()
  transports=[]
  # Maintained upstream Opus has an independently tested exact immutable raw fallback.
  # Materialize only this pinned component with its specialized source-only transport;
  # compare every acquired receipt identity to the compiled lock, not merely its own manifest.
  for c in components:
   if c["component"]!=OPUS_COMPONENT:continue
   import sys
   op=stage/OPUS_COMPONENT
   subprocess.run([sys.executable,"-B",str(pathlib.Path(__file__).resolve().with_name("opus-1.6.1-acquire.py")),"--retrieve",str(op),"--transport","auto"],check=True,timeout=900)
   receipt=json.loads((op/"provenance.json").read_text())
   def identities(rows):return {x["path"]:(x["size"],x["git_blob_sha"],x["sha256"]) for x in rows}
   if receipt["commit"]!=OPUS_COMMIT or len(receipt["files"])!=354 or identities(receipt["files"])!=identities(c["files"]):raise ValueError("maintained Opus receipt differs from compiled lock")
   for f in c["files"]:
    p=op/"source"/f["path"]
    if p.is_symlink() or not p.is_file():raise ValueError("unsafe maintained Opus source file")
    b=p.read_bytes()
    if len(b)!=f["size"] or blob(b)!=f["git_blob_sha"] or sha(b)!=f["sha256"] or b"\0" in b or b.startswith(b"version https://git-lfs") or any(v<32 and v not in (9,10,12,13) for v in b):raise ValueError("invalid maintained Opus exact source bytes")
    b.decode("utf-8")
   transports.append({"remote":OPUS_REMOTE,"approved_blob_count":354,"transport":receipt["transport"],"nonmaterialized_metadata_counts":receipt.get("ignored_metadata_objects",{}),"verified_lock_receipt":True})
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
