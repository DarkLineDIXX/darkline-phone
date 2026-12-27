#!/usr/bin/env python3
"""Offline optional SIP audio source overlay; no acquisition, model archive, build or release."""
import argparse, codecs, hashlib, json, pathlib, shutil, subprocess, tempfile

ROOT=pathlib.Path(__file__).resolve().parent
SDK="40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
RNN="d107462bff3bcda43d8115487959d1e66da905dc"
MODEL_PIN="0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37"
NOTICE_PIN="ca932cbe20e11eca8f29b48ba4e4967a9c4d556a"
WEBRTC_CMAKE_SHA="af05c38a62ee0cb55862bf0383af8457d62bdd02e6468e1b1332bcf13b722a93"
COMPONENTS={
 "aaudio":[("msaaudio","msaudio-aaudio-provenance.json","msaaudio",SDK,6)],
 "webrtc":[("mswebrtc","msaudio-webrtc-provenance.json","mswebrtc",SDK,570)],
 "rnnoise":[("rnnoise","rnnoise-source-provenance.json","external/rnnoise",RNN,42),
            ("ms2-rnnoise-extension","ms2-rnnoise-extension-provenance.json","mediastreamer2",SDK,2)],
}
EXTRA_NAMES={"src/rnnoise_data.c","src/rnnoise_data.h"}
NOTICE_NAMES={"LICENSE","AUTHORS","PATENTS"}
BAD={".pth",".pt",".bin",".wav",".mp3",".ogg",".flac",".m4a",".aac",".mp4",".mkv",".webm",".zip",".gz",".xz",".7z",".jar",".apk",".aar",".so",".a",".o",".png",".jpg",".jpeg",".gif",".webp"}
def require(test,msg):
    if not test: raise ValueError(msg)
def load(p):
    require(p.is_file() and not p.is_symlink(),f"Missing regular JSON {p}")
    return json.loads(p.read_text())
def safe(path):
    p=pathlib.PurePosixPath(path)
    require(not p.is_absolute() and ".." not in p.parts and str(p)==path and path not in ("",".") and p.suffix.lower() not in BAD,"Unsafe path "+path)
    return p
def nosymlink(root,relative):
    require(root.is_dir() and not root.is_symlink(),f"Unsafe root {root}")
    p=root
    for x in safe(relative).parts:
        p=p/x
        require(not p.is_symlink(),f"Symlink forbidden {p}")
    return p
def inventory(root):
    require(root.is_dir() and not root.is_symlink(),f"Missing regular directory {root}")
    found=set()
    for p in root.rglob("*"):
        require(not p.is_symlink(),f"Unexpected symlink {p}")
        if p.is_file(): found.add(p.relative_to(root).as_posix())
    return found
def digest(path,size,oid=None):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size==size,f"Wrong size or non-file {path}")
    sha=hashlib.sha256(); git=hashlib.sha1(f"blob {size}\0".encode());decoder=codecs.getincrementaldecoder("utf-8")(errors="strict")
    count=0
    with path.open("rb") as f:
        while chunk:=f.read(1024*1024):
            require(b"\0" not in chunk and not (count==0 and chunk.startswith(b"version https://git-lfs.github.com/spec/v1")),f"Non-text or LFS {path}")
            decoder.decode(chunk,final=False);count+=len(chunk);sha.update(chunk);git.update(chunk)
    decoder.decode(b"",final=True)
    require(count==size and (oid is None or git.hexdigest()==oid),f"Wrong exact blob {path}")
    return sha.hexdigest()
def row_path(row,prefix):
    p=row["path"]
    if p.startswith(prefix+"/"): p=p[len(prefix)+1:]
    return str(safe(p))
def exact_rows(rows,prefix):
    result={}
    for x in rows:
        p=row_path(x,prefix)
        h=x.get("git_blob_sha") or x.get("blob")
        require(isinstance(h,str) and len(h)==40 and len(x["sha256"])==64 and 0<x["size"]<=16*1024*1024,"Invalid source proof")
        require(p not in result,"Duplicate path "+p)
        result[p]={"git_blob_sha":h,"sha256":x["sha256"],"size":x["size"]}
    return result
def add(plan,source,target,record):
    target=str(safe(target));require(target not in plan,"Duplicate target "+target)
    plan[target]=(source,record)
