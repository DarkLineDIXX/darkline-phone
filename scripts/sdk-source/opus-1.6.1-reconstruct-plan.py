#!/usr/bin/env python3
"""Reconstruct candidate inventory from exactly pinned tree and verified production source lists."""
import hashlib, json, pathlib, re, urllib.request
HERE=pathlib.Path(__file__).resolve().parent
LOCK=json.loads((HERE/"opus-1.6.1-candidate-lock.json").read_text())
BASE="https://api.github.com/repos/xiph/opus/"
RAW="https://raw.githubusercontent.com/xiph/opus/"+LOCK["commit"]+"/"
def require(ok,msg):
    if not ok: raise ValueError(msg)
def api(p):
    with urllib.request.urlopen(BASE+p,timeout=60) as h: return json.load(h)
def verify_bytes(row,b):
    size=row["size"]; oid=row["git_blob_sha"]
    require(len(b)==size and hashlib.sha1(f"blob {size}\0".encode()+b).hexdigest()==oid,"Git blob identity mismatch: "+row["path"])
    require(b"\0" not in b and not b.startswith(b"version https://git-lfs"),"non-text or LFS pointer")
    b.decode("utf8"); h=hashlib.sha256(b).hexdigest()
    require(h==LOCK["notice_sha256"].get(row["path"],h),"notice hash mismatch")
    return h
def construct():
    tag=api("git/ref/tags/v1.6.1")
    require(tag["object"]["type"]=="tag" and tag["object"]["sha"]==LOCK["annotated_tag_object"],"incorrect release tag")
    peeled=api("git/tags/"+LOCK["annotated_tag_object"])
    require(peeled["object"]["type"]=="commit" and peeled["object"]["sha"]==LOCK["commit"],"incorrect tag commit")
    co=api("git/commits/"+LOCK["commit"])
    require(co["tree"]["sha"]==LOCK["tree"],"tree mismatch")
    tr=api("git/trees/"+LOCK["tree"]+"?recursive=1")
    require(tr["sha"]==LOCK["tree"] and not tr["truncated"] and len(tr["tree"])==LOCK["tree_entries"],"incomplete tree")
    t={x["path"]:x for x in tr["tree"] if x["type"]=="blob"}
    mk=("opus_sources.mk","opus_headers.mk","celt_sources.mk","celt_headers.mk","silk_sources.mk","silk_headers.mk")
    roots={"CMakeLists.txt","Makefile.am","opus.pc.in","opus-uninstalled.pc.in",*mk,"lpcnet_sources.mk","lpcnet_headers.mk","COPYING","AUTHORS","LICENSE_PLEASE_READ.txt","README"}
    roots.update(x for x in t if x.startswith("cmake/") and x.endswith((".cmake",".in",".c")) and x!="cmake/RunTest.cmake")
    lp=set()
    for fn in mk:
        x=t[fn]; row={"path":fn,"size":x["size"],"git_blob_sha":x["sha"]}
        with urllib.request.urlopen(RAW+fn,timeout=45) as h:b=h.read(x["size"]+1)
        verify_bytes(row,b)
        lp.update(re.findall(r"(?:src|celt|silk|include)/[A-Za-z0-9_./-]+\.(?:c|h|s)\b",b.decode()))
    require(lp-set(t)=={"celt/arm/armopts.s"},"unexpected generated or missing input")
    lp.remove("celt/arm/armopts.s"); lp.add("celt/arm/armopts.s.in")
    extra=set()
    for p in t:
        path=pathlib.PurePosixPath(p)
        if p.startswith(("src/","celt/","silk/","include/")) and path.suffix==".h" and not any(i in {"tests","dump_modes","demo","examples"} for i in path.parts):extra.add(p)
        if p.startswith("dnn/") and p.count("/")==1 and path.suffix==".h":extra.add(p)
    rows=[]
    for p in sorted(roots|lp|extra):
        x=t[p]; path=pathlib.PurePosixPath(p)
        require(x["mode"] in ("100644","100755") and x["size"]>0,"non-regular object")
        require(not path.is_absolute() and ".." not in path.parts and str(path)==p,"unsafe path")
        require(not re.search(r"(^|/)(tests?|demos?|examples?|training|torch|dump_modes)(/|$)",p),"unreviewed path")
        require(not p.startswith("dnn/") or len(path.parts)==2 and path.suffix==".h","no DNN implementation or weights")
        require(path.suffix in {".c",".h",".s",".in",".txt",".cmake",".mk",".am"} or p in {"COPYING","AUTHORS","README","CMakeLists.txt"},"unreviewed non-text extension")
        rows.append({"path":p,"mode":x["mode"],"size":x["size"],"git_blob_sha":x["sha"]})
    require(len(rows)==LOCK["expected_path_count"] and len({x["git_blob_sha"] for x in rows})==LOCK["expected_unique_blobs"] and sum(x["size"] for x in rows)==LOCK["expected_bytes"],"not the original reviewed source scope")
    return rows
if __name__=="__main__":
    import argparse
    p=argparse.ArgumentParser();p.add_argument("output",type=pathlib.Path);a=p.parse_args()
    rows=construct();a.output.write_text(json.dumps({**LOCK,"files":rows},indent=2)+"\n");print("Reconstructed 353 exact pinned production paths (metadata only)")
