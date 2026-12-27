#!/usr/bin/env python3
"""Bind disposable emulator acceptance to the exact verified local SDK AAR.
No calls, downloads or publication. APK/native binary inspection is local only."""
import argparse, hashlib, json, pathlib, re, subprocess, tempfile, zipfile
from xml.etree import ElementTree as ET

ABIS={"arm64-v8a","armeabi-v7a","x86","x86_64"}
COORD="com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1"
STEM="com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1/linphone-sdk-android-5.5.52-dlp.1"
FORBIDDEN_DEP=re.compile(r"(?<![\w.])(?:org\.linphone|com\.google\.(?:firebase|android\.gms)):")
MEDIA={".wav",".mp3",".ogg",".flac",".m4a",".aac",".mid",".midi",".mkv",".mp4",".webm"}
APIS=("29","37.2")
def require(ok,msg):
    if not ok:raise ValueError(msg)
def digest_bytes(b):return hashlib.sha256(b).hexdigest()
def digest(p):
    require(p.is_file() and not p.is_symlink() and p.stat().st_size>0,"missing ordinary input "+str(p))
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def read_json(p):
    digest(p);return json.loads(p.read_text())
def fresh_json(p,j):
    require(not p.exists(),"fresh output required: "+str(p))
    with p.open("x") as f:json.dump(j,f,indent=2);f.write("\n")
def check_graph(p,config,require_sdk):
    text=p.read_text()
    require(config in text,"missing runtime dependency configuration "+config)
    require(not FORBIDDEN_DEP.search(text),"vendor SDK, Firebase or Google Play services in runtime graph "+config)
    require(not re.search(r"(?:\bFAILED\b|\bCould not resolve\b)",text),"runtime graph contains unresolved dependencies")
    require(not require_sdk or COORD in text,"local source SDK coordinate absent from app runtime graph")
    return {"configuration":config,"sha256":digest(p),"local_sdk_coordinate_seen":COORD in text,"vendor_gms_firebase_absent":True}
def repository(repo,reports,commit):
    require(re.fullmatch("[0-9a-f]{40}",commit),"invalid source checkout SHA")
    proof_file=reports/"sdk-build-provenance.json";p=read_json(proof_file)
    require(p["coordinate"]==COORD and p["complete_abi_set"] is True and set(p["abis"])==ABIS,"not full verified source SDK")
    require(p["source_package_complete"] is False and p["public_release_approved"] is False,"engineering scope only")
    chain_file=reports/"sdk-derived-chain.json";chain=read_json(chain_file)
    require(chain["app_commit"]==commit and chain["aar_sha256"]==p["aar_sha256"] and set(chain["abis"])==ABIS,"source checkout/AAR differs from derived chain")
    require(chain["files"]["sdk-build-provenance.json"]==digest(proof_file),"SDK proof differs from derived chain")
    app=read_json(reports/"app-source-sdk-proof.json")
    require(app["sdk_aar_sha256"]==p["aar_sha256"] and app["public_release_approved"] is False,"app release proof doesn't match local SDK")
    require(app["firebase_gms_runtime_dependencies_absent"] is True,"release runtime graph absence not established")
    require(read_json(repo/"sdk-build-provenance.json")==p,"local Maven SDK proof differs")
    aar=repo/(STEM+".aar");pom=repo/(STEM+".pom")
    for f in (aar,pom):
        require(f.resolve().is_relative_to(repo.resolve()) and f.is_file() and not f.is_symlink(),"Maven artifact escapes local repo")
        expected=(f.parent/(f.name+".sha256")).read_text().strip()
        require(re.fullmatch("[0-9a-f]{64}",expected) and digest(f)==expected,"local Maven artifact checksum mismatch "+f.name)
    require(digest(aar)==p["aar_sha256"] and aar.stat().st_size==p["aar_size"],"local AAR bytes changed")
    root=ET.parse(pom).getroot();ns={"m":"http://maven.apache.org/POM/4.0.0"}
    require(":".join(root.findtext("m:"+k,namespaces=ns) or "" for k in ("groupId","artifactId","version"))==COORD,"POM coordinate changed")
    deps={":".join(x.findtext("m:"+k,namespaces=ns) or "" for k in ("groupId","artifactId","version")) for x in root.findall("m:dependencies/m:dependency",ns)}
    require(deps==set(p["runtime_dependencies"]),"POM runtime dependency list differs from verified proof")
    require(all(not FORBIDDEN_DEP.search(d) for d in deps),"unexpected vendor or optional runtime dependency in POM")
    return aar,p,{"source_commit":commit,"aar_sha256":p["aar_sha256"],"pom_sha256":digest(pom),"sdk_proof_sha256":digest(proof_file),"sdk_derived_chain_sha256":digest(chain_file),"app_release_proof_sha256":digest(reports/"app-source-sdk-proof.json")}
