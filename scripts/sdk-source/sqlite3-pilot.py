#!/usr/bin/env python3
"""Materialize only exact SQLite production source text at the SDK vendor gitlink.

Default reports reviewed metadata only. --retrieve requires a fresh directory.
Shell CLI and Windows .def are enumerated but not downloaded. No archive, binary,
test fixture, network build script, or git clone is acquired.
"""
import argparse
import base64
import hashlib
import json
import pathlib
import re
import subprocess
import os
import tempfile
import time
import urllib.parse

COMMIT = "ceb88c26e1bde0ab02b09d09cbb481d9baeeefc4"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fsqlite3/repository"
GIT_URL = "https://gitlab.linphone.org/BC/public/external/sqlite3.git"
# Exact tree identities and corresponding GitLab File HEAD content identities.
# name -> (Git blob SHA-1, exact byte count, SHA-256, materialize)
TREE = {
    "CMakeLists.txt": ("7a20add2e1947f6ef89d2049d24f854c6a2d4f5a", 2637, "696243f072f2ddb7e6601792c1d9eb28c1692f8f8ce6c0f4885dd001b1ce8839", True),
    "sqlite3.c": ("eaa24a131073ed708f03da967f4cbb3686e10168", 9089040, "c01235302fe80da901fb70c7622c39147e29d9f29b7f6eb746b23517f320c90d", True),
    "sqlite3.h": ("57df8dcf2027a7cd058befe10c9a69b368142cb1", 644069, "d088aa96aa70db50f02acc5c86eca61a5d17556e4c363b9c06079239bf7f87b1", True),
    "sqlite3ext.h": ("ae0949baf75ae83bb4406ccef85f8d05d2542c07", 38149, "b184dd1586d935133d37ad76fa353faf0a1021ff2fdedeedcc3498fff74bbb94", True),
    "shell.c": ("7d46e4acac57a668501067e8e6b0961034fd9964", 957898, "8bf29000bbbe93a4cff05c07eb210536f7607b9dc8d007ef08b8c4b12368df01", False),
    "sqlite3.def": ("5caff5ddf95fcf4a60d5a8e88010907369ebf88c", 454, "965be38de2ad6f10d2afa16e6ba7dd0f9fa1f889cfbe9846547c158d77c7507b", False),
}
MAX_SOURCE_TOTAL = 10_000_000

def request(url, max_size, head=False):
    # Fixed HTTPS origin and explicit paths; redirects are not followed.
    if not url.startswith(API + "/"):
        raise RuntimeError("unreviewed origin")
    for attempt in range(3):
        args = ["curl", "-sS", "--proto", "=https", "--max-time", "180",
                "--max-filesize", str(max_size), "-w", "\n%{http_code}"]
        if head:
            args.append("-I")
        result = subprocess.run(args + [url], capture_output=True)
        body, _, code = result.stdout.rpartition(b"\n")
        if result.returncode == 0 and code == b"200" and len(body) <= max_size:
            return body
        if code not in (b"429", b"503") and result.returncode != 28:
            raise RuntimeError(f"request failed: curl={result.returncode}; status={code!r}; {url}")
        if attempt < 2:
            time.sleep(5 * (attempt + 1))
    raise RuntimeError(f"rate limit or transmission timeout: {url}")

def verify_tree():
    entries = json.loads(request(f"{API}/tree?ref={COMMIT}&recursive=true&per_page=100&page=1", 64_000))
    if len(entries) != len(TREE) or {e["path"] for e in entries} != set(TREE):
        raise RuntimeError("vendor tree changed or was incompletely enumerated")
    for e in entries:
        if (e["type"], e["mode"], e["id"]) != ("blob", "100644", TREE[e["path"]][0]):
            raise RuntimeError(f"tree mode or blob mismatch: {e['path']}")

