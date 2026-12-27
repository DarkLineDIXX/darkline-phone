#!/usr/bin/env python3
"""Assemble exact source-only cache for an engineering Android SDK build.
No downloading, no publishing; stage is explicitly not a release approval.
"""
import argparse, hashlib, json, pathlib, subprocess
ROOT=pathlib.Path(__file__).resolve().parent
LAYOUT={
 "sdk-controls":"","sdk-control-extra":"",
 "jsoncpp":"external/jsoncpp","libxml2-batch":"external/libxml2",
 "speex":"external/speex","opus":"external/opus","opus-android-extension":"external/opus",
 "srtp":"external/srtp","srtp-mbedtls-extension":"external/srtp",
 "sqlite3-upstream":"external/sqlite3","decaf":"external/decaf","mbedtls-full":"external/mbedtls",
 "bctoolbox":"bctoolbox","belle-sip":"belle-sip","belr":"belr","bzrtp":"bzrtp",
 "ortp":"ortp","mediastreamer2":"mediastreamer2","liblinphone":"liblinphone"}
FORBIDDEN={".wav",".mp3",".ogg",".flac",".mkv",".mp4",".webm",".png",".jpg",".zip",".aar",".apk",".jar",".so",".a",".o",".belr",".blr"}
def sha(b):return hashlib.sha256(b).hexdigest()
def blob(b):return hashlib.sha1(f'blob {len(b)}\0'.encode()+b).hexdigest()
def safe(n):
 p=pathlib.PurePosixPath(n)
 if p.is_absolute() or ".." in p.parts or str(p)!=n or p.suffix.lower() in FORBIDDEN:raise ValueError(f"unsafe source path {n}")
 return p
def load(p):return json.loads(p.read_text())
def main():
 ap=argparse.ArgumentParser();ap.add_argument("--cache",type=pathlib.Path,required=True);ap.add_argument("--stage",type=pathlib.Path,required=True);ap.add_argument("--check",action="store_true");a=ap.parse_args()
 cache=a.cache.absolute();stage=a.stage.absolute()
 missing=[n for n in LAYOUT if not (cache/n/"provenance.json").is_file()]
 if missing:
  print("Native source inputs still missing:",", ".join(missing))
  if a.check: return 1
  raise ValueError("incomplete development cache")
 if a.check:
  print("All currently required pilot cache components present (not release approval)")
  return 0
 if stage.exists():raise ValueError("fresh stage required")
 stage.mkdir(parents=True)
 assembled={}
 for n,prefix in LAYOUT.items():
  c=cache/n;meta=load(c/"provenance.json");rows=meta["files"];wanted=set()
  for row in rows:
   path=row["path"]
   if path.startswith(prefix+"/") and prefix and n in ("ortp","mediastreamer2","belr","bzrtp"): path=path[len(prefix)+1:]
   rel=safe(path)
   candidate=c/"source"/rel
   if not candidate.is_file() and n=="liblinphone" and path.startswith("source/"):
    rel=safe(path.removeprefix("source/"));candidate=c/"source"/rel
   if candidate.is_symlink() or not candidate.is_file():raise ValueError(f"missing reviewed regular file {candidate}")
   payload=candidate.read_bytes();oid=row.get("git_blob_sha",row.get("blob"))
   if len(payload)!=row["size"] or blob(payload)!=oid or sha(payload)!=row["sha256"]:raise ValueError("changed source identity: "+str(candidate))
   wanted.add(str(rel))
   if n=="liblinphone" and str(rel)=="grammar-inputs/identitygrammar.txt":
    target="belr/tools/identitygrammar.txt"
   else:target=(prefix+"/" if prefix else "")+str(rel)
   out=stage/safe(target)
   if out.exists():
    if out.read_bytes()!=payload:raise ValueError("overlap differs: "+target)
   else:out.parent.mkdir(parents=True,exist_ok=True);out.write_bytes(payload)
   assembled[target]={"sha256":sha(payload),"git_blob_sha":oid,"size":len(payload),"component":n}
  actual={str(x.relative_to(c/"source")) for x in (c/"source").rglob("*") if x.is_file() or x.is_symlink()}
  if actual!=wanted:raise ValueError("cache inventory differs: "+n)
 (stage/"darkline-assembly-provenance.json").write_text(json.dumps({"files":assembled,"source_package_complete":False,"public_release_approved":False},indent=2)+"\n")
 print("Assembled",len(assembled),"reviewed text source paths")
 return 0
if __name__=="__main__":raise SystemExit(main())