def zip_catalog(z):
    names=[x.filename for x in z.infolist() if not x.is_dir()]
    require(len(names)==len(set(names)),"duplicate ZIP entry")
    require(not any(pathlib.PurePosixPath(n).suffix.lower() in MEDIA for n in names),"unexpected media in test app")
    return set(names)
def zip_bytes(z,n,max_size=128*1024**2):
    e=z.getinfo(n);require(0<e.file_size<=max_size,"invalid ZIP entry size "+n)
    with z.open(n) as f:b=f.read(max_size+1)
    require(len(b)==e.file_size,"truncated ZIP entry "+n)
    return b
def elf_id(readelf,data,temp):
    # Used only when AGP stripped/rewrote a .so. Build ID links the resulting
    # binary to the same original link; it does not assert bitwise equality.
    t=temp/"lib.so";t.write_bytes(data)
    out=subprocess.run([str(readelf),"-h","-n","-d","-W",str(t)],capture_output=True,text=True,check=True,timeout=30).stdout
    ids=re.findall(r"Build ID:\s*([0-9a-fA-F]+)",out)
    require(len(ids)==1,"no unique ELF build ID for stripped native library")
    machine=re.search(r"Machine:\s+([^\n]+)",out);klass=re.search(r"Class:\s+([^\n]+)",out)
    require(machine and klass,"unreadable ELF architecture")
    return {"build_id":ids[0].lower(),"machine":machine.group(1).strip(),"class":klass.group(1).strip(),"needed":sorted(re.findall(r"Shared library: \[([^\]]+)\]",out))}
def apk_inventory(aar,proof,apk,readelf):
    require(readelf.is_file(),"missing verified NDK llvm-readelf")
    with tempfile.TemporaryDirectory(prefix="dlp-runtime-elf-") as work,zipfile.ZipFile(aar) as az,zipfile.ZipFile(apk) as pz:
        temp=pathlib.Path(work);pnames=zip_catalog(pz);anames=zip_catalog(az)
        require(set(proof["native"])==ABIS,"SDK proof ABI inventory differs")
        actual={n for n in pnames if n.startswith("lib/") and n.endswith(".so")}
        require({n.split("/")[1] for n in actual}==ABIS,"debug APK ABI set incomplete")
        native={}
        for abi,entries in sorted(proof["native"].items()):
            native[abi]={}
            for name,e in sorted(entries.items()):
                aname=f"jni/{abi}/{name}";pname=f"lib/{abi}/{name}"
                require(aname in anames and pname in pnames,"debug APK missing source SDK JNI entry "+pname)
                a=zip_bytes(az,aname);b=zip_bytes(pz,pname)
                ah=digest_bytes(a);bh=digest_bytes(b)
                require(ah==e["sha256"] and len(a)==e["size"],"AAR JNI bytes differ from source proof "+aname)
                row={"aar_sha256":ah,"debug_apk_sha256":bh,"same_bytes":ah==bh}
                if ah!=bh:
                    ai=elf_id(readelf,a,temp);bi=elf_id(readelf,b,temp)
                    require(ai==bi and ai["machine"]==e["machine"] and ai["class"]==e["class"],"APK ELF build identity differs from source SDK "+pname)
                    row["same_elf_build_id"]=ai["build_id"]
                native[abi][name]=row
        assets={}
        for n,e in sorted(proof["assets"].items()):
            require(n in anames and n in pnames,"debug APK missing runtime asset "+n)
            a=zip_bytes(az,n);b=zip_bytes(pz,n)
            require(a==b and len(a)==e["size"] and digest_bytes(a)==e["sha256"],"debug APK asset changed "+n)
            assets[n]=e["sha256"]
        return {"apk_sha256":digest(apk),"native":native,"assets":assets,"native_entries":sorted(actual),"apk_abis":sorted(ABIS)}
