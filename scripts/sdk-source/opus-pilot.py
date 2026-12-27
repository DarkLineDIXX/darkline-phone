#!/usr/bin/env python3
"""Acquire exactly reviewed regular Opus codec text files and smoke-build a generic host library.

Dry run is offline. Acquisition never requests any path outside the immutable explicit
manifest; no archive, Git clone, LFS, fixture, music, or other media is retrieved.
"""
import argparse
import base64
import concurrent.futures
import hashlib
import json
import os
import pathlib
import re
import subprocess
import tempfile
import urllib.parse

from jsoncpp_pilot import request

HERE = pathlib.Path(__file__).resolve().parent
COMMIT = "f86ad14bbbe9644efee876ebb73a5931b25c4627"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fopus/repository"
NOTICES = {
    "COPYING": "8338ce8d922bb4416ce3dd1e5680173332435e3f0755007ac7801ccd674fe682",
    "LICENSE_PLEASE_READ.txt": "7efb4989e0cd1b256229bdf2f09300c5d14e35db0e7476bfb87fac243498273d",
    "AUTHORS": "f9fd849e652219ce98e008303370b352d37663d0ffb27b8dc514ad93c9c7438b",
}
MAX_FILE = 1024 * 1024
MAX_TOTAL = 16 * 1024 * 1024

def require(condition, message):
    if not condition:
        raise ValueError(message)

def manifest():
    m = json.loads((HERE / "opus-reviewed.json").read_text())
    require((m["commit"], m["vendor_api"], m["tree_entries"]) == (COMMIT, API, 428), "manifest pin mismatch")
    files = {}
    for rec in m["files"]:
        p = rec["path"]
        require(p not in files and rec["mode"] == "100644", "duplicate/non-regular manifest file")
        require(re.fullmatch(r"[0-9a-f]{40}", rec["git_blob_sha"]), "invalid blob identity")
        k = rec["kind"]
        if k in ("compile", "header"):
            suffix = "c" if k == "compile" else "h"
            require(re.fullmatch(r"(?:include|src|celt|silk(?:/float)?)/[A-Za-z0-9_]+\." + suffix, p), "unapproved source path")
            require(not re.search(r"(?i)(?:test|demo|compare|fixture|regression)", p), "excluded source path")
        elif k == "notice":
            require(p in NOTICES, "unapproved notice")
        else:
            require(k == "build_control" and p in (
                "CMakeLists.txt", "Makefile.unix", "Makefile.am", "configure.ac",
                "config.h.cmake", "config.h.cmake.in", "OpusConfig.cmake.in",
                "opus.pc.in", "opus_sources.mk", "celt_sources.mk", "silk_sources.mk",
                "opus_headers.mk", "celt_headers.mk", "silk_headers.mk",
                "opus_sources.cmake", "opus_config.cmake", "opus_functions.cmake", "opus_buildtype.cmake",
            ), "unapproved build control")
        files[p] = rec
    require(len(files) <= 250 and set(NOTICES).issubset(files), "manifest bounds/notice omission")
    return m, files

def verified_bytes(rec, data):
    if not 1 <= len(data) <= MAX_FILE or b"\0" in data or data.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ValueError(f"not bounded plain source: {rec['path']}")
    data.decode("utf-8")
    blob = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
    sha256 = hashlib.sha256(data).hexdigest()
    if blob != rec["git_blob_sha"] or rec.get("sha256", sha256) != sha256 or rec.get("size", len(data)) != len(data):
        raise ValueError(f"source mismatch: {rec['path']}")
    if rec["path"] in NOTICES and sha256 != NOTICES[rec["path"]]:
        raise ValueError("notice mismatch")
    return {"path": rec["path"], "git_blob_sha": blob, "sha256": sha256, "size": len(data)}

def exact_tree(files):
    seen = {}
    page_counts = []
    for n in range(1, 6):
        entries = json.loads(request(f"{API}/tree?ref={COMMIT}&recursive=true&per_page=100&page={n}"))
        page_counts.append(len(entries))
        for e in entries:
            if e["path"] in seen:
                raise ValueError("duplicate pinned tree entry")
            seen[e["path"]] = e
    if page_counts != [100, 100, 100, 100, 28]:
        raise ValueError(f"unexpected pinned tree counts: {page_counts}")
    for path, rec in files.items():
        e = seen[path]
        if (e["type"], e["mode"], e["id"]) != ("blob", "100644", rec["git_blob_sha"]):
            raise ValueError("tree identity mismatch: " + path)

