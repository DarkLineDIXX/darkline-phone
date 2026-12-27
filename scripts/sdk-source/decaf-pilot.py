#!/usr/bin/env python3
"""Fetch only reviewed Decaf files from Linphone's pinned GitLab fork.
Default dry run prints reviewed paths. --retrieve requires a fresh output directory.
A host hash primitive build is a pilot only, never Android or full SDK provenance.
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

COMMIT = "e5cc6240690d3ffdfcbdb1e4e851954b789cd5d9"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fdecaf/repository"
MANIFEST = json.loads(pathlib.Path(__file__).with_name("decaf-pilot-manifest.json").read_text())
# Exact regular file allowlist. Other tree entries are metadata only, never fetched by this pilot.
FILES = MANIFEST["reviewed_allowlist"]
LICENSE_SHA256 = MANIFEST["license"]["sha256"]
assert MANIFEST["commit"] == COMMIT
assert not any(p.startswith(("test/", "_aux/", "python/")) for p in FILES)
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
    if len(seen) != 145 or any(e["mode"]=="160000" for e in seen.values()):
        raise RuntimeError("unexpected source tree")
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
    license_entry=acquire("LICENSE.txt")
    if license_entry[2]["sha256"] != LICENSE_SHA256 or b"MIT License" not in license_entry[1]:
        raise RuntimeError("license text mismatch")
    # Bound reviewed body size before creating output; no partially complete artifact.
    results=[license_entry]
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        for result in pool.map(acquire,[x for x in FILES if x != "LICENSE.txt"]):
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
    proof={"schema":1,"commit":COMMIT,"vendor_api":API,"license":"Native MIT with marked public-domain/CC0 sections; excluded Python bindings BSD","license_sha256":LICENSE_SHA256,"tree_entries":tree_count,"files":[x[2] for x in sorted(results)],"materialized_bytes":total,"source_package_complete":False,"android_build_verified":False}
    (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    print(json.dumps({"verified_files":len(results),"bytes":total,"output":str(dest)},indent=2))

if __name__=="__main__":
    main()
