#!/usr/bin/env python3
"""Normalize reviewed source proofs into a reproducible Git-blob acquisition lock.
Only known SDK locations and explicit file identities are accepted. A lock is
a development input, not a release approval.
"""
import argparse, json, pathlib, re
ROOT=pathlib.Path(__file__).resolve().parent
SDK="https://github.com/BelledonneCommunications/linphone-sdk.git"
COMMIT="40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
BASE=[
 ("sdk-controls","sdk-control-provenance.json","",SDK,COMMIT),
 ("jsoncpp","jsoncpp-pilot-provenance.json","external/jsoncpp",None,None),
 ("libxml2-batch","libxml2-2.15.4-source-provenance.json","external/libxml2","https://github.com/GNOME/libxml2.git","96498992efa48d52b0e8b83058bd88dbdaf153c1"),
 ("speex","speex-pilot-provenance.json","external/speex",None,None),
 ("opus-1.6.1","opus-1.6.1-source-provenance.json","external/opus","https://github.com/xiph/opus.git","22244de5a79bd1d6d623c32e72bf1954b56235be"),
 ("srtp","srtp-source-provenance.json","external/srtp",None,None),
 ("sqlite3","sqlite3-pilot-provenance.json","external/sqlite3",None,None),
 ("decaf","decaf-native-provenance.json","external/decaf",None,None),
 ("mbedtls-sha256","mbedtls-pilot-provenance.json","external/mbedtls",None,None)
]
MORE=[
 ("mbedtls-full","mbedtls-full-provenance.json","external/mbedtls",None,None),
 ("srtp-mbedtls-extension","srtp-mbedtls-extension-provenance.json","external/srtp",None,None),
 ("sdk-control-extra","sdk-control-extra-provenance.json","",SDK,COMMIT),
 ("bctoolbox","bctoolbox-source-provenance.json","bctoolbox",SDK,COMMIT),
 ("belle-sip","belle-sip-source-provenance.json","belle-sip",SDK,COMMIT),
 ("belr","belr-bzrtp-pilot-provenance.json","belr",SDK,COMMIT),
 ("bzrtp","belr-bzrtp-pilot-provenance.json","bzrtp",SDK,COMMIT),
 ("ortp","ortp-ms2-source-provenance.json","ortp",SDK,COMMIT),
 ("mediastreamer2","ortp-ms2-source-provenance.json","mediastreamer2",SDK,COMMIT),
 ("liblinphone","liblinphone-native-source-provenance.json","liblinphone",SDK,COMMIT),
 ("msaaudio","msaudio-aaudio-provenance.json","msaaudio",SDK,COMMIT),
 ("mswebrtc","msaudio-webrtc-provenance.json","mswebrtc",SDK,COMMIT),
 ("rnnoise","rnnoise-source-provenance.json","external/rnnoise",None,None),
 ("ms2-rnnoise-extension","ms2-rnnoise-extension-provenance.json","mediastreamer2",SDK,COMMIT)
]
FORBIDDEN={".wav",".mp3",".ogg",".flac",".m4a",".aac",".mp4",".mkv",".webm",".avi",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".belr",".blr",".png",".jpg",".jpeg",".gif",".webp"}
def normalize(component,proof,prefix,remote,commit,submodules):
 p=ROOT/proof; m=json.loads(p.read_text())
 if remote is None:
  slot=next(x for x in submodules if x["path"]==prefix)
  remote=slot["source_git_url"]; commit=slot["commit"]
 if m.get("commit",m.get("upstream_commit",m.get("sdk_commit")))!=commit:
  raise ValueError(f"pinned commit mismatch: {component}")
 if component=="opus-1.6.1":
  host=m.get("verified_host_ci",{}).get("host_result",{})
  if len(m["files"])!=354 or host.get("commit")!=commit or host.get("source_paths")!=354 or any(host.get(k) is not True for k in ("generic_float_host_verified","generic_fixed_host_verified","required_exports_verified")) or host.get("android_build_verified") is not False or host.get("release_approved") is not False:raise ValueError("maintained Opus actual host receipt incomplete")
 rows=[]
 for x in m["files"]:
  path=x["path"]
  if component in ("belr","bzrtp","ortp","mediastreamer2") and not path.startswith(prefix+"/"): continue
  if component=="liblinphone" and path.startswith("source/"): path=path[len("source/"):]
  if prefix and path.startswith(prefix+"/"): path=path[len(prefix)+1:]
  pure=pathlib.PurePosixPath(path)
  if pure.is_absolute() or ".." in pure.parts or str(pure)!=path or pure.suffix.lower() in FORBIDDEN:
   raise ValueError(f"unsafe or non-source path {component}/{path}")
  if not re.fullmatch(r"[0-9a-f]{40}",x.get("git_blob_sha",x.get("blob",""))) or not re.fullmatch(r"[0-9a-f]{64}",x.get("sha256","")) or not (0<=x["size"]<=16*1024*1024):
   raise ValueError(f"invalid exact source identity {path}")
  origin=remote
  if component=="mbedtls-full" and str(x.get("origin","")).lower() not in ("", "mbedtls", "vendor"):
   if not path.startswith("framework/"): raise ValueError("unexpected nested source origin")
   origin="https://github.com/Mbed-TLS/mbedtls-framework.git"
  rows.append({"path":path,"git_blob_sha":x.get("git_blob_sha") or x["blob"],"sha256":x["sha256"],"size":x["size"],"remote":origin})
 return {"component":component,"prefix":prefix,"commit":commit,"proof":proof,"files":rows}
def main():
 p=argparse.ArgumentParser(); p.add_argument("--include-ready",action="store_true");p.add_argument("--output",type=pathlib.Path,required=True);a=p.parse_args()
 sub=json.loads((ROOT.parent.parent/"docs/linphone-5.5.52-source-manifest.json").read_text())["submodules"]
 components=[]; skipped=[]
 for row in BASE+(MORE if a.include_ready else []):
  if not (ROOT/row[1]).is_file(): skipped.append(row[0]);continue
  if row[0]=="mbedtls-full" and (ROOT / (row[0]+"-reviewed.json")).is_file():
   continue
  try: components.append(normalize(*row,sub))
  except Exception as e:
   if row in BASE: raise
   skipped.append(f"{row[0]}: {e}")
 lock={"schema":"darkline-reviewed-blob-lock-v1","sdk_commit":COMMIT,"components":components,"missing_components":skipped,"separately_acquired_reviewed_manifests":[n for n in ("mbedtls-full-reviewed.json",) if (ROOT/n).is_file()],"source_package_complete":False,"public_release_approved":False}
 a.output.write_text(json.dumps(lock,indent=2)+"\n")
 print("locked",len(components),"components",sum(len(x["files"]) for x in components),"file paths; missing",skipped)
if __name__=="__main__": main()