def component(cache,plan,spec):
    n,proof,prefix,commit,count=spec
    src=nosymlink(cache,n)
    expected=load(ROOT/proof); actual=load(nosymlink(src,"provenance.json"))
    require(expected["commit"]==commit and actual["commit"]==commit,"Component pin mismatch "+n)
    rows=exact_rows(expected["files"],prefix)
    require(len(rows)==count and exact_rows(actual["files"],prefix)==rows,"Component inventory/proof mismatch "+n)
    payload=nosymlink(src,"source");require(inventory(payload)==set(rows),"Unexpected source inventory "+n)
    for name,row in rows.items():
        f=nosymlink(payload,name);require(digest(f,row["size"],row["git_blob_sha"])==row["sha256"],"Changed file "+name)
        add(plan,f,prefix+"/"+name,{**row,"component":n})
def extra_proof(root,canonical,legacy,expected):
    # Current hosted cache stores proof inside its source-only directory. Old
    # local audited cache uses explicit sibling proof. Never guess other paths.
    p=nosymlink(root,canonical);q=nosymlink(root,legacy)
    existing=[x for x in (p,q) if x.exists()]
    require(existing,"Missing exact auxiliary provenance")
    for x in existing: require(load(x)==expected,"Auxiliary provenance mismatch "+str(x))
    return p.exists()
def extras(cache,plan,features):
    provenance={}
    if "webrtc" in features:
        root=nosymlink(cache,"mswebrtc")
        expected=load(ROOT/"msaudio-upstream-notices.json")
        require(expected["commit"]==NOTICE_PIN and {x["path"] for x in expected["files"]}==NOTICE_NAMES,"Unexpected notice plan")
        nested=extra_proof(root,"upstream-notices/provenance.json","upstream-notices-provenance.json",expected)
        d=nosymlink(root,"upstream-notices")
        require(inventory(d)==NOTICE_NAMES|({"provenance.json"} if nested else set()),"Unexpected notice inventory")
        for row in expected["files"]:
            f=nosymlink(d,row["path"]);require(digest(f,row["size"],row["git_blob_sha"])==row["sha256"],"Notice mismatch")
            add(plan,f,"mswebrtc/upstream-notices/"+row["path"],{**row,"component":"mswebrtc-upstream-notices"})
        provenance["webrtc_notices"]=expected
    if "rnnoise" in features:
        root=nosymlink(cache,"rnnoise")
        expected=load(ROOT/"rnnoise-model-plan.json")
        require(expected["archive_sha256"]==MODEL_PIN and {x["path"] for x in expected["extracted"]}==EXTRA_NAMES and expected["source_model_only"],"Unexpected model plan")
        nested=extra_proof(root,"model-source/model-provenance.json","model-provenance.json",expected)
        d=nosymlink(root,"model-source")
        require(inventory(d)==EXTRA_NAMES|({"model-provenance.json"} if nested else set()),"Unexpected generated source inventory")
        for row in expected["extracted"]:
            f=nosymlink(d,row["path"]);require(digest(f,row["size"])==row["sha256"],"Generated model C/H mismatch")
            add(plan,f,"external/rnnoise/"+row["path"],{**row,"component":"rnnoise-generated-text-model"})
        provenance["rnnoise_model"]=expected
    return provenance
def cmake_args(features):
    r=[]
    for flag,on in (("ENABLE_AAUDIO","aaudio" in features),("ENABLE_WEBRTC_AEC","webrtc" in features),
                    ("ENABLE_WEBRTC_VAD","webrtc" in features),("ENABLE_RNNOISE","rnnoise" in features),("BUILD_RNNOISE","rnnoise" in features)):
        r.append(f"-D{flag}={'ON' if on else 'OFF'}")
    if "aaudio" in features:r.append("-DBUILD_MSAAUDIO_SHARED_LIBS=ON")
    if "webrtc" in features:r.append("-DBUILD_MSWEBRTC_SHARED_LIBS=ON")
    if "rnnoise" in features:
        for flag in ("RNN_X86_MAY_HAVE_SSE","RNN_X86_MAY_HAVE_SSE2","RNN_X86_MAY_HAVE_SSE4_1","RNN_X86_MAY_HAVE_AVX2","RNN_USE_NEON","RNN_MAY_HAVE_NEON"):
            r.append("-D"+flag+"=OFF")
    return r
