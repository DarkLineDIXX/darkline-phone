#!/usr/bin/env python3
"""Compare installed exact r30 distribution public notice/version text to reviewed source supplement.
No source equivalence, patent or notice-completeness approval implied.
"""
import argparse,hashlib,json,pathlib,re
P=pathlib.Path
REQUIRED=("NOTICE","NOTICE.toolchain","toolchains/llvm/prebuilt/linux-x86_64/NOTICE","source.properties")
OPTIONAL=("toolchains/llvm/prebuilt/linux-x86_64/AndroidVersion.txt","toolchains/llvm/prebuilt/linux-x86_64/clang_source_info.md","toolchains/llvm/prebuilt/linux-x86_64/manifest_16134705.xml","toolchains/llvm/prebuilt/linux-x86_64/aosp_manifest_16134705.xml")
VERSION="30.0.16248370"
def require(ok,msg):
    if not ok:raise ValueError(msg)
def data(path,root):
    require(path.is_file() and not path.is_symlink() and path.resolve().is_relative_to(root.resolve()) and path.stat().st_size<=16*1024**2,"missing/unreviewed notice file "+str(path))
    b=path.read_bytes();b.decode("utf-8");require(b"\0" not in b,"binary notice");return b
def sha(b):return hashlib.sha256(b).hexdigest()
def verify(ndk,supplement,lock,commit):
    require(re.fullmatch("[0-9a-f]{40}",commit),"invalid source revision")
    base=supplement/"ndk-license-source-metadata/toolchain/prebuilts/ndk/r30"
    require(ndk.is_dir() and base.is_dir(),"missing actual NDK or reviewed original notice texts")
    files={}
    for rel in REQUIRED+OPTIONAL:
        expected=data(base/rel,base);installed=ndk/rel
        row={"reviewed_size":len(expected),"reviewed_sha256":sha(expected)}
        if not installed.exists():
            require(rel in OPTIONAL,"required installed NDK notice/version missing: "+rel)
            row["status"]="optional_metadata_not_present_in_distribution"
        else:
            b=data(installed,ndk);require(b==expected,"actual installed NDK notice/version differs: "+rel)
            row.update(status="installed_bytes_exact_match",installed_size=len(b),installed_sha256=sha(b))
        files[rel]=row
    props=data(ndk/"source.properties",ndk).decode()
    require(re.search(r"(?m)^Pkg\.Revision\s*=\s*"+re.escape(VERSION)+r"\s*$",props),"actual installed NDK revision differs")
    require(lock.is_file() and not lock.is_symlink(),"missing exact approved source supplement lock")
    return {"schema":"darkline-installed-ndk-notice-proof-v1","source_commit":commit,"ndk_version":VERSION,
            "source_supplement_lock_sha256":sha(lock.read_bytes()),"files":files,
            "required_installed_notice_and_version_texts_exact_match":True,"source_equivalence_approved":False,"notices_complete":False,"public_release_approved":False}
def main():
    p=argparse.ArgumentParser(description=__doc__)
    for n in ("ndk","supplement","lock","output"):p.add_argument("--"+n,type=P,required=True)
    p.add_argument("--commit",required=True);a=p.parse_args()
    result=verify(a.ndk,a.supplement,a.lock,a.commit)
    with a.output.open("x") as f:json.dump(result,f,indent=2);f.write("\n")
    print("Actual installed NDK notice/version text byte matches:",sum(v["status"]=="installed_bytes_exact_match" for v in result["files"].values()),"/",len(result["files"]),"(optional absent paths explicitly recorded)")
if __name__=="__main__":main()