def combine(reports,commit,meta):
    files={};proofs=[]
    for api in APIS:
        f=reports/"runtime"/api/"runtime-acceptance.json";p=read_json(f);proofs.append(p)
        require(p["api"]==api and p["source_commit"]==commit and p["emulator_abi"]=="x86_64","wrong source/API/emulator proof")
        require(p["status"]=="passed" and p["suite_status"]=={"ui":0,"backup":0,"sip":0},"missing passing suites")
        require(p["baseline_test_count"]>0 and p["source_package_complete"] is False and p["public_release_approved"] is False,"invalid runtime proof scope")
        require(read_json(f.parent/"execution-status.json")["exit_status"]==0,"runtime evidence collection did not finish")
        privacy=subprocess.check_output(["python3","-B",str(pathlib.Path(__file__).with_name("baseline-privacy-evidence.py")),"--output",str(f.parent/"baseline-privacy")],text=True,timeout=30).strip()
        require(p["baseline_privacy_proof_sha256"]==privacy,"required actual baseline privacy evidence differs")
        apk_proof=f.parent/"apk-proof.json"
        require(digest(apk_proof)==p["apk_proof_sha256"],"debug APK proof changed after acceptance")
        q=read_json(apk_proof)
        require(q["debug_apk_sha256"]==p["debug_apk_sha256"] and q["test_apk_sha256"]==p["test_apk_sha256"],"app APK evidence mismatch")
        files[api]={"path":str(f.relative_to(reports)),"sha256":digest(f),"debug_apk_sha256":p["debug_apk_sha256"],"test_apk_sha256":p["test_apk_sha256"],"baseline_privacy_proof_sha256":privacy}
    for field in ("aar_sha256","pom_sha256","sdk_proof_sha256","sdk_derived_chain_sha256","app_release_proof_sha256"):
        require(proofs[0][field]==proofs[1][field]==meta[field],"two API proofs differ or no longer match local SDK: "+field)
    for field in ("debug_apk_sha256","test_apk_sha256"):
        require(proofs[0][field]==proofs[1][field],"two API runs tested different APK bytes: "+field)
    out={"schema":1,"scope":"source-built SDK runtime on disposable x86_64 debug-app emulators only","source_commit":commit,"api_results":files,"aar_sha256":proofs[0]["aar_sha256"],"pom_sha256":proofs[0]["pom_sha256"],"sdk_proof_sha256":proofs[0]["sdk_proof_sha256"],"sdk_derived_chain_sha256":proofs[0]["sdk_derived_chain_sha256"],"android_emulator_runtime_verified":True,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,"source_package_complete":False,"public_release_approved":False}
    fresh_json(reports/"source-sdk-emulator-acceptance.json",out)
def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--repo",type=pathlib.Path,required=True)
    ap.add_argument("--reports",type=pathlib.Path,required=True)
    ap.add_argument("--commit",required=True)
    ap.add_argument("--mode",choices=["repo","apk","combine"],required=True)
    ap.add_argument("--apk",type=pathlib.Path);ap.add_argument("--test-apk",type=pathlib.Path)
    ap.add_argument("--readelf",type=pathlib.Path);ap.add_argument("--output",type=pathlib.Path)
    ap.add_argument("--debug-graph",type=pathlib.Path);ap.add_argument("--test-graph",type=pathlib.Path)
    a=ap.parse_args()
    aar,p,meta=repository(a.repo,a.reports,a.commit)
    if a.mode=="repo":print(meta["aar_sha256"]);return
    if a.mode=="combine":combine(a.reports,a.commit,meta);return
    require(all((a.apk,a.test_apk,a.readelf,a.output,a.debug_graph,a.test_graph)),"APK proof arguments incomplete")
    graphs=[check_graph(a.debug_graph,"debugRuntimeClasspath",True),check_graph(a.test_graph,"debugAndroidTestRuntimeClasspath",False)]
    with zipfile.ZipFile(a.test_apk) as z:zip_catalog(z)
    inventory=apk_inventory(aar,p,a.apk,a.readelf)
    fresh_json(a.output,{**meta,"debug_apk_sha256":inventory["apk_sha256"],"test_apk_sha256":digest(a.test_apk),"runtime_graphs":graphs,"debug_apk_inventory":inventory,"public_release_approved":False})
if __name__=="__main__":main()
