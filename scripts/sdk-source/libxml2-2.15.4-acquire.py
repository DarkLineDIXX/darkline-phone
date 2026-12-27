#!/usr/bin/env python3
"""Exact upstream LibXML2-2.15.4 production source candidate; no checkout or corpus."""
import argparse, hashlib, json, os, pathlib, re, subprocess, tempfile
BASE=pathlib.Path(__file__).resolve().parent
PLAN=BASE/"libxml2-2.15.4-reviewed-source.json"
PLAN_DIGEST="25280080e219c1272cc8af930a0b2b0d2b7bd1c5d1de0d1d9df461c829a23bb7"
PIN="96498992efa48d52b0e8b83058bd88dbdaf153c1"
REMOTE="https://github.com/GNOME/libxml2.git"
# CMake 2.15.4 explicit production list for current voice profile. Retain writer,
# reader, schemas, XPath, XML I/O, DTD/SAX/push, HTML, catalog, c14n, XInclude.
# No programs, tests, Python bindings, docs, modules, HTTP ABI stub or Schematron.
CFILES="""buf.c chvalid.c dict.c encoding.c entities.c error.c globals.c hash.c list.c parser.c parserInternals.c SAX2.c threads.c tree.c uri.c valid.c xmlIO.c xmlmemory.c xmlstring.c c14n.c catalog.c debugXML.c HTMLparser.c HTMLtree.c xmlsave.c pattern.c xmlreader.c xmlregexp.c relaxng.c xmlschemas.c xmlschemastypes.c xmlwriter.c xinclude.c xpath.c xlink.c xpointer.c""".split()
PUBLIC="""c14n.h catalog.h chvalid.h debugXML.h dict.h encoding.h entities.h globals.h hash.h HTMLparser.h HTMLtree.h list.h nanoftp.h nanohttp.h parser.h parserInternals.h pattern.h relaxng.h SAX.h SAX2.h schemasInternals.h schematron.h threads.h tree.h uri.h valid.h xinclude.h xlink.h xmlIO.h xmlautomata.h xmlerror.h xmlexports.h xmlmemory.h xmlmodule.h xmlreader.h xmlregexp.h xmlsave.h xmlschemas.h xmlschemastypes.h xmlstring.h xmlunicode.h xmlwriter.h xpath.h xpathInternals.h xpointer.h xmlversion.h.in""".split()
PRIVATE="""buf.h cata.h dict.h enc.h entities.h error.h globals.h html.h io.h lint.h memory.h parser.h regexp.h save.h string.h threads.h tree.h xinclude.h xpath.h""".split()
OTHER="""CMakeLists.txt Copyright VERSION config.h.cmake.in libxml-2.0.pc.in libxml2-config.cmake.cmake.in xml2-config.in libxml.h timsort.h codegen/charset.inc codegen/escape.inc codegen/html5ent.inc codegen/ranges.inc codegen/unicode.inc codegen/genCharset.py codegen/genEscape.py codegen/genHtml5Ent.py codegen/genRanges.py codegen/genUnicode.py codegen/ranges.def codegen/rangetab.py codegen/xmlmod.py""".split()
PATHS=set(CFILES+["include/libxml/"+x for x in PUBLIC]+["include/private/"+x for x in PRIVATE]+OTHER)
def run(cmd,**kwargs):return subprocess.run(cmd,check=True,capture_output=True,timeout=240,**kwargs).stdout
def plan_from_tree(path):
    tree=json.loads(path.read_text())
    if tree.get("truncated") or len(tree["tree"])!=3986:raise ValueError("Incomplete or unexpected pinned tree metadata")
    by={x["path"]:x for x in tree["tree"]}
    rows=[]
    for p in sorted(PATHS):
        x=by[p]
        if x["type"]!="blob" or x["mode"] not in ("100644","100755") or (x["mode"]=="100755" and not p.startswith("codegen/gen")):raise ValueError("Unexpected source mode "+p)
        rows.append({"path":p,"git_blob_sha":x["sha"],"size":x["size"],"mode":x["mode"]})
    return {"schema":"darkline-libxml2-2.15.4-source-candidate-v1","source_git_url":REMOTE,"commit":PIN,"tag":"v2.15.4","tree_entries":3986,"license":"MIT-style libxml2; retain Copyright and in-file notices","files":rows,"materialized_bytes":sum(x["size"] for x in rows),"source_package_complete":False,"public_release_approved":False,"note":"Exact regular production sources and build/notice inputs only. Runtime generated text tables and their pinned generator source retained; external generator data not fetched or executed."}
def load():
    raw=PLAN.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=PLAN_DIGEST:raise ValueError("Reviewed plan digest mismatch")
    m=json.loads(raw)
    if (m["commit"],m["source_git_url"],m["tree_entries"])!=(PIN,REMOTE,3986):raise ValueError("Wrong pinned source")
    if len(m["files"])!=len(PATHS) or {x["path"] for x in m["files"]}!=PATHS:raise ValueError("Wrong reviewed path set")
    for x in m["files"]:
        if not re.fullmatch(r"[0-9a-f]{40}",x["git_blob_sha"]) or not 0<x["size"]<1024*1024:raise ValueError("Invalid blob identity")
    return m
