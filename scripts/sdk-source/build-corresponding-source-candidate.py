#!/usr/bin/env python3
"""Create a reproducible source-only engineering candidate, never a release approval.

Inputs are exact local checkout, previously reviewed text source cache and actual
same-source native/AAR chain reports. No network, binary SDK/app output, model
archive, opaque weights, recordings, media fixtures, signing secrets or release
approval. Deliberately incomplete pending actual JVM/NOTICE/license audit.
"""
import argparse, gzip, hashlib, json, os, pathlib, re, stat, subprocess, sys, tarfile, tempfile

ABI={"arm64-v8a","armeabi-v7a","x86","x86_64"}
SKIP_COMPONENTS={"sqlite3","mbedtls-sha256"}  # superseded, not built in current profile
SECRET_NAMES={".env","local.properties","key.properties","keystore.properties","google-services.json"}
FORBIDDEN={".wav",".mp3",".ogg",".flac",".aac",".amr",".m4a",".wma",".mid",".midi",".mp4",".mkv",".webm",".mov",".avi",".mpg",".png",".jpg",".jpeg",".gif",".webp",".bmp",".ico",".bin",".pth",".pt",".onnx",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".class",".belr",".blr",".jks",".keystore",".p12",".pfx",".key"}
APP_SUFFIXES={".kt",".kts",".xml",".json",".md",".txt",".properties",".yml",".yaml",".py",".sh",".patch",".diff",".gradle",".toml",".bat",".c",".h",".cpp",".conf",".svg"}
NOTICE_RE=re.compile(r"(?i)(?:^|/)(?:licen[cs]e|copyright|copying|authors|notice|patents|flosse)(?:[._-].*)?$")
HEX40=re.compile(r"[0-9a-f]{40}\Z"); HEX64=re.compile(r"[0-9a-f]{64}\Z")
MAX_FILE=100_000_000
MAX_TOTAL=300_000_000

def require(ok,msg):
    if not ok:raise ValueError(msg)

def safe(rel):
    p=pathlib.PurePosixPath(rel)
    require(rel and not p.is_absolute() and ".." not in p.parts and p.as_posix()==rel and "\\" not in rel,"unsafe path "+rel)
    require(".git" not in p.parts and not any(s.lower() in SECRET_NAMES for s in p.parts),"secret or repository path "+rel)
    require(p.suffix.lower() not in FORBIDDEN,"opaque/binary/media path "+rel)
    return p

def regular(root,rel):
    current=root
    require(root.is_dir() and not root.is_symlink(),"unsafe input root "+str(root))
    for part in safe(rel).parts:
        current=current/part;require(not current.is_symlink(),"symlink "+str(current))
    require(current.is_file(),"missing regular input "+str(current))
    return current

