#!/usr/bin/env python3
"""Attest actual ARM64 optional-audio build outputs; emit text only, not runtime or release proof."""
import argparse
import hashlib
import json
import pathlib
import re
import shlex
import subprocess

def require(ok,msg):
    if not ok:
        raise ValueError(msg)

def run(cmd):
    return subprocess.run([str(i) for i in cmd],check=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,timeout=120).stdout

def sha(p):
    h=hashlib.sha256()
    with p.open("rb") as f:
        for b in iter(lambda:f.read(1024*1024),b""):h.update(b)
    return h.hexdigest()

def elf(p,readelf):
    h=run([readelf,"-h",p])
    require(re.search(r"Class:\s+ELF64",h) and re.search(r"Machine:\s+AArch64",h),f"Not ARM64 ELF: {p}")
    return {"machine":"AArch64","class":"ELF64","sha256":sha(p),"size":p.stat().st_size}

def dynamic(p,readelf):
    deps=re.findall(r"Shared library: \[([^\]]+)\]",run([readelf,"-d",p]))
    require(not any("/" in x or x in {"libc.so.6","libpthread.so.0","libm.so.6","libstdc++.so.6","libgcc_s.so.1"} for x in deps),"Host or absolute native dependency")
    return deps

def defined(p,nm,needed,exported=False):
    args=[nm,"--defined-only","--format=posix"]
    if exported:args.append("--dynamic")
    t=run([*args,p])
    names={line.split()[0] for line in t.splitlines() if len(line.split())>=2}
    require(set(needed)<=names,f"Missing expected definitions in actual linked output {p}: {set(needed)-names}")
    return sorted(needed)

def local_outputs(root,name):
    return sorted(p for p in root.rglob(name) if p.is_file() and not p.is_symlink())

def main():
    a=argparse.ArgumentParser(description=__doc__)
    for key in ("source","build","install","ndk","output"):
        a.add_argument("--"+key,type=pathlib.Path,required=True)
    a.add_argument("--profile",choices=["rnnoise","all"],required=True)
    x=a.parse_args()
    source=x.source.resolve();build=x.build.resolve();install=x.install.resolve()
    tools=x.ndk.resolve()/"toolchains/llvm/prebuilt/linux-x86_64/bin"
    readelf=tools/"llvm-readelf"; nm=tools/"llvm-nm"
    require(readelf.is_file() and nm.is_file(),"Missing verified Android native inspectors")
    marker=json.loads((source/"darkline-optional-audio-provenance.json").read_text())
    features={"rnnoise"} if x.profile=="rnnoise" else {"rnnoise","aaudio","webrtc"}
    require(set(marker["features"])==features and not marker["public_release_approved"],"Unexpected optional stage scope")
    cache=(build/"CMakeCache.txt").read_text()
    flags={}
    for arg in marker["replace_baseline_flags"]:
        k,v=arg.removeprefix("-D").split("=")
        rex=re.compile(rf"^{re.escape(k)}:[^=]+=(.*)$",re.MULTILINE)
        m=rex.search(cache)
        require(m and m.group(1)==v,f"Actual CMake cache missing or changed: {k} requested {v}")
        flags[k]=m.group(1)
    compile_commands=json.loads((build/"compile_commands.json").read_text())
    compiled={}
    wanted=[
        "external/rnnoise/src/rnnoise_data.c",
        "external/rnnoise/src/denoise.c",
        "mediastreamer2/src/audiofilters/msnoisesuppressor.c",
    ]
    if "aaudio" in features:wanted.append("msaaudio/msaaudio.cpp")
    if "webrtc" in features:wanted.append("mswebrtc/mswebrtc.c")
    for rel in wanted:
        file=(source/rel).resolve()
        hits=[r for r in compile_commands if (pathlib.Path(r["directory"])/r["file"]).resolve()==file]
        require(len(hits)==1,f"Missing/duplicate actual compile command {rel}")
        row=hits[0];arguments=row.get("arguments") or shlex.split(row["command"])
        target=next((q for q in arguments if q.startswith("--target=aarch64")),None)
        require(target is not None,f"Expected Android ARM64 target in actual command {rel}")
        require(not any(q in {"-mavx","-mavx2","-msse4.1","-mfma"} for q in arguments),"x86 ISA flag on ARM64")
        output=row.get("output")
        if output is None:
            require("-o" in arguments,"Cannot establish actual object output")
            output=arguments[arguments.index("-o")+1]
        p=(pathlib.Path(row["directory"])/output).resolve()
        require(p.is_file() and p.is_relative_to(build),f"Missing actual compiled object {rel}")
        compiled[rel]={"target":target,**elf(p,readelf)}
    # Check actual build-linked lib, not only requested CMake flags or compile recipes.
    libs=local_outputs(build,"libmediastreamer2.so")
    require(len(libs)==1,f"Expected unique actual linked MS2 build library: {libs}")
    lib=libs[0]
    linked={"libmediastreamer2.so":{**elf(lib,readelf),"source_bound_symbols":defined(lib,nm,["ms_noise_suppressor_desc","rnnoise_process_frame","rnnoise_create"]),"needed":dynamic(lib,readelf)}}
    installed=local_outputs(install,"libmediastreamer2.so")
    require(len(installed)==1,"Missing installed ARM64 MediaStreamer2")
    installed_libs={"libmediastreamer2.so":{**elf(installed[0],readelf),"needed":dynamic(installed[0],readelf)}}
    for feature,name,symbol in (("aaudio","libmsaaudio.so","libmsaaudio_init"),("webrtc","libmswebrtc.so","libmswebrtc_init")):
        if feature not in features:continue
        p=local_outputs(build,name)
        q=local_outputs(install,name)
        require(len(p)==1 and len(q)==1,f"Missing actual built/install plugin {name}")
        linked[name]={**elf(p[0],readelf),"exported_init":defined(p[0],nm,[symbol],exported=True),"needed":dynamic(p[0],readelf)}
        installed_libs[name]={**elf(q[0],readelf),"exported_init":defined(q[0],nm,[symbol],exported=True),"needed":dynamic(q[0],readelf)}
    report={
        "profile":x.profile,"features":sorted(features),
        "source_cache_run_id":52098312412,
        "source_cache_sha":"f6cb7e60f996edd48addbcd0aa3f4e9b6ea99659",
        "stage_provenance_sha256":sha(source/"darkline-optional-audio-provenance.json"),
        "actual_cmake_cache_flags":flags,"actual_objects":compiled,
        "actual_linked_libraries":linked,"installed_libraries":installed_libs,
        "arm64_native_compile_verified":True,
        "runtime_registration_or_audio_quality_verified":False,"all_abi_optional_profile_verified":False,
        "public_release_approved":False,
    }
    require(not x.output.exists(),"Report output must be fresh")
    x.output.write_text(json.dumps(report,indent=2)+"\n")
    print("OPTIONAL ARM64 NATIVE BUILD PROOF PASS",x.profile,json.dumps(report))
if __name__=="__main__":main()