def checked(row,payload):
    n=len(payload)
    if n!=row["size"] or b'\0' in payload or payload.startswith(b'version https://git-lfs.github.com/spec/v1'):raise ValueError("Non-text, size or LFS "+row["path"])
    payload.decode("utf-8")
    if hashlib.sha1(f"blob {n}\0".encode()+payload).hexdigest()!=row["git_blob_sha"]:raise ValueError("Wrong Git blob")
    digest=hashlib.sha256(payload).hexdigest()
    if row.get("sha256",digest)!=digest:raise ValueError("Wrong SHA256")
    return {**row,"sha256":digest}
def verify(m,dest):
    source=dest/"source"; files=set()
    if source.is_symlink():raise ValueError("Symlink")
    for f in source.rglob("*"):
        if f.is_symlink():raise ValueError("Symlink")
        if f.is_file():files.add(f.relative_to(source).as_posix())
    if files!=PATHS:raise ValueError("Unexpected inventory")
    rows=[checked(r,(source/r["path"]).read_bytes()) for r in m["files"]]
    proof=json.loads((dest/"provenance.json").read_text())
    if proof["commit"]!=PIN or proof["files"]!=rows:raise ValueError("Wrong proof")
    return rows
def acquire(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir():raise ValueError("Fresh destination with existing parent required")
    e=dict(os.environ,GIT_TERMINAL_PROMPT="0",GIT_TRACE_PACKET="1")
    adv=subprocess.run(["git","-c","protocol.version=2","ls-remote",REMOTE,"refs/tags/v2.15.4","refs/tags/v2.15.4^{}"],env=e,check=True,capture_output=True,timeout=120)
    if not re.search(br"fetch=[^\n]*\bfilter\b",adv.stderr) or PIN.encode() not in adv.stdout:raise ValueError("Tag or filtered fetch verification failed")
    with tempfile.TemporaryDirectory(prefix=".xml215-explicit-blobs-",dir=dest.parent) as t:
        root=pathlib.Path(t); git=root/"git"; git.mkdir()
        run(["git","-C",str(git),"init","-q"]);run(["git","-C",str(git),"remote","add","origin",REMOTE])
        ids=sorted({x["git_blob_sha"] for x in m["files"]})
        for i in range(0,len(ids),50):
            run(["git","-C",str(git),"-c","protocol.version=2","fetch","--no-tags","--no-write-fetch-head","--no-recurse-submodules","--filter=blob:none","origin",*ids[i:i+50]],env=dict(os.environ,GIT_TERMINAL_PROMPT="0"))
        actual={}
        for line in run(["git","-C",str(git),"cat-file","--batch-all-objects","--batch-check=%(objecttype) %(objectname) %(objectsize)"]).decode("ascii").splitlines():
            kind,oid,n=line.split()
            if kind!="blob" or oid in actual:raise ValueError("Unapproved object type")
            actual[oid]=int(n)
        if set(actual)!=set(ids):raise ValueError("Unexpected received objects")
        stage=root/"stage";source=stage/"source";source.mkdir(parents=True)
        rows=[]
        for r in m["files"]:
            if actual[r["git_blob_sha"]]!=r["size"]:raise ValueError("Wrong size")
            data=run(["git","-C",str(git),"cat-file","blob",r["git_blob_sha"]])
            rows.append(checked(r,data));f=source/r["path"];f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(data)
        if sum(x["size"] for x in rows)!=m["materialized_bytes"]:raise ValueError("Wrong total")
        (stage/"provenance.json").write_text(json.dumps({**m,"files":rows,"all_objects_blob_and_exact_allowlist":True},indent=2)+"\n")
        verify(m,stage);stage.rename(dest)
if __name__=="__main__":
    p=argparse.ArgumentParser();g=p.add_mutually_exclusive_group();g.add_argument("--initialize-plan-from-tree",type=pathlib.Path);g.add_argument("--retrieve",type=pathlib.Path);g.add_argument("--verify-cache",type=pathlib.Path)
    a=p.parse_args()
    if a.initialize_plan_from_tree:
        if PLAN.exists():raise ValueError("Do not overwrite existing reviewed plan")
        PLAN.write_text(json.dumps(plan_from_tree(a.initialize_plan_from_tree),indent=2)+"\n")
    m=load()
    if a.retrieve:acquire(m,a.retrieve.absolute())
    if a.verify_cache:verify(m,a.verify_cache.absolute())
    print(json.dumps({"files":len(m["files"]),"bytes":m["materialized_bytes"],"source_package_complete":False,"public_release_approved":False}))