def acquire(path):
    blob, size, sha256, selected = TREE[path]
    if not selected or size <= 0 or size > MAX_SOURCE_TOTAL:
        raise RuntimeError("unapproved file")
    url = f"{API}/files/{urllib.parse.quote(path, safe='')}?ref={COMMIT}"
    encoded_cap = ((size + 2) // 3) * 4 + 160_000
    # curl --max-filesize compares a HEAD response's advertised underlying
    # GET Content-Length, so budget that exact encoded source size but still
    # reject any actual oversized header response separately.
    header_bytes = request(url, max(64_000, encoded_cap), head=True)
    if len(header_bytes) > 64_000:
        raise RuntimeError("oversized metadata response")
    headers = {}
    for line in header_bytes.decode("utf-8").splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            if k.lower().startswith("x-gitlab-"):
                headers[k.lower()] = v.strip()
    required = {
        "x-gitlab-file-path": path, "x-gitlab-commit-id": COMMIT,
        "x-gitlab-ref": COMMIT, "x-gitlab-blob-id": blob,
        "x-gitlab-size": str(size), "x-gitlab-content-sha256": sha256,
        "x-gitlab-encoding": "base64", "x-gitlab-execute-filemode": "false",
    }
    if any(headers.get(k) != v for k, v in required.items()):
        raise RuntimeError(f"HEAD identity mismatch: {path}")
    data = json.loads(request(url, encoded_cap))
    observed = (data["file_path"], data["commit_id"], data["blob_id"], data["size"],
                data["content_sha256"], data["encoding"])
    if observed != (path, COMMIT, blob, size, sha256, "base64"):
        raise RuntimeError(f"GET metadata mismatch: {path}")
    contents = base64.b64decode(data["content"], validate=True)
    return verify_contents(path, contents)

def verify_contents(path, contents):
    blob, size, sha256, selected = TREE[path]
    if not selected:
        raise RuntimeError("unreviewed body")
    git_hash = hashlib.sha1(b"blob " + str(len(contents)).encode() + b"\0" + contents).hexdigest()
    if (len(contents), hashlib.sha256(contents).hexdigest(), git_hash) != (size, sha256, blob):
        raise RuntimeError(f"byte identity mismatch: {path}")
    if b"\0" in contents or contents.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise RuntimeError(f"not regular text source: {path}")
    contents.decode("utf-8")
    return contents

def acquire_git_blobs(selected):
    # Explicit reviewed blob identities only, no commit/tree fetch, no checkout,
    # no clone, no archive. Verify protocol filter support, then inspect returned
    # object set before materializing any exact text bytes.
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0")
    with tempfile.TemporaryDirectory(prefix="sqlite3-reviewed-blobs-") as directory:
        def git(args, **kwargs):
            return subprocess.run(["git", "-C", directory, "-c", "protocol.version=2",
                                   "-c", "gc.auto=0", *args],
                                  capture_output=True, check=True, timeout=180, env=kwargs.pop("env", env), **kwargs)
        git(["init", "--quiet"])
        git(["remote", "add", "origin", GIT_URL])
        advert = git(["ls-remote", "origin"], env=dict(env, GIT_TRACE_PACKET="1"))
        # Protocol v2 capability output is distinct from ref/path content.
        if not re.search(rb"fetch=[^\r\n]*\bfilter\b", advert.stderr):
            raise RuntimeError("remote did not advertise filtered protocol-v2 fetch")
        wanted = [TREE[n][0] for n in selected]
        git(["-c", "fetch.fsckObjects=true", "fetch", "--no-tags", "--no-write-fetch-head",
             "--no-recurse-submodules", "--filter=blob:none", "origin", *wanted])
        listed = git(["cat-file", "--batch-all-objects",
                      "--batch-check=%(objecttype) %(objectname) %(objectsize)"]).stdout.decode().splitlines()
        expected = {f"blob {TREE[n][0]} {TREE[n][1]}" for n in selected}
        if len(listed) != len(expected) or set(listed) != expected:
            raise RuntimeError("filtered fetch returned unexpected objects")
        files = {}
        for name in selected:
            files[name] = verify_contents(name, git(["cat-file", "blob", TREE[name][0]]).stdout)
            print("verified exact Git blob", name, len(files[name]), flush=True)
        return files

def check_notices(files):
    # Vendor CMake is GPL-2.0-or-later, NOT public domain. SQLite C/H retain
    # upstream public-domain dedication in their own original source headers.
    cmake = files["CMakeLists.txt"]
    if not all(s in cmake for s in [b"Belledonne Communications", b"GNU General Public License",
                                    b"either version 2", b"any later version"]):
        raise RuntimeError("vendor build-control notice not found")
    for name in ["sqlite3.c", "sqlite3.h", "sqlite3ext.h"]:
        if b"disclaims copyright" not in files[name][:32_000]:
            raise RuntimeError(f"upstream public-domain dedication not found: {name}")
    version = re.search(rb'^#define SQLITE_VERSION\s+"([^"]+)"', files["sqlite3.h"], re.M)
    sourceid = re.search(rb'^#define SQLITE_SOURCE_ID\s+"([^"]+)"', files["sqlite3.h"], re.M)
    if not version or not sourceid:
        raise RuntimeError("SQLite identity macros missing")
    return version.group(1).decode(), sourceid.group(1).decode()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--retrieve", type=pathlib.Path)
    p.add_argument("--transport", choices=("file-api", "git-blob"), default="file-api")
    a = p.parse_args()
    selected = [name for name, record in TREE.items() if record[3]]
    if a.retrieve is None:
        print(json.dumps({"commit": COMMIT, "tree": TREE, "selected": selected, "retrieved": False}, indent=2))
        return
    dest = a.retrieve
    if dest.exists() or dest.is_symlink():
        raise RuntimeError("fresh output directory required")
    if sum(TREE[name][1] for name in selected) > MAX_SOURCE_TOTAL:
        raise RuntimeError("source-size cap exceeds policy")
    verify_tree()
    if a.transport == "git-blob":
        files = acquire_git_blobs(selected)
    else:
        files = {}
        for name in selected:
            files[name] = acquire(name)
            print("verified", name, len(files[name]), flush=True)
    version, sourceid = check_notices(files)
    dest.mkdir()
    source = dest / "source"
    source.mkdir()
    for name, body in files.items():
        with (source / name).open("xb") as f:
            f.write(body)
    provenance = {
        "schema": 1, "commit": COMMIT, "vendor_api": API, "tree_entries": len(TREE),
        "sqlite_version": version, "sqlite_source_id": sourceid, "transport": a.transport,
        "notice": {"CMakeLists.txt": "GPL-2.0-or-later; retain vendor copyright and full applicable GPL notice",
                   "sqlite3.c/.h/sqlite3ext.h": "SQLite upstream public-domain dedication; retain original comments"},
        "files": [{"path": n, "git_blob_sha": TREE[n][0], "sha256": TREE[n][2], "size": TREE[n][1]} for n in selected],
        "excluded": [{"path": n, "git_blob_sha": TREE[n][0], "sha256_metadata": TREE[n][2], "size_metadata": TREE[n][1],
                      "reason": "not required by selected library target; body not fetched"} for n in TREE if n not in selected],
        "materialized_bytes": sum(map(len, files.values())), "source_package_complete": False, "android_build_verified": False,
    }
    (dest / "provenance.json").write_text(json.dumps(provenance, indent=2) + "\n")
    print(json.dumps({"version": version, "source_id": sourceid, "verified_files": len(selected),
                      "bytes": provenance["materialized_bytes"], "output": str(dest)}))

if __name__ == "__main__":
    main()
