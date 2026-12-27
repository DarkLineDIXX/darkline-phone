#!/usr/bin/env python3
"""Attest actual Android optional-audio outputs for one ABI; text only, not runtime/release proof."""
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

ABI_META={
    "arm64-v8a":("AArch64","ELF64","aarch64"),
    "armeabi-v7a":("ARM","ELF32","armv7"),
    "x86":("Intel 80386","ELF32","i686"),
    "x86_64":("Advanced Micro Devices X86-64","ELF64","x86_64"),
}
def elf(p,readelf,abi):
    h=run([readelf,"-h",p])
    machine,klass,_=ABI_META[abi]
    a=re.search(r"Machine:\s+([^\n]+)",h); b=re.search(r"Class:\s+([^\n]+)",h)
    require(a and a.group(1).strip()==machine and b and b.group(1).strip()==klass,f"Unexpected ELF ABI: {p}")
    return {"machine":machine,"class":klass,"sha256":sha(p),"size":p.stat().st_size}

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
    a.add_argument("--abi",choices=sorted(ABI_META),required=True)
    a.add_argument("--source-sha",required=True)
    a.add_argument("--source-run-id",required=True)
    x=a.parse_args()
    require(re.fullmatch(r"[0-9a-f]{40}",x.source_sha) and re.fullmatch(r"[1-9][0-9]*",x.source_run_id),"Invalid source chain identity")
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
        target=next((q for q in arguments if q.startswith("--target="+ABI_META[x.abi][2])),None)
        require(target is not None,f"Expected Android {x.abi} target in actual command {rel}")
        require(not any(q in {"-mavx","-mavx2","-mfma","-march=native","-mtune=native"} for q in arguments),"Nonbaseline ISA flag on ordinary audio object")
        output=row.get("output")
        if output is None:
            require("-o" in arguments,"Cannot establish actual object output")
            output=arguments[arguments.index("-o")+1]
        p=(pathlib.Path(row["directory"])/output).resolve()
        require(p.is_file() and p.is_relative_to(build),f"Missing actual compiled object {rel}")
        compiled[rel]={"target":target,**elf(p,readelf,x.abi)}
    # Verify actual x86 WebRTC compilation isolation. The precise six special
    # units must not propagate AVX2/FMA to baseline or enable dispatch.
    isa={"x86_baseline_checked":False,"specialized_objects":[],"runtime_verified":False}
    if "webrtc" in features and x.abi in ("x86","x86_64"):
        wanted_special={
            "sinc_resampler_avx2.cc","adaptive_fir_filter_avx2.cc","adaptive_fir_filter_erl_avx2.cc",
            "fft_data_avx2.cc","matched_filter_avx2.cc","vector_math_avx2.cc",
        }
        observed=set(); baseline=0
        for r in compile_commands:
            path=(pathlib.Path(r["directory"])/r["file"]).resolve()
            if not path.is_relative_to(source/"mswebrtc"):continue
            args=r.get("arguments") or shlex.split(r["command"])
            require(not any(v.startswith("-DWEBRTC_ENABLE_AVX2") for v in args),"Android AVX2 dispatch macro unexpectedly enabled")
            require(not any(v.startswith(("-march=native","-mtune=native")) for v in args),"Host ISA chosen for Android")
            special=path.name in wanted_special
            if special:
                require({"-mavx2","-mfma","-fno-lto"}<=set(args),"Specialized object lacks isolated flags")
                observed.add(path.name)
            else:
                require(not {"-mavx","-mavx2","-mfma"}&set(args),"Global AVX/FMA leaked to Android baseline")
                baseline+=1
        require(observed==wanted_special and baseline>0,"Actual x86 WebRTC specialized/baseline inventory differs")
        isa={"x86_baseline_checked":True,"specialized_objects":sorted(observed),"baseline_objects":baseline,"runtime_verified":False}
    # Check actual build-linked lib, not only requested CMake flags or compile recipes.
    libs=local_outputs(build,"libmediastreamer2.so")
    require(len(libs)==1,f"Expected unique actual linked MS2 build library: {libs}")
    lib=libs[0]
    linked={"libmediastreamer2.so":{**elf(lib,readelf,x.abi),"source_bound_symbols":defined(lib,nm,["ms_noise_suppressor_desc","rnnoise_process_frame","rnnoise_create"]),"needed":dynamic(lib,readelf)}}
    installed=local_outputs(install,"libmediastreamer2.so")
    require(len(installed)==1,"Missing installed ARM64 MediaStreamer2")
    installed_libs={"libmediastreamer2.so":{**elf(installed[0],readelf,x.abi),"needed":dynamic(installed[0],readelf)}}
    for feature,name,symbol in (("aaudio","libmsaaudio.so","libmsaaudio_init"),("webrtc","libmswebrtc.so","libmswebrtc_init")):
        if feature not in features:continue
        p=local_outputs(build,name)
        q=local_outputs(install,name)
        require(len(p)==1 and len(q)==1,f"Missing actual built/install plugin {name}")
        linked[name]={**elf(p[0],readelf,x.abi),"exported_init":defined(p[0],nm,[symbol],exported=True),"needed":dynamic(p[0],readelf)}
        installed_libs[name]={**elf(q[0],readelf,x.abi),"exported_init":defined(q[0],nm,[symbol],exported=True),"needed":dynamic(q[0],readelf)}
    report={
        "profile":x.profile,"abi":x.abi,"features":sorted(features),
        "source_cache_run_id":x.source_run_id,
        "source_cache_sha":x.source_sha,
        "isa":isa,
        "stage_provenance_sha256":sha(source/"darkline-optional-audio-provenance.json"),
        "actual_cmake_cache_flags":flags,"actual_objects":compiled,
        "actual_linked_libraries":linked,"installed_libraries":installed_libs,
        "native_compile_verified":True,
        "runtime_registration_or_audio_quality_verified":False,"all_abi_optional_profile_verified":False,
        "public_release_approved":False,
    }
    require(not x.output.exists(),"Report output must be fresh")
    x.output.write_text(json.dumps(report,indent=2)+"\n")
    print("OPTIONAL NATIVE BUILD PROOF PASS",x.abi,x.profile,json.dumps(report))
if __name__=="__main__":main()
