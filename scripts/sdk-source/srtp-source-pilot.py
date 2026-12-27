#!/usr/bin/env python3
"""Acquire only reviewed production SRTP source for internal-crypto host build.
Includes exactly four production cryptographic self-test C/H files; no archives, external test
fixtures, media, LFS, or executable upstream scripts.
"""
import argparse
import base64
import concurrent.futures
import hashlib
import json
import pathlib
import re
import subprocess
import time
import urllib.parse

PLAN = pathlib.Path(__file__).with_name("srtp-source-plan.json")
COMMIT = "930ec54bf0c5b63b7e319d8551028af897127f8c"
API = "https://gitlab.linphone.org/api/v4/projects/BC%2Fpublic%2Fexternal%2Fsrtp/repository"
MAX_FILE = 512 * 1024
MAX_TOTAL = 4 * 1024 * 1024
ALLOWED = tuple("""
LICENSE
CMakeLists.txt
config_in_cmake.h
Config.cmake.in
cmake/ConfigSafeGuards.cmake
cmake/Warnings.cmake
crypto/include/alloc.h
crypto/include/datatypes.h
crypto/include/err.h
crypto/include/integers.h
crypto/include/rdb.h
crypto/include/rdbx.h
crypto/include/crypto_types.h
crypto/replay/rdb.c
crypto/replay/rdbx.c
crypto/math/datatypes.c
crypto/kernel/alloc.c
crypto/kernel/err.c
include/srtp.h
srtp/srtp.c
crypto/cipher/cipher.c
crypto/cipher/null_cipher.c
crypto/cipher/aes.c
crypto/cipher/aes_icm.c
crypto/cipher/cipher_test_cases.c
crypto/cipher/cipher_test_cases.h
crypto/hash/auth.c
crypto/hash/null_auth.c
crypto/hash/hmac.c
crypto/hash/sha1.c
crypto/hash/auth_test_cases.c
crypto/hash/auth_test_cases.h
crypto/kernel/crypto_kernel.c
crypto/kernel/key.c
crypto/include/aes.h
crypto/include/aes_icm.h
crypto/include/aes_gcm.h
crypto/include/aes_icm_ext.h
crypto/include/auth.h
crypto/include/cipher.h
crypto/include/cipher_priv.h
crypto/include/cipher_types.h
crypto/include/crypto_kernel.h
crypto/include/hmac.h
crypto/include/key.h
crypto/include/null_auth.h
crypto/include/null_cipher.h
crypto/include/sha1.h
include/srtp_priv.h
include/stream_list_priv.h
""".split())

def request(url, head=False):
    for attempt in range(3):
        cmd = ["curl", "-sS", "--proto", "=https", "--max-time", "45", "--max-filesize",
               str(2 * MAX_FILE), "-w", "\n%{http_code}"]
        if head:
            cmd.append("-I")
        r = subprocess.run(cmd + [url], capture_output=True)
        body, _, code = r.stdout.rpartition(b"\n")
        if r.returncode == 0 and code == b"200":
            return body
        if code not in (b"429", b"502", b"503", b"504") and r.returncode != 28:
            raise RuntimeError(f"HTTP {code!r}, curl={r.returncode}")
        if attempt < 2:
            time.sleep(3 * (attempt + 1))
    raise RuntimeError("vendor rate limit/timeout")

def tree(scope):
    query = "recursive=false" if scope == "root" else f"path={scope}&recursive=true"
    entries = json.loads(request(f"{API}/tree?ref={COMMIT}&{query}&per_page=100&page=1"))
    if not isinstance(entries, list) or len(entries) >= 100:
        raise RuntimeError(f"scope unverified: {scope}")
    return entries