def sha(data):return hashlib.sha256(data).hexdigest()
def blob(data):return hashlib.sha1(f"blob {len(data)}\0".encode()+data).hexdigest()
def text_bytes(path,data):
    require(0<=len(data)<=MAX_FILE,"invalid file size "+path)
    require(b"\0" not in data and not data.startswith(b"version https://git-lfs.github.com/spec/"),"binary/LFS input "+path)
    data.decode("utf-8")
    require(not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$",data),"private key material "+path)
    return data

def json_file(root,rel):
    p=regular(root,rel);return json.loads(text_bytes(rel,p.read_bytes()))

def git(root,*args):
    return subprocess.run(["git","-C",str(root),*args],check=True,capture_output=True,timeout=60,
                          env={**os.environ,"GIT_NO_LAZY_FETCH":"1","GIT_CONFIG_COUNT":"1","GIT_CONFIG_KEY_0":"protocol.allow","GIT_CONFIG_VALUE_0":"never"}).stdout

class Pack:
    def __init__(self,root):self.root=root;self.files={};self.total=0
    def add(self,rel,data,origin,mode=0o644):
        safe(rel);text_bytes(rel,data)
        require(rel not in self.files,"duplicate candidate path "+rel)
        self.total+=len(data);require(self.total<=MAX_TOTAL,"candidate size bound")
        p=self.root/safe(rel);p.parent.mkdir(parents=True,exist_ok=True)
        with p.open("xb") as h:h.write(data)
        p.chmod(mode)
        self.files[rel]={"sha256":sha(data),"size":len(data),"origin":origin,"mode":oct(mode)}
    def copy(self,root,rel,target,origin,mode=0o644):
        data=text_bytes(rel,regular(root,rel).read_bytes());self.add(target,data,origin,mode);return data
    def json(self,rel,obj,origin):
        self.add(rel,(json.dumps(obj,indent=2,sort_keys=True)+"\n").encode(),origin)

def own_sources(checkout,commit,pack):
    require(HEX40.fullmatch(commit),"invalid app commit")
    require(git(checkout,"rev-parse","HEAD").decode().strip()==commit,"checkout is not exact app revision")
    absent=[];count=0
    for line in git(checkout,"ls-tree","-r","-z",commit).split(b"\0"):
        if not line:continue
        identity,raw=line.split(b"\t",1);mode,typ,oid=identity.decode().split();rel=raw.decode("utf-8")
        require(typ=="blob" and mode in {"100644","100755"} and HEX40.fullmatch(oid),"nonregular or unresolved tracked source "+rel)
        if rel=="gradle/wrapper/gradle-wrapper.jar":
            # General-purpose executable tool, not included in source-only pack.
            # Never read this binary; record exact object identity for validation.
            absent.append({"path":rel,"git_blob_sha":oid,"reason":"Gradle executable wrapper; regenerate from exact official pinned distribution and verify wrapper-validation"})
            continue
        p=safe(rel)
        require(p.suffix.lower() in APP_SUFFIXES or rel in {"LICENSE","gradlew",".gitignore"},"unreviewed tracked extension "+rel)
        require(rel.startswith(("app/","docs/","scripts/","gradle/",".github/workflows/")) or len(p.parts)==1,"unreviewed tracked source location "+rel)
        data=git(checkout,"cat-file","blob",oid)
        require(blob(data)==oid,"actual Git object identity changed "+rel)
        pack.add("app-src/"+rel,data,"app git "+commit+" "+oid,0o755 if mode=="100755" else 0o644);count+=1
    require(count>0 and len(absent)==1,"unexpected app checkout source structure")
    return absent

def rows(data,key="files"):
    out={}
    for row in data[key]:
        name=str(safe(row["path"]));require(name not in out,"duplicate input receipt "+name)
        out[name]=row
    return out

def identity(row):
    return (row["size"],row.get("git_blob_sha",row.get("blob")),row["sha256"])

def verify_payload(root,rel,row):
    data=text_bytes(rel,regular(root,rel).read_bytes())
    n,oid,dig=identity(row)
    require(len(data)==n and blob(data)==oid and sha(data)==dig,"source hash/size mismatch "+rel)
    if "sha3_256" in row:require(hashlib.sha3_256(data).hexdigest()==row["sha3_256"],"source SHA3 mismatch "+rel)
    return data

def inventory(root):
    require(root.is_dir() and not root.is_symlink(),"unsafe component root")
    files=set()
    for p in root.rglob("*"):
        require(not p.is_symlink(),"component symlink")
        if p.is_file():files.add(str(safe(p.relative_to(root).as_posix())))
    return files

def component(cache,name,receipt,expected,pack,notices,*,pack_component=True,match_full=True):
    base=cache/name;src=base/"source";actual=rows(receipt)
    require(set(actual)==set(expected)==inventory(src),"source inventory differs "+name)
    for rel,row in sorted(actual.items()):
        e=expected[rel]
        require(row.get("git_blob_sha",row.get("blob"))==e.get("git_blob_sha",e.get("blob")),"reviewed Git blob differs "+name+"/"+rel)
        if match_full:require(identity(row)==identity(e),"reviewed byte identity differs "+name+"/"+rel)
        data=verify_payload(src,rel,row)
        if pack_component:
            target=f"native-cache/{name}/source/{rel}"
            pack.add(target,data,"reviewed source "+name+" "+identity(row)[1],0o755 if row.get("mode")=="100755" else 0o644)
            if NOTICE_RE.search(rel) or (name=="mbedtls-full" and rel in {"3rdparty/everest/README.md","3rdparty/p256-m/README.md","3rdparty/p256-m/p256-m/README.md"}):
                notices.append(target)
    if pack_component:
        pack.copy(base,"provenance.json",f"native-cache/{name}/provenance.json","verified component receipt")

def native_sources(cache,appsrc,lockfile,pack):
    controls=appsrc/"scripts/sdk-source";lock=json.loads(lockfile.read_text());idx=json_file(controls,"sdk-build-input-lock.json")
    require(sha(lockfile.read_bytes())==idx["compiled_lock_sha256"] and lock["missing_components"]==[] and lock["public_release_approved"] is False,"compiled lock/hash incomplete")
    require(sum(len(c["files"]) for c in lock["components"])==3074,"unexpected exact reviewed path count")
    notices=[];seen=set()
    for c in lock["components"]:
        name=c["component"];require(name not in seen,"duplicate component");seen.add(name)
        receipt=json_file(cache/name,"provenance.json")
        require(receipt["commit"]==c["commit"],"cache commit mismatch "+name)
        component(cache,name,receipt,rows(c),pack,notices,pack_component=name not in SKIP_COMPONENTS)
    require(SKIP_COMPONENTS<=seen,"unexpected baseline lock")
    extra=json_file(controls,"mbedtls-full-reviewed.json");receipt=json_file(cache/"mbedtls-full","provenance.json")
    require(receipt["commit"]==extra["commit"] and receipt["framework_commit"]==extra["framework_commit"] and len(extra["files"])==324,"MbedTLS full pins changed")
    require(all(x.get("origin")==rows(receipt)[x["path"]].get("origin") for x in extra["files"]),"nested MbedTLS origin changed")
    require(rows(receipt)["LICENSE"]["sha256"]==extra["license_sha256"],"MbedTLS original license digest differs")
    component(cache,"mbedtls-full",receipt,rows(extra),pack,notices,match_full=False)
    sql=json_file(controls,"sqlite3-upstream-3550000-lock.json");receipt=json_file(cache/"sqlite3-upstream","provenance.json")
    require(receipt["sqlite_version"]==sql["sqlite_version"] and receipt["sqlite_source_id"]==sql["sqlite_source_id"] and receipt["archive_sha3_256"]==sql["archive_sha3_256"] and receipt["vendor_wrapper_commit"]==sql["vendor_wrapper"]["commit"],"SQLite source release mismatch")
    expected=rows(sql);expected["CMakeLists.txt"]=sql["vendor_wrapper"]
    component(cache,"sqlite3-upstream",receipt,expected,pack,notices)
    # Exact existing text model C/H only; no binary model archives or weights.
    aux=(("rnnoise","model-source","model-provenance.json","rnnoise-model-plan.json","extracted"),
         ("mswebrtc","upstream-notices","provenance.json","msaudio-upstream-notices.json","files"))
    for name,sub,pname,pin,key in aux:
        expected=json_file(controls,pin);base=cache/name/sub
        require(json_file(base,pname)==expected,"auxiliary exact provenance differs "+sub)
        wanted=rows(expected,key)
        require(inventory(base)==set(wanted)|{pname},"unexpected auxiliary inventory "+sub)
        for rel,row in sorted(wanted.items()):
            data=text_bytes(rel,regular(base,rel).read_bytes())
            require(len(data)==row["size"] and sha(data)==row["sha256"],"auxiliary byte identity mismatch "+rel)
            if row.get("git_blob_sha"):require(blob(data)==row["git_blob_sha"],"notice Git blob mismatch")
            target=f"native-cache/{name}/{sub}/{rel}";pack.add(target,data,"exact reviewed auxiliary source or notice")
            if name=="mswebrtc":notices.append(target)
        pack.copy(base,pname,f"native-cache/{name}/{sub}/{pname}","exact reviewed auxiliary provenance")
    for rel in ("transport-provenance.json","optional-extension-transport.json","source-only-reuse-provenance.json"):
        json_file(cache,rel)
        pack.copy(cache,rel,"native-cache/"+rel,"actual source cache transport provenance")
    require(notices and {"native-cache/sdk-controls/source/LICENSE.txt","native-cache/mswebrtc/upstream-notices/LICENSE","native-cache/mswebrtc/upstream-notices/PATENTS","native-cache/rnnoise/source/COPYING"}<=set(notices),"essential native original notices absent")
    return sorted(notices)

def wrapper_license_evidence(payload,pack):
    claims={
        "mswebrtc/source/mswebrtc.c":"GPL-2.0-or-later",
        "mswebrtc/source/vad.cc":"GPL-2.0-or-later",
        "mswebrtc/source/aec3.cc":"AGPL-3.0-or-later",
        "mswebrtc/source/mswebrtc_aec3.cc":"AGPL-3.0-or-later",
        "msaaudio/source/msaaudio.cpp":"GPL-3.0-or-later",
        "ms2-rnnoise-extension/source/src/audiofilters/msnoisesuppressor.c":"AGPL-3.0-or-later",
    }
    evidence={}
    for rel,license in claims.items():
        path="native-cache/"+rel;buf=regular(payload,path).read_bytes();head=buf[:2500].decode("utf-8").lower()
        v="version 2" if license.startswith("GPL-2.") else "version 3"
        require(v in head and "any later version" in head and ("affero general public license" in head if license.startswith("AGPL") else "gnu general public license" in head),"explicit wrapper file license header differs "+rel)
        evidence[path]={"sha256":sha(buf),"explicit_header":license}
    for rel in ("mswebrtc/source/mswebrtc_aec3.h","liblinphone/source/libxsd/LICENSE","liblinphone/source/libxsd/FLOSSE"):
        path="native-cache/"+rel
        evidence[path]={"sha256":sha(regular(payload,path).read_bytes()),"requires_responsible_license_review":True}
    pack.json("evidence/wrapper-license-evidence.json",evidence,"exact wrapper license-header inspection and retained XSD exception, not legal approval")

def report_receipts(reports,commit,pack):
    chain=json_file(reports,"sdk-derived-chain.json")
    require(chain["app_commit"]==commit and chain["source_package_complete"] is False and chain["public_release_approved"] is False and set(chain["abis"])==ABI,"wrong/incomplete same-source SDK chain")
    allowed={"prerequisite-runs.json","darkline-assembly-provenance.json","darkline-grammar-provenance.json","darkline-optional-audio-provenance.json","source-only-reuse-provenance.json","patched-source-inventory.json","build-control-hashes.json","darkline-aar-stage-provenance.json","sdk-build-provenance.json"}|{f"native/{abi}/optional-audio-native-attestation.json" for abi in ABI}
    require(set(chain["files"])==allowed,"unexpected source chain receipts")
    for rel,dig in chain["files"].items():
        data=text_bytes(rel,regular(reports,rel).read_bytes());require(sha(data)==dig,"actual SDK chain receipt changed "+rel)
        pack.add("evidence/"+rel,data,"source-bound SDK engineering chain")
    sdk=json_file(reports,"sdk-build-provenance.json")
    require(sdk["complete_abi_set"] is True and sdk["optional_audio_profile"]=="all" and sdk["aar_sha256"]==chain["aar_sha256"],"exact full AAR proof absent")
    grammar=json_file(reports,"darkline-grammar-provenance.json")
    controls=pack.root/"app-src/scripts/sdk-source"
    bs=json_file(controls,"belle-sip-source-provenance.json")
    lp=json_file(controls,"liblinphone-native-source-plan.json")
    expected={("belle-sip/"+e["path"]):(e["size"],e["git_blob_sha"]) for e in bs["generated_grammars"]}
    for e in lp["excluded_generated_grammars"]:
        n=pathlib.PurePosixPath(e["path"]).name
        if n in lp["grammar_source_inputs"]:expected["liblinphone/share/"+n]=(e["size"],e["sha"])
    require(len(expected)==6 and set(grammar)==set(expected) and all(HEX64.fullmatch(x["sha256"]) and (x["size"],x["git_blob_sha"])==expected[n] for n,x in grammar.items()),"generated grammar receipts differ from exact reviewed source plan")
    # Original text grammar inputs and generator are in native-cache; generated
    # .belr/ .blr binary products deliberately NOT included.
    wrapper_evidence={}
    for abi in sorted(ABI):
        proof=json_file(reports,f"native/{abi}/optional-audio-native-attestation.json")
        require(proof["native_compile_verified"] is True and proof["abi"]==abi and proof["profile"]=="all","missing per-ABI audio build proof")
        for name,e in proof["installed_libraries"].items():
            require(sdk["native"][abi][name]["sha256"]==e["sha256"],"AAR/native installed hash mismatch "+abi+"/"+name)
        for n,field in (("CMakeCache.txt","cmake_cache_sha256"),("install_manifest.txt","install_manifest_sha256")):
            rel=f"native/{abi}/{n}";data=text_bytes(rel,regular(reports,rel).read_bytes())
            require(sha(data)==sdk["native_build_flags"][abi][field],"actual build control receipt differs "+rel)
            pack.add("evidence/"+rel,data,"actual ABI configure/install receipt")
        cache=regular(reports,f"native/{abi}/CMakeCache.txt").read_text()
        require(re.search(r"(?m)^ENABLE_XERCESC:[^=]+=OFF$",cache),"Xerces unexpectedly enabled "+abi)
        logpath=f"native/{abi}/native-build.log";log=text_bytes(logpath,regular(reports,logpath).read_bytes())
        lines=log.decode("utf-8").splitlines();hits={}
        for unit in ("mswebrtc.c","aec3.cc","mswebrtc_aec3.cc","vad.cc","msaaudio.cpp"):
            fragment=("/msaaudio.dir/" if unit=="msaaudio.cpp" else "/mswebrtc.dir/")+unit+".o"
            selected=[line for line in lines if "Building " in line and fragment in line]
            require(len(selected)==1,"actual required wrapper build log absent/ambiguous "+abi+"/"+unit)
            hits[unit]=selected[0]
        wrapper_evidence[abi]={"native_build_log_sha256":sha(log),"wrapper_compile_lines":hits,
                               "xerces_requested_off":True,"libxsd_or_xerces_mentions":sum(bool(re.search(r"libxsd|xerces",l,re.I)) for l in lines),
                               "libxsd_link_absence_verified":False}
    pack.json("evidence/wrapper-compile-notice-evidence.json",wrapper_evidence,"actual build log wrapper paths; not proof of absence of all static headers/code")
    pack.copy(reports,"sdk-derived-chain.json","evidence/sdk-derived-chain.json","actual source-bound SDK chain")
    app_proof=False
    if (reports/"app-source-sdk-proof.json").is_file() and (reports/"app-release-runtime-dependencies.txt").is_file():
        app=json_file(reports,"app-source-sdk-proof.json")
        require(app["sdk_aar_sha256"]==sdk["aar_sha256"] and app["firebase_gms_runtime_dependencies_absent"] is True,"app proof differs from exact local SDK")
        graph=regular(reports,"app-release-runtime-dependencies.txt").read_bytes()
        require(b"releaseRuntimeClasspath" in graph and b"org.linphone:linphone" not in graph,"unexpected app runtime graph")
        for n in ("app-source-sdk-proof.json","app-release-runtime-dependencies.txt"):
            pack.copy(reports,n,"evidence/"+n,"same-source app engineering proof")
        app_proof=True
    return sdk["aar_sha256"],app_proof

def runtime_review_inputs(reports,commit,expected_aar,pack):
    runtime=json_file(reports,"source-sdk-emulator-acceptance.json")
    app=json_file(reports,"app-source-sdk-proof.json")
    require(runtime["source_commit"]==commit and runtime["aar_sha256"]==expected_aar and runtime["android_emulator_runtime_verified"] is True and
            runtime["physical_device_runtime_verified"] is False and runtime["signed_release_runtime_verified"] is False and runtime["public_release_approved"] is False,
            "missing exact same-source debug emulator acceptance")
    require(runtime["sdk_proof_sha256"]==sha(regular(reports,"sdk-build-provenance.json").read_bytes()) and
            runtime["sdk_derived_chain_sha256"]==sha(regular(reports,"sdk-derived-chain.json").read_bytes()),"runtime proof differs from actual SDK source chain")
    require(set(runtime["api_results"])=={"29","37.2"},"both exact API acceptances required")
    for api,r in runtime["api_results"].items():
        rel=f"runtime/{api}/runtime-acceptance.json"
        require(r["path"]==rel and sha(regular(reports,rel).read_bytes())==r["sha256"],"runtime API receipt changed")
        api_proof=json_file(reports,rel)
        require(api_proof["source_commit"]==commit and api_proof["aar_sha256"]==expected_aar and api_proof["status"]=="passed" and api_proof["suite_status"]=={"ui":0,"backup":0,"sip":0},"incomplete passing emulator suites")
        require(api_proof["app_release_proof_sha256"]==sha(regular(reports,"app-source-sdk-proof.json").read_bytes()),"runtime not bound to exact prior release build")
        apk_proof=f"runtime/{api}/apk-proof.json";execution=f"runtime/{api}/execution-status.json"
        require(sha(regular(reports,apk_proof).read_bytes())==api_proof["apk_proof_sha256"] and json_file(reports,execution)["exit_status"]==0,"changed emulator evidence")
        for n in (rel,apk_proof,execution):pack.copy(reports,n,"evidence/"+n,"same-source debug emulator acceptance proof")
        priv=f"runtime/{api}/baseline-privacy"
        privdir=reports/priv
        verified_privacy=subprocess.check_output(["python3","-B",str(pathlib.Path(__file__).with_name("baseline-privacy-evidence.py")),"--output",str(privdir)],text=True,timeout=30).strip()
        require(api_proof["baseline_privacy_proof_sha256"]==verified_privacy,"required named baseline privacy evidence changed")
        for p in sorted(privdir.iterdir()):
            n=priv+"/"+p.name;pack.copy(reports,n,"evidence/"+n,"actual named baseline privacy test proof")
    graph=json_file(reports,"resolved-runtime-inventory.json")
    apk=json_file(reports,"apk-library-inventory.json")
    index=json_file(reports,"runtime-notices-index.json")
    require(graph["app_commit"]==apk["app_commit"]==index["app_commit"]==commit and graph["source_sdk_aar_sha256"]==apk["sdk_aar_sha256"]==expected_aar,
            "actual resolved runtime metadata differs from source SDK")
    require(graph["app_apk_sha256"]==apk["apk_sha256"]==app["apk_sha256"] and graph["graph_artifact_inventory_verified"] is True,
            "actual APK/library inventory differs from same-source app")
    require(graph["actual_runtime_corresponding_source_and_notices_verified"] is False and index["embedded_source_and_notice_audit_complete"] is False and apk["public_release_approved"] is False,
            "unexpected claim of complete legal review")
    require(set(index["artifact_notices"])==set(graph["artifacts"]),"actual resolved artifact/notice identity differs")
    expected=set();notices=[]
    for artifact,entries in index["artifact_notices"].items():
        require(HEX64.fullmatch(graph["artifacts"][artifact]["sha256"]),"invalid resolved artifact hash")
        for item in entries:
            if item["status"]!="original_text_copied":continue
            rel=item["notice_file"]
            require(re.fullmatch(r"dependency-notices/[0-9a-f]{64}-[0-9]+\.txt",rel) and rel not in expected,"unexpected/duplicate notice path")
            expected.add(rel)
            b=regular(reports,rel).read_bytes()
            require(len(b)==item["size"] and sha(b)==item["sha256"],"copied original runtime notice changed")
            target="evidence/"+rel;pack.add(target,b,"existing resolved artifact notice "+artifact+" "+item["entry"]);notices.append(target)
    require({str("dependency-notices/"+n) for n in inventory(reports/"dependency-notices")}==expected,"unexpected copied runtime notice inventory")
    for n in ("source-sdk-emulator-acceptance.json","resolved-runtime-inventory.json","apk-library-inventory.json","runtime-notices-index.json"):
        pack.copy(reports,n,"evidence/"+n,"same-source actual runtime/artifact/license review evidence")
    return sorted(notices)

def verify_reassembly(payload,work,reports):
    tools=payload/"app-src/scripts/sdk-source"; stage=work/"reassembled"
    args=["--cache",str(payload/"native-cache"),"--stage",str(stage)]
    subprocess.run([sys.executable,"-B",str(tools/"assemble-locked-native.py"),*args],check=True,timeout=180)
    subprocess.run([sys.executable,"-B",str(tools/"stage-optional-audio.py"),*args,"--features","aaudio","webrtc","rnnoise"],check=True,timeout=180)
    for n in ("darkline-assembly-provenance.json","darkline-optional-audio-provenance.json"):
        require((stage/n).read_bytes()==regular(reports,n).read_bytes(),"archived source-only stage differs from actual engineering receipt "+n)
    # All build controls in the real chain must match exact tracked app-src.
    controls=json_file(reports,"build-control-hashes.json")
    require(controls and all(HEX64.fullmatch(h) and sha(regular(tools,n).read_bytes())==h for n,h in controls.items()),"archived actual build control hash differs")
    return True

def create_archive(root,output,files):
    require(not output.exists() and output.parent.is_dir(),"fresh candidate output required")
    # Deterministic metadata and compression; no untrusted paths or binary payloads.
    with output.open("xb") as raw:
        with gzip.GzipFile(filename="",mode="wb",fileobj=raw,mtime=0) as gz:
            with tarfile.open(fileobj=gz,mode="w|") as tar:
                for rel,e in sorted(files.items()):
                    p=regular(root,rel);data=p.read_bytes();require(sha(data)==e["sha256"] and len(data)==e["size"],"candidate file changed "+rel)
                    info=tarfile.TarInfo(rel);info.size=len(data);info.mode=int(e["mode"],8);info.mtime=0;info.uid=0;info.gid=0
                    with p.open("rb") as stream:tar.addfile(info,stream)
    with tarfile.open(output,"r:gz") as t:
        seen={}
        for item in t:
            safe(item.name);require(item.isreg() and item.name not in seen,"nonregular/duplicate archive member")
            b=t.extractfile(item).read();seen[item.name]=(len(b),sha(b))
        require(seen=={n:(e["size"],e["sha256"]) for n,e in files.items()},"archive inventory/identity mismatch")

def main():
    a=argparse.ArgumentParser(description=__doc__)
    for k in ("checkout","cache","reports","output"):a.add_argument("--"+k,type=pathlib.Path,required=True)
    a.add_argument("--app-commit",required=True)
    a.add_argument("--require-app-runtime-evidence",action="store_true",help="require both same-source debug emulator probes and actual release runtime dependency/APK metadata")
    x=a.parse_args()
    output=x.output.absolute();require(not output.exists(),"output directory must be fresh")
    with tempfile.TemporaryDirectory(prefix=".source-candidate-",dir=output.parent) as work:
        root=pathlib.Path(work);payload=root/"payload";payload.mkdir();p=Pack(payload)
        skipped=own_sources(x.checkout.resolve(),x.app_commit,p)
        appsrc=payload/"app-src";lock=root/"compiled-lock.json"
        subprocess.run([sys.executable,"-B",str(appsrc/"scripts/sdk-source/build-source-lock.py"),"--include-ready","--output",str(lock)],check=True,timeout=60)
        p.add("evidence/compiled-lock.json",lock.read_bytes(),"exact app source compiled lock")
        notices=native_sources(x.cache.resolve(),appsrc,lock,p)
        wrapper_license_evidence(payload,p)
        aar,app_proof=report_receipts(x.reports.resolve(),x.app_commit,p)
        require(verify_reassembly(payload,root,x.reports.resolve()),"archived source-only reassembly failed")
        if x.require_app_runtime_evidence:
            require(app_proof,"actual app proof and release runtime dependency graph required")
            notices+=runtime_review_inputs(x.reports.resolve(),x.app_commit,aar,p)
        # Reproducible original license texts: preserve every notice in cache and
        # concatenate copies into distinct engineering candidate notice document.
        notice_text=["DARKLINE PHONE ENGINEERING NOTICE CANDIDATE — NOT COMPLETE OR RELEASE-APPROVED",
                     "App GPLv3; upstream components preserve own terms. JVM transitive sources/notices and codec/model rights review require completion.",
                     "Exact notice origins (full texts follow; per-file source headers are also preserved)."]
        for n in ["app-src/LICENSE","app-src/NOTICE.md"]+notices:
            notice_text.extend(["\n===== "+n+" =====\n",regular(payload,n).read_text()])
        p.add("THIRD_PARTY_NOTICES-CANDIDATE.txt",("\n".join(notice_text)+"\n").encode(),"exact original app/native notice texts; incomplete candidate")
        manifest={"schema":"darkline-corresponding-source-candidate-v1","app_commit":x.app_commit,"sdk_aar_sha256":aar,"native_4abi_aar_chain_verified":True,
                  "app_same_source_graph_present":app_proof,"same_source_debug_emulator_evidence_included":bool(x.require_app_runtime_evidence),"actual_resolved_runtime_metadata_and_notice_texts_included":bool(x.require_app_runtime_evidence),"signed_release_runtime_verified":False,"physical_device_runtime_verified":False,"excluded_superseded_components":sorted(SKIP_COMPONENTS),"omitted_general_purpose_binary_tools":skipped,
                  "generated_grammar_inputs_and_host_generator_included":True,"generated_grammar_binaries_included":False,"exact_generated_model_c_h_included":True,
                  "jvm_transitive_corresponding_source_and_notices_verified":False,"legal_codec_model_rights_reviewed":False,"archived_source_only_stage_reproduced":True,"clean_archive_rebuild_verified":False,
                  "source_package_complete":False,"notices_complete":False,"public_release_approved":False,"files":p.files.copy()}
        p.json("SOURCE-CANDIDATE-MANIFEST.json",manifest,"engineering candidate inventory")
        out=root/"result";out.mkdir();archive=out/"DarkLine-Phone-1.0.0-engineering-source.tar.gz"
        create_archive(payload,archive,p.files)
        for n in ("SOURCE-CANDIDATE-MANIFEST.json","THIRD_PARTY_NOTICES-CANDIDATE.txt"):
            (out/n).write_bytes((payload/n).read_bytes())
        (out/"SOURCE-CANDIDATE-SHA256SUMS").write_text("".join(f"{sha(f.read_bytes())}  {f.name}\n" for f in sorted(out.iterdir())))
        out.rename(output)
    print("Verified source-only engineering candidate archive. Completeness and official release remain FALSE.")
if __name__=="__main__":main()