def fetch(rec):
    path = rec["path"]
    url = f"{API}/files/{urllib.parse.quote(path, safe='')}?ref={COMMIT}"
    headers = {}
    for line in request(url, head=True).decode("utf-8").splitlines():
        if ":" in line:
            k,v = line.split(":",1)
            if k.lower().startswith("x-gitlab-"):
                headers[k.lower()] = v.strip()
    for k, expected in {
        "x-gitlab-blob-id": rec["git_blob_sha"], "x-gitlab-commit-id": COMMIT,
        "x-gitlab-ref": COMMIT, "x-gitlab-file-path": path,
        "x-gitlab-encoding": "base64", "x-gitlab-execute-filemode":"false",
    }.items():
        if headers.get(k) != expected:
            raise ValueError(f"HEAD identity mismatch: {path}")
    size = int(headers["x-gitlab-size"])
    sha = headers["x-gitlab-content-sha256"]
    if not 1 <= size <= MAX_FILE or not re.fullmatch(r"[0-9a-f]{64}", sha):
        raise ValueError("invalid HEAD bounds")
    j = json.loads(request(url))
    if (j["file_path"],j["commit_id"],j["blob_id"],j["size"],j["content_sha256"],j["encoding"]) != (path,COMMIT,rec["git_blob_sha"],size,sha,"base64"):
        raise ValueError(f"GET identity mismatch: {path}")
    data = base64.b64decode(j["content"], validate=True)
    proof = verified_bytes(rec, data)
    if (proof["size"], proof["sha256"]) != (size, sha):
        raise ValueError("HEAD/GET hash mismatch")
    return data, proof

def check_path(path):
    if path.is_symlink() or any(p.is_symlink() for p in path.parents):
        raise ValueError("symlinked source cache path")
    return path

def save_provenance(dest, files, proofs):
    complete = set(proofs) == set(files)
    proof = {"schema":1,"commit":COMMIT,"vendor_api":API,"tree_entries":428,
             "files":sorted(proofs.values(),key=lambda x:x["path"]),
             "covered_file_count":len(proofs),"required_file_count":len(files),
             "materialized_bytes":sum(x["size"] for x in proofs.values()),
             "generic_host_input_complete":complete,"source_package_complete":False,
             "android_build_verified":False,"host_build_verified":False}
    target = check_path(dest / "provenance.json")
    tmp = check_path(dest / "provenance.json.part")
    with tmp.open("x") as f:
        json.dump(proof,f,indent=2); f.write("\n")
    tmp.replace(target)
    return proof

def audit_cache(dest, files):
    proofs = {}
    tree = check_path(dest / "source")
    if tree.exists():
        for f in tree.rglob("*"):
            check_path(f)
            if f.is_dir():
                continue
            p = f.relative_to(tree).as_posix()
            if p not in files or not f.is_file() or f.stat().st_size > MAX_FILE:
                raise ValueError(f"foreign or non-regular/oversized cache input: {p}")
            proofs[p] = verified_bytes(files[p], f.read_bytes())
    if sum(x["size"] for x in proofs.values()) > MAX_TOTAL:
        raise ValueError("cache bounds exceeded")
    return proofs

def retrieve(dest, files):
    check_path(dest)
    exact_tree(files)
    dest.mkdir(parents=True,exist_ok=True)
    proofs = audit_cache(dest,files)
    def persist(path, result):
        data, proof = result
        if sum(x["size"] for x in proofs.values()) + proof["size"] > MAX_TOTAL:
            raise ValueError("batch cap exceeded")
        f = check_path(dest / "source" / path)
        f.parent.mkdir(parents=True,exist_ok=True)
        with f.open("xb") as h:
            h.write(data)
        proofs[path] = proof
        save_provenance(dest, files, proofs)
        print("verified",path,proof["size"],flush=True)
    # License first, including if cache already exists.
    for path in NOTICES:
        if path not in proofs:
            persist(path, fetch(files[path]))
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        missing = [p for p in files if p not in proofs]
        for path, result in zip(missing, pool.map(fetch, (files[p] for p in missing))):
            persist(path, result)
    p = save_provenance(dest, files, proofs)
    print(json.dumps({"verified_files":p["covered_file_count"],"complete_generic_host_inputs":p["generic_host_input_complete"]}))

