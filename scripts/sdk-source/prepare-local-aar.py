#!/usr/bin/env python3
"""Stage a locally source-built AAR. No network, vendor AAR or publication.
Default requires four Android ABIs; --engineering-arm64 is explicitly incomplete.
"""
import argparse, hashlib, json, pathlib, re, subprocess, tempfile

VERSION="5.5.52"
ABI_META={
 "arm64-v8a":("AArch64","ELF64","aarch64-linux-android"),
 "armeabi-v7a":("ARM","ELF32","arm-linux-androideabi"),
 "x86":("Intel 80386","ELF32","i686-linux-android"),
 "x86_64":("Advanced Micro Devices X86-64","ELF64","x86_64-linux-android"),
}
SYSTEM_LIBS={"libc.so","libm.so","libdl.so","liblog.so","libandroid.so","libOpenSLES.so","libaaudio.so","libz.so","libEGL.so","libGLESv1_CM.so","libGLESv2.so","libGLESv3.so","libjnigraphics.so","libmediandk.so"}
JAVA_ROOTS=("liblinphone/wrappers/java/classes/","mediastreamer2/java/src/")
CORE_REQUIRED={"Factory","Core","CoreListenerStub","Call","CallParams","Account","AccountParams","AuthInfo","Address","AudioDevice","Config","NatPolicy","Transports","MediaEncryption","TransportType","Reason","RegistrationState","LogCollectionState","Player","PlayerListenerStub"}
METHODS={"Factory":{"instance","createCoreWithConfig","createConfigFromString","createAuthInfo","createAddress","createTransports"},"Core":{"start","createAccount","createAccountParams","createCallParams","createNatPolicy","inviteAddressWithParams","isMediaEncryptionSupported","setNoiseSuppressionEnabled"},"Call":{"acceptWithParams","startRecording","stopRecording","terminate","pause","resume","sendDtmf","getPlayer"},"Player":{"open","start","addListener","removeListener"}}
GRAMMARS={"sip_grammar.belr","sdp_grammar.belr","cpim_grammar.belr","ics_grammar.belr","identity_grammar.belr","mwi_grammar.belr"}
TEMPLATE=pathlib.Path(__file__).resolve().parent
def sha(b):return hashlib.sha256(b).hexdigest()
def blob(b):return hashlib.sha1(f"blob {len(b)}\x00".encode()+b).hexdigest()
def require(ok,msg):
    if not ok:raise ValueError(msg)
def safe(rel):
    p=pathlib.PurePosixPath(rel)
    require(not p.is_absolute() and ".." not in p.parts and str(p)==rel and "\\" not in rel and rel,"unsafe relative path: "+rel)
    return p
def regular(root,rel):
    p=root/safe(rel)
    require(p.is_file() and p.resolve().is_relative_to(root.resolve()),"missing/escaping input "+str(p))
    return p
def source_bytes(root,receipt,path):
    e=receipt[path];p=regular(root,path)
    require(not p.is_symlink(),"symlinked source")
    b=p.read_bytes()
    require(len(b)==e["size"] and sha(b)==e["sha256"] and blob(b)==e["git_blob_sha"],"source receipt mismatch "+path)
    return b
def records(manifest,prefix):
    out={}
    for line in manifest.read_text().splitlines():
        if not line.strip():continue
        p=pathlib.Path(line)
        require(p.is_absolute() and p.is_relative_to(prefix),"install path outside exact prefix "+line)
        rel=p.relative_to(prefix).as_posix()
        regular(prefix,rel);out[rel]=p
    require(out,"empty install manifest")
    return out
def flags(path,prefix=None,source=None):
    out={}
    for line in path.read_text().splitlines():
        if line.startswith(("//","#")) or "=" not in line or ":" not in line.split("=",1)[0]:continue
        left,val=line.split("=",1);out[left.split(":",1)[0]]=val
    for k,v in {"CMAKE_BUILD_TYPE":"Release","ENABLE_VIDEO":"OFF","ENABLE_ASSETS":"OFF","ENABLE_JAVA_WRAPPER":"ON","ENABLE_UNIT_TESTS":"OFF","ENABLE_TESTS_COMPONENT":"OFF","LINPHONESDK_VERSION":VERSION}.items():
        require(out.get(k)==v,"native cache flag not established: "+k+"="+str(out.get(k)))
    if prefix is not None:
        require(out.get("CMAKE_INSTALL_PREFIX") and pathlib.Path(out["CMAKE_INSTALL_PREFIX"]).resolve()==prefix.resolve(),"native cache install prefix mismatch")
    if source is not None:
        require(out.get("CMAKE_HOME_DIRECTORY") and pathlib.Path(out["CMAKE_HOME_DIRECTORY"]).resolve()==source.resolve(),"native cache source checkout mismatch")
    return out
