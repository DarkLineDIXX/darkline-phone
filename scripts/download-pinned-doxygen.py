#!/usr/bin/env python3
"""Acquire only the reviewed Doxygen 1.18.0 Linux binary archive."""
import argparse
import hashlib
import os
import pathlib
import subprocess
import tempfile
import time

# Official versioned publisher asset: same digest as doxygen.nl/download.html.
# https://github.com/doxygen/doxygen/releases/expanded_assets/Release_1_18_0
URL="https://github.com/doxygen/doxygen/releases/download/Release_1_18_0/doxygen-1.18.0.linux.bin.tar.gz"
SHA256="14fa81bdc34171edb5f1f02b1d60e74802f0439b77fa44e592565d517d72df90"
MAX_SIZE=160_000_000
ATTEMPTS=4
TRANSIENT_HTTP={408,425,429,500,502,503,504}
TRANSIENT_CURL={5,6,7,18,28,35,52,55,56}

def fetch(path):
    p=subprocess.run([
        "curl","--disable","--fail","--location","--proto","=https",
        "--proto-redir","=https","--max-redirs","4","--connect-timeout","15",
        "--max-time","180","--max-filesize",str(MAX_SIZE),
        "--silent","--show-error","--output",str(path),"--write-out","%{http_code}",URL,
    ],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=195,check=False)
    status=p.stdout.decode("ascii",errors="replace")
    return p.returncode,int(status) if len(status)==3 and status.isascii() and status.isdigit() else 0

def acquire(destination,expected=SHA256,*,transport=fetch,sleep=time.sleep):
    # Production CLI accepts no URL or digest override; other arguments allow
    # deterministic synthetic tests without accessing the network.
    dst=pathlib.Path(destination)
    if not dst.parent.is_dir() or dst.exists() or dst.is_symlink():
        raise ValueError("Fresh destination under existing toolchain directory required")
    for attempt in range(1,ATTEMPTS+1):
        fd,name=tempfile.mkstemp(prefix=".doxygen-download-",dir=dst.parent)
        os.close(fd)
        tmp=pathlib.Path(name)
        try:
            try:
                rc,status=transport(tmp)
            except subprocess.TimeoutExpired:
                rc,status=28,0
            size=tmp.stat().st_size
            if size>MAX_SIZE:
                raise ValueError("Doxygen transfer size limit exceeded")
            with tmp.open("rb") as f:
                digest=hashlib.file_digest(f,"sha256").hexdigest()
            # Never print response body, headers, redirect URL or stderr.
            print(f"Doxygen pinned transport attempt {attempt}/{ATTEMPTS}: curl={rc} HTTP={status} bytes={size} SHA256={digest}",flush=True)
            if rc==0 and status==200 and size>0 and digest==expected:
                if dst.exists() or dst.is_symlink():
                    raise FileExistsError("Destination appeared during download")
                os.replace(tmp,dst)
                return
            transient=status in TRANSIENT_HTTP or (rc in TRANSIENT_CURL and (status==0 or 200<=status<300))
            mismatch=rc==0 and status==200 and digest!=expected
            if not (transient or mismatch):
                raise ValueError("Doxygen pinned transfer rejected (nonretryable response)")
            if attempt==ATTEMPTS:
                raise ValueError("Doxygen pinned transfer exhausted; no verified archive")
        finally:
            tmp.unlink(missing_ok=True)
        sleep(2**(attempt-1))
    raise AssertionError("Unreachable")

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("destination",type=pathlib.Path)
    a=p.parse_args()
    acquire(a.destination)

if __name__=="__main__":
    main()