def acquire(entry):
    path, blob = entry["path"], entry["git_blob_sha"]
    url = f"{API}/files/{urllib.parse.quote(path,safe='')}?ref={COMMIT}"
    headers = {}
    for line in request(url, head=True).decode("utf-8").splitlines():
        if line.lower().startswith("x-gitlab-") and ":" in line:
            k,v = line.split(":",1)
            headers[k.lower()] = v.strip()
    expected = {"x-gitlab-file-path":path,"x-gitlab-ref":COMMIT,"x-gitlab-commit-id":COMMIT,
                "x-gitlab-blob-id":blob,"x-gitlab-encoding":"base64","x-gitlab-execute-filemode":"false"}
    if any(headers.get(k) != v for k,v in expected.items()):
        raise RuntimeError(f"HEAD identity mismatch: {path}")
    size, digest = int(headers["x-gitlab-size"]),headers["x-gitlab-content-sha256"]
    if not 0 < size <= MAX_FILE or not re.fullmatch(r"[0-9a-f]{64}",digest):
        raise RuntimeError(f"HEAD size/hash invalid: {path}")
    data = json.loads(request(url))
    if (data["file_path"],data["commit_id"],data["blob_id"],data["size"],data["content_sha256"],data["encoding"]) != (path,COMMIT,blob,size,digest,"base64"):
        raise RuntimeError(f"GET identity mismatch: {path}")
    content = base64.b64decode(data["content"],validate=True)
    git_hash = hashlib.sha1(b"blob "+str(len(content)).encode()+b"\0"+content).hexdigest()
    if (len(content),hashlib.sha256(content).hexdigest(),git_hash) != (size,digest,blob):
        raise RuntimeError(f"digest mismatch: {path}")
    if b"\0" in content or content.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise RuntimeError(f"invalid source text: {path}")
    content.decode("utf-8")
    return path,content,{"path":path,"git_blob_sha":blob,"sha256":digest,"size":size}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--retrieve",type=pathlib.Path,help="fresh output directory")
    args = p.parse_args()
    plan = json.loads(PLAN.read_text())
    reviewed = plan["reviewed_internal_crypto_files"]
    if plan["commit"] != COMMIT or plan["vendor_api"] != API or tuple(e["path"] for e in reviewed)!=ALLOWED:
        raise RuntimeError("reviewed allowlist identity mismatch")
    if not args.retrieve:
        print(json.dumps({"commit":COMMIT,"reviewed":reviewed,"mandatory_production_self_tests":plan["production_crypto_self_test_sources"],"retrieved":False},indent=2))
        return
    dest = args.retrieve
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir() or dest.parent.is_symlink():
        raise RuntimeError("fresh output directory and existing real parent required")
    index={}
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        for entries in pool.map(tree,("root","cmake","crypto","include","srtp")):
            for entry in entries:
                if entry["path"] in index:
                    raise RuntimeError("duplicated tree path")
                index[entry["path"]]=entry
    for e in reviewed:
        actual=index[e["path"]]
        if (actual["type"],actual["mode"],actual["id"]) != ("blob","100644",e["git_blob_sha"]):
            raise RuntimeError("reviewed tree identity mismatch")
    results = [acquire(reviewed[0])]
    if results[0][2]["sha256"] != plan["license_sha256"]:
        raise RuntimeError("license changed")
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        for item in pool.map(acquire,reviewed[1:]):
            results.append(item)
            print("verified",item[0],item[2]["size"],flush=True)
    total=sum(item[2]["size"] for item in results)
    if total>MAX_TOTAL:
        raise RuntimeError("source cap exceeded")
    if results[1][2]["sha256"] != plan["cmake_sha256"]:
        raise RuntimeError("CMake control changed")
    dest.mkdir()
    for path,data,proof in results:
        f=dest/"source"/path
        f.parent.mkdir(parents=True,exist_ok=True)
        with f.open("xb") as out:
            out.write(data)
    proof={"schema":1,"commit":COMMIT,"vendor_url":plan["vendor_url"],"vendor_api":API,"license":plan["license"],"files":[i[2] for i in sorted(results)],
           "materialized_bytes":total,"backend":"internal","host_build_verified":False,"source_package_complete":False,"android_build_verified":False}
    (dest/"provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
    print("Materialized",len(results),"files",total,"bytes")
if __name__ == "__main__":
    main()