def elf_info(readelf,file,abi):
    out=subprocess.run([str(readelf),"-h","-l","-W","-d",str(file)],check=True,capture_output=True,text=True,timeout=30).stdout
    machine=re.search(r"Machine:\s+([^\n]+)",out);klass=re.search(r"Class:\s+([^\n]+)",out)
    require(machine and klass and machine.group(1).strip()==ABI_META[abi][0] and klass.group(1).strip()==ABI_META[abi][1],"wrong ELF architecture "+str(file))
    require(re.search(r"Type:\s+DYN",out),"not shared ELF "+str(file))
    align=[int(x,16) for x in re.findall(r"^\s*LOAD\s+.*?\s(0x[0-9a-fA-F]+)\s*$",out,re.M)]
    require(align and (abi not in ("arm64-v8a","x86_64") or min(align)>=0x4000),"64-bit ELF LOAD alignment below 16 KiB "+str(file))
    needed=re.findall(r"Shared library: \[([^\]]+)\]",out)
    soname=re.findall(r"Library soname: \[([^\]]+)\]",out)
    require(not soname or soname==[file.name],"SONAME differs from packaged basename "+str(file))
    return {"machine":machine.group(1).strip(),"class":klass.group(1).strip(),"load_alignment":align,"needed":needed,"soname":soname}
def javacheck(java):
    p="org/linphone/core/"
    absent=[n for n in sorted(CORE_REQUIRED) if p+n+".java" not in java]
    require(not absent,"missing generated API types "+", ".join(absent))
    for cls,methods in METHODS.items():
        txt=java[p+cls+".java"].decode("utf-8")
        missing=[m for m in methods if not re.search(r"\b"+re.escape(m)+r"\s*\(",txt)]
        require(not missing,cls+" methods absent: "+", ".join(sorted(missing)))
def splitmap(items):
    out={}
    for item in items:
        abi,v=item.split("=",1)
        require(abi in ABI_META and abi not in out,"duplicate/unknown ABI")
        out[abi]=pathlib.Path(v).resolve()
    return out
