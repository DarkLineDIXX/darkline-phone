#!/usr/bin/env python3
"""Fetch only reviewed JsonCpp files from Linphone's pinned GitLab fork.
Default dry run prints reviewed paths. --retrieve requires a fresh output directory.
A host object/library build is a pilot only, never Android or full SDK provenance.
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
import sys
import time
import urllib.parse

COMMIT = "dadce78005ba1147c3f840167123d66e76e9707f"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fjsoncpp/repository"
# Exact regular file paths and blob IDs from vendor tree at COMMIT (100/100/73 entries).
# Only code, CMake configuration, version data, and applicable notices; no test data.
FILES = dict(line.split() for line in """
LICENSE c41a1d1c77489b0f4a72e6443e530bf34751f1f3
AUTHORS e1fa0fc3ad0b337ea6e5d776d19f04643821c26c
CMakeLists.txt 8c47a5b933fa575e3a0797bd63899c2ddc7e0a73
cmake/JoinPaths.cmake 2b376b73330169d3142b58ab7ceb6df3b8da2042
include/CMakeLists.txt dc40d95e83272418e3772546e272c2b66713ed82
include/PreventInBuildInstalls.cmake accfea64c12f51e8f147de496cbb8f91d1b72b42
include/PreventInSourceBuilds.cmake 7ddda546a76c403220fa6c9975fa6007480a9034
include/json/allocator.h 75406428f54bda5d98550dfbcb73b9136eb78e0d
include/json/assertions.h 666fa7f542ccef943baa133f3bbf9e8b19845104
include/json/config.h 6359273a2228f822b1e9634a9221cc82f18bd491
include/json/forwards.h affe33a7f9ec662ede90eef7dd200da89aa7dede
include/json/json.h 5c776a1609e6111bd156195956837cc762410ee2
include/json/json_features.h e4a61d6f186bca1a8fe18b20844fd30e75a3516d
include/json/reader.h 46975d86fe8a7fe28076d2fcc5deb06df6c1bf87
include/json/value.h 15c517e1204bdbbeebc539b8d1e76b7b774dd69b
include/json/version.h e931d0383e3776af0f80713772912a94e247535f
include/json/writer.h 7d8cf4d63bc648fb26df76445030fe7a9fe14f6e
jsoncpp-namespaced-targets.cmake ac1504e00cc7575ad800452e72df0ff59e5416b3
jsoncppConfig.cmake.in 76570bc3059451d26b906ddb5af8e02a3c094d4b
pkg-config/jsoncpp.pc.in 2a2221069308e653a8e51626a976282fedc08da7
src/CMakeLists.txt 0f82a74633121e40eb403103bc18ddb31c7bd5c8
src/lib_json/CMakeLists.txt 0868b220c449f985e3bf3512d36dd3f082494702
src/lib_json/json_reader.cpp 1ac5e81ab771f9b5ad97c20d4582ae0b645b6c80
src/lib_json/json_tool.h b952c19167af92ddd6f6d12eec73657094850de1
src/lib_json/json_value.cpp aa2b744ca83da5fba782e5cb42f1c2e27baf7d09
src/lib_json/json_valueiterator.inl d6128b8edf091d57ca6e86af77069ddb9f098bc9
src/lib_json/json_writer.cpp 0dd160e452e24557084b526944d9878962fbe506
version.in bfc03f7dd72966d27d9617202978b8924b591c0a
""".strip().splitlines())
LICENSE_SHA256 = "cec0db5f6d7ed6b3a72647bd50aed02e13c3377fd44382b96dc2915534c042ad"
MAX_FILE = 1024 * 1024
MAX_TOTAL = 4 * 1024 * 1024

def request(url, head=False):
    # Fixed origin; no redirect following; cap response and do not persist network bytes.
    for i in range(3):
        args = ["curl", "-sS", "--proto", "=https", "--max-time", "40",
                "--max-filesize", str(MAX_FILE*2), "-w", "\n%{http_code}"]
        if head:
            args += ["-I"]
        r = subprocess.run(args + [url], capture_output=True)
        body, _, code = r.stdout.rpartition(b"\n")
        if r.returncode == 0 and code == b"200":
            return body
        if code != b"429" and r.returncode != 28:
            raise RuntimeError(f"request failed {code!r}, curl={r.returncode}, {url}")
        if i != 2:
            time.sleep(5 * (i+1))
    raise RuntimeError(f"rate limit/timeout at {url}")

def assert_tree():
    seen = {}
    for n in range(1, 5):
        entries = json.loads(request(f"{API}/tree?ref={COMMIT}&recursive=true&per_page=100&page={n}"))
        for e in entries:
            if e["path"] in seen:
                raise RuntimeError("duplicate tree entry")
            seen[e["path"]] = e
        if len(entries) < 100:
            break
    else:
        raise RuntimeError("tree not fully enumerated")
    for p, h in FILES.items():
        e = seen[p]
        if (e["type"], e["mode"], e["id"]) != ("blob", "100644", h):
            raise RuntimeError(f"unreviewed mode or ID {p}")
    return len(seen)

def metadata(path):
    url=f"{API}/files/{urllib.parse.quote(path,safe='')}?ref={COMMIT}"
    headers = {}
    for line in request(url,head=True).decode("utf-8").splitlines():
        if ":" in line:
            k,v=line.split(":",1)
            if k.lower().startswith("x-gitlab-"):
                headers[k.lower()] = v.strip()
    expected = {"x-gitlab-blob-id": FILES[path], "x-gitlab-commit-id": COMMIT,
                "x-gitlab-ref": COMMIT, "x-gitlab-file-path": path,
                "x-gitlab-encoding":"base64", "x-gitlab-execute-filemode":"false"}
    if any(headers.get(k) != v for k,v in expected.items()):
        raise RuntimeError(f"HEAD identity mismatch {path}")
    size=int(headers["x-gitlab-size"])
    digest=headers["x-gitlab-content-sha256"]
    if size < 1 or size > MAX_FILE or not re.fullmatch(r"[0-9a-f]{64}",digest):
        raise RuntimeError(f"HEAD bounds/sha mismatch {path}")
    return url,size,digest

def acquire(path):
    url,size,digest=metadata(path)
    data=json.loads(request(url))
    if (data["file_path"],data["commit_id"],data["blob_id"],data["size"],data["content_sha256"],data["encoding"]) != (path,COMMIT,FILES[path],size,digest,"base64"):
        raise RuntimeError(f"GET identity mismatch {path}")
    b=base64.b64decode(data["content"],validate=True)
    blob=hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()
    if (len(b),hashlib.sha256(b).hexdigest(),blob)!=(size,digest,FILES[path]):
        raise RuntimeError(f"content hash mismatch {path}")
    if b"\0" in b or b.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise RuntimeError(f"not regular plain source {path}")
    b.decode("utf-8")
    return path,b,{"path":path,"git_blob_sha":blob,"sha256":digest,"size":size}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--retrieve",type=pathlib.Path,help="new output directory for reviewed source batch")
    a=p.parse_args()
    if a.retrieve is None:
        print(json.dumps({"commit":COMMIT,"reviewed_files":FILES,"retrieved":False},indent=2))
        return
    dest=a.retrieve
    if dest.exists() or dest.is_symlink():
        raise RuntimeError("fresh destination required")
    tree_count=assert_tree()
    license_entry=acquire("LICENSE")
    if license_entry[2]["sha256"] != LICENSE_SHA256 or b"MIT License" not in license_entry[1]:
        raise RuntimeError("license text mismatch")
    # Bound reviewed body size before creating output; no partially complete artifact.
    results=[license_entry]
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        for result in pool.map(acquire,[x for x in FILES if x != "LICENSE"]):
            results.append(result)
            print("verified",result[0],result[2]["size"],flush=True)
    total=sum(x[2]["size"] for x in results)
    if total > MAX_TOTAL:
        raise RuntimeError("source cap exceeded")
    dest.mkdir()
    for name,data,_ in results:
        f=dest/"source"/name
        f.parent.mkdir(parents=True,exist_ok=True)
        with f.open("xb") as h:
            h.write(data)
    proof={"schema":1,"commit":COMMIT,"vendor_api":API,"license":"MIT (dual public-domain option where recognized)","license_sha256":LICENSE_SHA256,"tree_entries":tree_count,"files":[x[2] for x in sorted(results)],"materialized_bytes":total,"source_package_complete":False,"android_build_verified":False}
    (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    print(json.dumps({"verified_files":len(results),"bytes":total,"output":str(dest)},indent=2))

if __name__=="__main__":
    main()