def apply_webrtc_controls(root):
    p=root/"mswebrtc/CMakeLists.txt";old=p.read_bytes()
    require(hashlib.sha256(old).hexdigest()==WEBRTC_CMAKE_SHA,"Unreviewed WebRTC CMake input")
    # CRLF original verified exact. Keep six ISA-specialized units to satisfy
    # x86 baseline references, but isolate ISA compile flags and disable Android
    # AVX2 dispatch (GetCPUInfo(kAVX2) returns false without macro).
    a=b'\tif(COMPILER_IS_CLANG)\r\n\t\ttarget_compile_definitions(mswebrtc PRIVATE WEBRTC_ENABLE_AVX2)\r\n\tendif()'
    b=b'\tif(COMPILER_IS_CLANG AND NOT ANDROID)\r\n\t\ttarget_compile_definitions(mswebrtc PRIVATE WEBRTC_ENABLE_AVX2)\r\n\tendif()'
    c=(b'\t\telse()\r\n\t\t\ttarget_compile_options(mswebrtc PRIVATE -mavx2)\r\n'
       b'\t\t\ttarget_compile_options(mswebrtc PRIVATE -mfma)\r\n\t\tendif()')
    d=(b'\t\telseif(ANDROID)\r\n'
       b'\t\t\t# Android x86 ABI does not guarantee AVX2/FMA. Link specialized\r\n'
       b'\t\t\t# implementations, but never select them in this first profile.\r\n'
       b'\t\t\tset_source_files_properties(\r\n'
       b'\t\t\t\t${CMAKE_CURRENT_SOURCE_DIR}/common_audio/resampler/sinc_resampler_avx2.cc\r\n'
       b'\t\t\t\t${AEC3_SRC_DIR}/adaptive_fir_filter_avx2.cc\r\n'
       b'\t\t\t\t${AEC3_SRC_DIR}/adaptive_fir_filter_erl_avx2.cc\r\n'
       b'\t\t\t\t${AEC3_SRC_DIR}/fft_data_avx2.cc\r\n'
       b'\t\t\t\t${AEC3_SRC_DIR}/matched_filter_avx2.cc\r\n'
       b'\t\t\t\t${AEC3_SRC_DIR}/vector_math_avx2.cc\r\n'
       b'\t\t\t\tPROPERTIES COMPILE_OPTIONS "-mavx2;-mfma;-fno-lto")\r\n'
       b'\t\telse()\r\n\t\t\ttarget_compile_options(mswebrtc PRIVATE -mavx2)\r\n'
       b'\t\t\ttarget_compile_options(mswebrtc PRIVATE -mfma)\r\n\t\tendif()')
    require(old.count(a)==1 and old.count(c)==1,"Unexpected WebRTC CMake context")
    new=old.replace(a,b).replace(c,d);p.write_bytes(new)
    return {"path":"mswebrtc/CMakeLists.txt","input_sha256":WEBRTC_CMAKE_SHA,"derived_sha256":hashlib.sha256(new).hexdigest(),"scope":"Android x86 baseline compile/dispatch only, host unchanged"}
def apply_rnnoise_controls(root):
    p=root/"external/rnnoise/CMakeLists.txt";old=p.read_bytes()
    require(hashlib.sha256(old).hexdigest()=="7c70e653da34f43b619afd20fd48eb9ba241bc2a43de29480f88f5229f7c3c64","Unreviewed RNNoise CMake input")
    patch=ROOT/"rnnoise-offline-model.patch"
    command=["patch","--batch","--forward","--fuzz=0","-p1","-d",str(root),"-i",str(patch)]
    subprocess.run([*command,"--dry-run"],check=True);subprocess.run(command,check=True)
    new=p.read_bytes()
    require(b"file(DOWNLOAD" not in new and b"RNNOISE_DATA_C_SHA" in new,"Offline source control not applied")
    return {"path":"external/rnnoise/CMakeLists.txt","input_sha256":hashlib.sha256(old).hexdigest(),"derived_sha256":hashlib.sha256(new).hexdigest(),"patch_sha256":hashlib.sha256(patch.read_bytes()).hexdigest(),"scope":"Use exact existing generated C/H only; no model fetch"}