def retrieve_git(dest, files):
    """Accelerated exact blob transport; never request refs, commits or trees."""
    check_path(dest)
    exact_tree(files)
    dest.mkdir(parents=True,exist_ok=True)
    proofs = audit_cache(dest,files)
    for path in NOTICES:
        if path not in proofs:
            data, proof = fetch(files[path])
            target = check_path(dest / "source" / path)
            target.parent.mkdir(parents=True,exist_ok=True)
            with target.open("xb") as out:
                out.write(data)
            proofs[path] = proof
            save_provenance(dest,files,proofs)
    wanted = {rec["git_blob_sha"] for path, rec in files.items() if path not in proofs}
    if not wanted:
        save_provenance(dest,files,proofs)
        return
    url = "https://gitlab.linphone.org/BC/public/external/opus.git"
    env = os.environ.copy()
    # Do not use other local Git object stores or global remote rewrite/config rules.
    for k in tuple(env):
        if k.startswith("GIT_"):
            del env[k]
    env.update(GIT_TERMINAL_PROMPT="0",GIT_CONFIG_NOSYSTEM="1",GIT_CONFIG_GLOBAL="/dev/null")
    trace = subprocess.run(["git","-c","protocol.version=2","ls-remote",url,"HEAD"],
                           env=dict(env,GIT_TRACE_PACKET="1"),capture_output=True,text=True,
                           timeout=60,check=True).stderr
    if not re.search(r"< fetch=[^\n]*\bfilter\b", trace) or "< version 2" not in trace or "object-format=sha1" not in trace:
        raise ValueError("vendor protocol v2 SHA1 filter not advertised")
    with tempfile.TemporaryDirectory(prefix="opus-reviewed-objects-") as temp:
        subprocess.run(["git","init","--bare",temp],env=env,check=True)
        g = ["git","-C",temp]
        subprocess.run(g+["remote","add","origin",url],env=env,check=True)
        subprocess.run(g+["-c","protocol.version=2","fetch","--no-tags","--no-write-fetch-head",
                          "--no-recurse-submodules","--filter=blob:none","origin",*sorted(wanted)],
                       env=env,timeout=180,check=True)
        listing = subprocess.check_output(g+["cat-file","--batch-all-objects",
                    "--batch-check=%(objecttype) %(objectname) %(objectsize)"],env=env,text=True)
        actual = {}
        for line in listing.splitlines():
            kind, oid, size = line.split()
            if kind != "blob" or oid not in wanted or oid in actual or not 0 < int(size) <= MAX_FILE:
                raise ValueError("unexpected object in filtered transport")
            actual[oid] = int(size)
        if set(actual) != wanted or sum(actual.values())+sum(x["size"] for x in proofs.values()) > MAX_TOTAL:
            raise ValueError("incomplete or oversized object set")
        results = {}
        for path,rec in files.items():
            if path in proofs:
                continue
            blob=rec["git_blob_sha"]
            body=subprocess.check_output(g+["cat-file","blob",blob],env=env)
            proof=verified_bytes(rec,body)
            if proof["size"]!=actual[blob]:
                raise ValueError("object length mismatch")
            results[path]=(body,proof)
        for path,(body,proof) in results.items():
            target=check_path(dest/"source"/path)
            target.parent.mkdir(parents=True,exist_ok=True)
            with target.open("xb") as out:
                out.write(body)
            proofs[path]=proof
        save_provenance(dest,files,proofs)
        print("exact verified object set",len(actual),"blobs;",len(proofs),"source files")

def build(dest, build_dir, files):
    proofs = audit_cache(dest, files)
    if set(proofs) != set(files):
        raise ValueError("incomplete generic host inputs")
    src = (dest / "source").resolve()
    check_path(build_dir)
    build_dir.mkdir()
    build_dir = build_dir.resolve()
    objects = []
    for path, rec in sorted(files.items()):
        if rec["kind"] != "compile":
            continue
        obj = build_dir / (path.replace("/","_") + ".o")
        subprocess.run(["cc","-std=c99","-O2","-fPIC","-fstack-protector-strong",
                        "-DOPUS_BUILD","-DENABLE_HARDENING","-DVAR_ARRAYS",
                        '-DPACKAGE_VERSION="1.3.1-pinned-host-pilot"',"-DHAVE_LRINTF",
                        *["-I"+str(src/p) for p in ("include","silk","silk/float","celt")],
                        "-c",str(src/path),"-o",str(obj)],check=True)
        objects.append(str(obj))
    lib = build_dir / "libopus.a"
    subprocess.run(["ar","rcs",str(lib),*objects],check=True)
    smoke = build_dir / "opus-host-smoke"
    subprocess.run(["cc","-std=c99","-O2","-I"+str(src/"include"),
                    str(HERE/"opus-host-smoke.c"),str(lib),"-lm","-o",str(smoke)],check=True)
    subprocess.run([str(smoke)],check=True)
    print("host archive sha256",hashlib.sha256(lib.read_bytes()).hexdigest())

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--retrieve",type=pathlib.Path)
    p.add_argument("--retrieve-git",type=pathlib.Path)
    p.add_argument("--audit",type=pathlib.Path)
    p.add_argument("--build",nargs=2,type=pathlib.Path,metavar=("CACHE","FRESH_BUILD_DIR"))
    a = p.parse_args()
    m,files = manifest()
    if sum(x is not None for x in (a.retrieve,a.retrieve_git,a.audit,a.build)) > 1:
        p.error("use exactly one operation")
    if a.retrieve:
        retrieve(a.retrieve,files)
    elif a.retrieve_git:
        retrieve_git(a.retrieve_git,files)
    elif a.audit:
        p = audit_cache(a.audit,files)
        print(json.dumps({"verified_files":len(p),"required_files":len(files),"complete":set(p)==set(files)}))
    elif a.build:
        build(*a.build,files)
    else:
        print(json.dumps(m,indent=2))
if __name__ == "__main__":
    main()