def stage(a):
    src=a.source.resolve();target=a.output.resolve();ndk=a.ndk.resolve()
    require(not target.exists() and target.parent.is_dir(),"fresh stage required")
    require("Pkg.Revision = 30.0.16248370" in (ndk/"source.properties").read_text(),"wrong NDK revision")
    readelf=ndk/"toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
    require(readelf.is_file(),"NDK llvm-readelf absent")
    prefixes=splitmap(a.install);manifests=splitmap(a.install_manifest);caches=splitmap(a.build_cache)
    want={"arm64-v8a"} if a.engineering_arm64 else set(ABI_META)
    require(set(prefixes)==set(manifests)==set(caches)==want,"expected ABI set "+str(sorted(want)))
    receipt=json.loads((src/"darkline-assembly-provenance.json").read_text())["files"]
    grammar=json.loads((src/"darkline-grammar-provenance.json").read_text())
    gram={pathlib.PurePosixPath(p).name:(p,e) for p,e in grammar.items()}
    require(len(grammar)==len(gram)==len(GRAMMARS) and set(gram)==GRAMMARS,"unexpected generated grammar set")
    expected_assets={"share/linphone/rootca.pem":source_bytes(src,receipt,"liblinphone/share/rootca.pem")}
    for name,(p,e) in gram.items():expected_assets["share/belr/grammars/"+name]=source_bytes(src,{p:e},p)
    manifest=source_bytes(src,receipt,"cmake/Android/gradle/LinphoneSdkManifestNoVideo.xml.cmake")
    require(b"android.permission.CAMERA" not in manifest and b"FOREGROUND_SERVICE_CAMERA" not in manifest,"video permissions in no-video manifest")
    hand={}
    for p in sorted(receipt):
        for prefix in JAVA_ROOTS:
            if p.startswith(prefix) and pathlib.PurePosixPath(p).suffix in (".java",".aidl"):
                n=p[len(prefix):];safe(n)
                require(n not in hand,"duplicate Java path "+n)
                hand[n]=source_bytes(src,receipt,p)
    require(any(n.endswith("AndroidPlatformHelper.java") for n in hand) and any(n.endswith("MediastreamerAndroidContext.java") for n in hand),"reviewed handwritten Java roots incomplete")
    native={};gen={};proguard={};plugins={};flagproof={}
    audio_marker=src/"darkline-optional-audio-provenance.json"
    audio=json.loads(audio_marker.read_text()) if audio_marker.is_file() else None
    if audio is not None:
        require(set(audio["features"])=={"aaudio","rnnoise","webrtc"} and not audio["public_release_approved"],"Unexpected optional audio profile")
    for abi in sorted(want):
        root=prefixes[abi];rows=records(manifests[abi],root);f=flags(caches[abi],root,src);flagproof[abi]={k:f.get(k) for k in ("ENABLE_VIDEO","ENABLE_ASSETS","ENABLE_JAVA_WRAPPER","ENABLE_UNIT_TESTS","ENABLE_TESTS_COMPONENT","ENABLE_RNNOISE","ENABLE_WEBRTC_AEC","ENABLE_WEBRTC_VAD","ENABLE_AAUDIO","ENABLE_MKV","ENABLE_DB_STORAGE","CMAKE_BUILD_TYPE","LINPHONESDK_VERSION")};flagproof[abi]["cmake_cache_sha256"]=sha(caches[abi].read_bytes());flagproof[abi]["install_manifest_sha256"]=sha(manifests[abi].read_bytes())
        if audio is not None:
            for option in audio["replace_baseline_flags"]:
                key,value=option.removeprefix("-D").split("=")
                require(f.get(key)==value,"Actual optional audio CMake flag differs "+abi+"/"+key)
        libs={};pnames=set()
        for rel,p in rows.items():
            r=pathlib.PurePosixPath(rel)
            if rel.startswith("lib/") and r.suffix==".so":
                require(re.fullmatch(r"lib[A-Za-z0-9_.+-]+\.so",r.name),"invalid JNI basename")
                b=p.read_bytes();info=elf_info(readelf,p,abi)
                if r.name in libs:require(libs[r.name][0]==b,"JNI basename collision "+r.name)
                libs[r.name]=(b,info,rel)
                if rel.startswith("lib/mediastreamer/plugins/"):pnames.add(r.name)
        require("liblinphone.so" in libs,"liblinphone.so missing "+abi)
        if audio is not None:
            require({"libmediastreamer2.so","libmsaaudio.so","libmswebrtc.so"}<=set(libs),"Optional audio JNI closure incomplete "+abi)
            require({"libmsaaudio.so","libmswebrtc.so"}<=pnames,"Optional media plugin install path missing "+abi)
            for name,symbol in (("libmsaaudio.so","libmsaaudio_init"),("libmswebrtc.so","libmswebrtc_init")):
                sym=subprocess.run([str(readelf),"--dyn-syms","-W",str(root/libs[name][2])],check=True,capture_output=True,text=True,timeout=30).stdout
                require(re.search(r"\b"+symbol+r"\b",sym),"Optional plugin exported init missing "+abi+"/"+name)
        symbols=subprocess.run([str(readelf),"--dyn-syms","-W",str(root/libs["liblinphone.so"][2])],check=True,capture_output=True,text=True,timeout=30).stdout
        for sym in ("JNI_OnLoad","Java_org_linphone_core_FactoryImpl_init","Java_org_linphone_core_FactoryImpl_enableLogcatLogs"):
            require(re.search(r"\b"+sym+r"\b",symbols),"required JNI bridge missing "+sym+" "+abi)
        needs={x for _,info,_ in libs.values() for x in info["needed"]}
        if "libc++_shared.so" in needs|set(libs):
            runtime=ndk/"toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib"/ABI_META[abi][2]/"libc++_shared.so"
            require(runtime.is_file(),"NDK libc++ missing "+abi);b=runtime.read_bytes()
            if "libc++_shared.so" in libs:require(libs["libc++_shared.so"][0]==b,"installed libc++ differs from NDK")
            else:libs["libc++_shared.so"]=(b,elf_info(readelf,runtime,abi),"NDK:"+ABI_META[abi][2]+"/libc++_shared.so")
        for name,(_,info,_) in libs.items():
            missing=set(info["needed"])-set(libs)-SYSTEM_LIBS
            require(not missing,"unresolved JNI deps "+abi+"/"+name+": "+str(sorted(missing)))
        native[abi]=libs;plugins[abi]=pnames
        java={rel.removeprefix("share/linphonej/java/"):p.read_bytes() for rel,p in rows.items() if rel.startswith("share/linphonej/java/org/linphone/core/") and rel.endswith(".java")}
        javacheck(java);gen[abi]=java
        p="share/linphonej/proguard.txt";require(p in rows,"generated consumer rules absent "+abi);proguard[abi]=rows[p].read_bytes()
        for rel,b in expected_assets.items():require(rel in rows and rows[rel].read_bytes()==b,"runtime asset absent/changed "+abi+"/"+rel)
    first=sorted(want)[0]
    for abi in want:
        require(gen[abi]==gen[first],"generated Java differs across ABIs")
        require(proguard[abi]==proguard[first],"consumer rules differ across ABIs")
        require(plugins[abi]==plugins[first],"plugin inventory differs across ABIs")
        require(set(native[abi])==set(native[first]),"JNI basename inventory differs across ABIs")
    java=dict(hand)
    for n,b in gen[first].items():
        require(n not in java or java[n]==b,"handwritten/generated Java collision "+n);java[n]=b
    proof={"schema":1,"origin":"locally built native SDK install outputs","upstream_version":VERSION,"complete_abi_set":want==set(ABI_META),"source_package_complete":False,"public_release_approved":False,"android_runtime_verified":False,"abis":sorted(want),"native_build_flags":flagproof,"native":{},"files":{},"plugins":sorted(plugins[first]),"generated_java_classes":len(gen[first]),"handwritten_java_classes":len(hand)}
    if audio is not None:
        proof["optional_audio_profile"]="all"
        proof["optional_audio_stage_sha256"]=sha(audio_marker.read_bytes())
    with tempfile.TemporaryDirectory(dir=target.parent,prefix=".aar-stage-") as t:
        s=pathlib.Path(t)/"stage";s.mkdir()
        def write(rel,b,origin):
            p=s/safe(rel);p.parent.mkdir(parents=True,exist_ok=True);require(not p.exists(),"staging duplicate "+rel);p.write_bytes(b)
            proof["files"][rel]={"sha256":sha(b),"size":len(b),"origin":origin}
        write("src/main/AndroidManifest.xml",manifest,"reviewed no-video manifest")
        write("consumer-rules.pro",proguard[first],"generated install rules")
        for n,b in sorted(java.items()):write("src/main/java/"+n,b,"reviewed handwritten source" if n in hand else "generated wrapper")
        for rel,b in sorted(expected_assets.items()):write("src/main/assets/org.linphone.core/"+rel,b,"verified root CA or locally generated grammar")
        for abi,libs in native.items():
            proof["native"][abi]={}
            for name,(b,info,rel) in sorted(libs.items()):
                write("src/main/jniLibs/"+abi+"/"+name,b,"native install or NDK runtime: "+rel)
                proof["native"][abi][name]={**info,"sha256":sha(b),"size":len(b),"install_origin":rel}
        for n,d in (("local-aar-build.gradle","build.gradle"),("local-aar-settings.gradle","settings.gradle"),("local-aar-gradle.properties","gradle.properties")):write(d,(TEMPLATE/n).read_bytes(),"DarkLine local AAR build control")
        (s/"darkline-aar-stage-provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
        s.rename(target)
    print(json.dumps({"staged":str(target),"abis":sorted(want),"jni_per_abi":len(native[first]),"generated_wrappers":len(gen[first]),"assets":len(expected_assets),"public_release_approved":False}))
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--source",type=pathlib.Path,required=True);p.add_argument("--ndk",type=pathlib.Path,required=True);p.add_argument("--output",type=pathlib.Path,required=True)
    for n in ("install","install-manifest","build-cache"):p.add_argument("--"+n,action="append",required=True,help="ABI=path")
    p.add_argument("--engineering-arm64",action="store_true",help="explicit incomplete one-ABI pilot")
    stage(p.parse_args())
if __name__=="__main__":main()