def materialize(plan,aux,features,output,stage):
    target=output or stage
    require(target.parent.is_dir() and not target.parent.is_symlink(),"Unsafe target parent")
    if output:
        require(not output.exists() and not output.is_symlink(),"Fresh overlay output required")
    else:
        baseline=load(nosymlink(stage,"darkline-assembly-provenance.json"))
        require(baseline.get("source_package_complete") is False and baseline.get("public_release_approved") is False,"Not a reviewed engineering stage")
    with tempfile.TemporaryDirectory(prefix=".optional-audio-stage-",dir=target.parent) as work:
        overlay=pathlib.Path(work)/"overlay";overlay.mkdir()
        for rel,(source,row) in sorted(plan.items()):
            f=overlay/safe(rel);f.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(source,f)
            require(digest(f,row["size"],row.get("git_blob_sha"))==row["sha256"],"Staging identity mismatch")
        transforms=[]
        if "webrtc" in features:transforms.append(apply_webrtc_controls(overlay))
        if "rnnoise" in features:transforms.append(apply_rnnoise_controls(overlay))
        require(inventory(overlay)==set(plan),"Build-control transform created extra files")
        marker="darkline-optional-audio-provenance.json"
        report={"features":sorted(features),"files":{p:r for p,(s,r) in sorted(plan.items())},"auxiliary":aux,"build_control_transforms":transforms,"replace_baseline_flags":cmake_args(features),"source_package_complete":False,"public_release_approved":False}
        if output:
            (overlay/marker).write_text(json.dumps(report,indent=2)+"\n")
            overlay.rename(output);return
        # The verified baseline's SDK control component deliberately includes
        # two exact plugin descriptors even while audio plugins are disabled.
        # Only those explicit, identical originals may overlap. AAudio remains
        # untouched; WebRTC may become the one reviewed build-control derivative.
        pinned={
            "msaaudio/CMakeLists.txt":"76ee221367ff122d8ff53d3ecfd45c271e8219a2bfdc600f067353be2da6876c",
            "mswebrtc/CMakeLists.txt":WEBRTC_CMAKE_SHA,
        }
        paths=sorted(inventory(overlay))
        original_bytes={}
        descriptors={}
        for rel in paths:
            f=nosymlink(stage,rel)
            if not f.exists():continue
            require(rel in pinned,"Stage overlap "+rel)
            row=plan[rel][1];base=baseline["files"].get(rel,{})
            require(base.get("component")=="sdk-controls" and
                    all(base.get(k)==row[k] for k in ("size","git_blob_sha","sha256")) and
                    row["sha256"]==pinned[rel],"Unexpected baseline descriptor identity "+rel)
            require(digest(f,row["size"],row["git_blob_sha"])==pinned[rel],"Changed baseline descriptor "+rel)
            source=f.read_bytes();prepared=(overlay/rel).read_bytes()
            expected=(pinned[rel] if rel.startswith("msaaudio/") else
                      "a374c34230112fc3ba5fe029656070bf0dc96b28f77c2533be7cea506eabca5a")
            require(hashlib.sha256(prepared).hexdigest()==expected,"Unexpected reviewed descriptor transform "+rel)
            original_bytes[rel]=source
            descriptors[rel]={"from_sha256":pinned[rel],"to_sha256":expected,"replaced":source!=prepared}
        report["baseline_descriptor_overlap"]=descriptors
        require(not nosymlink(stage,marker).exists(),"Stage already has optional marker")
        (overlay/marker).write_text(json.dumps(report,indent=2)+"\n")
        paths.append(marker)
        written=[];replaced=[]
        try:
            for rel in paths:
                f=nosymlink(stage,rel);f.parent.mkdir(parents=True,exist_ok=True)
                if rel in original_bytes:
                    if descriptors[rel]["replaced"]:
                        replaced.append(rel)
                        f.write_bytes((overlay/rel).read_bytes())
                    continue
                with f.open("xb") as dst:
                    written.append(f)
                    with (overlay/rel).open("rb") as src:shutil.copyfileobj(src,dst)
        except BaseException:
            for f in reversed(written):f.unlink(missing_ok=True)
            for rel in reversed(replaced):(stage/rel).write_bytes(original_bytes[rel])
            raise
def main():
    a=argparse.ArgumentParser(description=__doc__);a.add_argument("--cache",type=pathlib.Path,required=True)
    a.add_argument("--features",nargs="+",choices=sorted(COMPONENTS),default=["rnnoise"])
    g=a.add_mutually_exclusive_group(required=True);g.add_argument("--check",action="store_true");g.add_argument("--output",type=pathlib.Path);g.add_argument("--stage",type=pathlib.Path)
    x=a.parse_args();cache=x.cache.absolute();features=set(x.features)
    plan={}
    for f in sorted(features):
        for spec in COMPONENTS[f]:component(cache,plan,spec)
    aux=extras(cache,plan,features)
    print(json.dumps({"features":sorted(features),"verified_paths":len(plan),"bytes":sum(r["size"] for s,r in plan.values()),"replace_baseline_flags":cmake_args(features),"public_release_approved":False}))
    if not x.check:materialize(plan,aux,features,x.output.absolute() if x.output else None,x.stage.absolute() if x.stage else None)
if __name__=="__main__":main()
