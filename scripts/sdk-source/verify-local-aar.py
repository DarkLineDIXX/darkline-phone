#!/usr/bin/env python3
"""Verify locally built AAR contents; optionally install full ABI AAR into fresh
local Maven repository. Never fetch, sign or publish externally.
"""
import argparse, hashlib, io, json, pathlib, re, stat, tempfile, zipfile
from xml.etree import ElementTree as ET
FULL={"arm64-v8a","armeabi-v7a","x86","x86_64"}
MEDIA={".wav",".mp3",".ogg",".flac",".m4a",".aac",".wma",".amr",".mid",".midi",".mp4",".mkv",".webm",".avi",".mov",".png",".jpg",".jpeg",".gif",".webp",".mpg"}
REQUIRED_CLASSES={"org/linphone/core/"+x+".class" for x in ("Factory","FactoryImpl","Core","CoreListenerStub","Call","CallParams","Account","AccountParams","AuthInfo","Address","AudioDevice","Config","NatPolicy","Transports","MediaEncryption","TransportType","Reason","RegistrationState","LogCollectionState","Player","PlayerListenerStub","BuildConfig")} | {"org/linphone/core/tools/AndroidPlatformHelper.class","org/linphone/mediastream/MediastreamerAndroidContext.class"}
GRAMMARS={"sip","sdp","cpim","ics","identity","mwi"}
REQUIRED_ASSETS={"assets/org.linphone.core/share/linphone/rootca.pem"}|{"assets/org.linphone.core/share/belr/grammars/"+x+"_grammar.belr" for x in GRAMMARS}
RUNTIME=[("org.apache.commons","commons-compress","1.28.0"),("androidx.annotation","annotation","1.11.0"),("androidx.core","core","1.20.0"),("androidx.media","media","1.8.0"),("com.google.protobuf","protobuf-javalite","4.37.1")]
OPTIONAL_COMPILE_ONLY=["com.google.firebase:firebase-messaging:26.0.1","com.google.android.gms:play-services-base:18.11.1"]
FORBIDDEN_PUSH_PACKAGES=("com/google/firebase/","com/google/android/gms/")
def require(ok,msg):
    if not ok:raise ValueError(msg)
def sha(b):return hashlib.sha256(b).hexdigest()
def safe(name):
    p=pathlib.PurePosixPath(name.rstrip("/"))
    require(not p.is_absolute() and ".." not in p.parts and str(p)==name.rstrip("/") and "\\" not in name and name not in ("","/"),"unsafe zip path "+name)
    require(p.suffix.lower() not in MEDIA,"unexpected media path "+name)
def entries(z,max_total=2*1024**3):
    out={};total=0
    for x in z.infolist():
        safe(x.filename)
        require(x.filename not in out,"duplicate ZIP entry "+x.filename)
        require(not stat.S_ISLNK(x.external_attr>>16),"ZIP symlink "+x.filename)
        require(not x.flag_bits&1,"encrypted ZIP entry")
        total+=x.file_size
        require(total<=max_total and x.file_size<=512*1024**2,"ZIP size limit")
        out[x.filename]=x
    return out
def check_hash(z,name,entry):
    require(name in z.namelist(),"missing AAR entry "+name)
    with z.open(name) as f:
        h=hashlib.sha256();n=0
        while True:
            chunk=f.read(1024*1024)
            if not chunk:break
            n+=len(chunk);h.update(chunk)
    require(n==entry["size"] and h.hexdigest()==entry["sha256"],"AAR entry changed from stage "+name)
def verify(aar,stageproof):
    proof=json.loads(stageproof.read_text())
    require(proof.get("schema")==1 and proof.get("origin")=="locally built native SDK install outputs" and proof.get("upstream_version")=="5.5.52","unexpected stage proof")
    expected=set(proof["abis"]);require(expected in (FULL,{"arm64-v8a"}),"invalid ABI scope")
    require(proof["complete_abi_set"]==(expected==FULL),"contradictory stage ABI status")
    with zipfile.ZipFile(aar) as z:
        catalog=entries(z)
        expected_assets={p.removeprefix("src/main/"):e for p,e in proof["files"].items() if p.startswith("src/main/assets/")}
        expected_native={p.removeprefix("src/main/jniLibs/"):e for paths in [proof["files"]] for p,e in paths.items() if p.startswith("src/main/jniLibs/")}
        require(set(expected_assets)==REQUIRED_ASSETS,"invalid staged runtime asset inventory")
        require(set(proof["native"])==expected,"invalid staged native ABI metadata")
        native_receipt={abi+"/"+name:e for abi,libs in proof["native"].items() for name,e in libs.items()}
        require(set(native_receipt)==set(expected_native),"native receipt and stage inventory differ")
        require(all(abi+"/liblinphone.so" in expected_native for abi in expected),"staged liblinphone absent")
        if proof.get("optional_audio_profile"):
            require(proof["optional_audio_profile"]=="all" and re.fullmatch(r"[0-9a-f]{64}",proof.get("optional_audio_stage_sha256","")),"Invalid optional audio source proof")
            require({"libmsaaudio.so","libmswebrtc.so"}<=set(proof["plugins"]),"Optional audio plugin inventory missing")
            require(all(abi+"/"+name in expected_native for abi in expected for name in ("libmediastreamer2.so","libmsaaudio.so","libmswebrtc.so")),"Optional audio JNI closure absent")
        for name,e in native_receipt.items():
            require(e["sha256"]==expected_native[name]["sha256"] and e["size"]==expected_native[name]["size"],"native receipt and stage hash differ "+name)
        names={n for n,x in catalog.items() if not x.is_dir()}
        assets={n for n in names if n.startswith("assets/")}
        native={n.removeprefix("jni/") for n in names if n.startswith("jni/")}
        require(assets==set(expected_assets),"AAR asset inventory differs from verified stage")
        require(native==set(expected_native),"AAR native inventory differs from verified stage")
        require({n.split("/")[0] for n in native}==expected,"AAR ABI inventory differs")
        for n,e in expected_assets.items():check_hash(z,n,e)
        for n,e in expected_native.items():check_hash(z,"jni/"+n,e)
        for n in names:
            if n in {"AndroidManifest.xml","classes.jar","R.txt","public.txt","proguard.txt"} or n.startswith("jni/") or n.startswith("assets/"):continue
            if n.startswith("res/values") and pathlib.PurePosixPath(n).suffix==".xml":continue
            if n in {"META-INF/com/android/build/gradle/aar-metadata.properties","META-INF/com/android/build/gradle/aar-metadata.json","META-INF/MANIFEST.MF"}:continue
            raise ValueError("unreviewed AAR entry "+n)
        require("classes.jar" in names and "AndroidManifest.xml" in names and "proguard.txt" in names,"AAR lacks classes/manifest/consumer rules")
        require(catalog["classes.jar"].file_size<=128*1024**2,"classes jar too large")
        with zipfile.ZipFile(io.BytesIO(z.read("classes.jar"))) as jc:
            c=entries(jc,max_total=512*1024**2)
            seen={n for n,x in c.items() if not x.is_dir()}
            require(not any(n.startswith(FORBIDDEN_PUSH_PACKAGES) for n in seen),"compile-only Google/Firebase implementation bundled in SDK JAR")
            require(REQUIRED_CLASSES<=seen,"required generated Java/JNI classes missing: "+str(sorted(REQUIRED_CLASSES-seen)))
            for n in seen:
                if n.endswith(".class") or n=="META-INF/MANIFEST.MF":continue
                raise ValueError("unreviewed embedded Java jar resource "+n)
        manifest=z.read("AndroidManifest.xml")
        require(len(manifest)<=1024*1024,"AAR manifest too large")
        m=ET.fromstring(manifest)
        ns="{http://schemas.android.com/apk/res/android}"
        perms={e.get(ns+"name") for e in m.findall("uses-permission")}
        require("android.permission.RECORD_AUDIO" in perms and "android.permission.INTERNET" in perms,"required SIP permissions absent")
        require(not any("CAMERA" in (n or "") for n in perms),"video permission in source-built voice-only AAR")
        require(not any(m.findall(".//"+tag) for tag in ("activity","activity-alias","service","receiver","provider")),"unexpected component in SDK manifest")
        require(catalog["proguard.txt"].file_size>0,"empty consumer ProGuard rules")
    with aar.open("rb") as f:
        digest=hashlib.sha256()
        for chunk in iter(lambda:f.read(1024*1024),b""):digest.update(chunk)
    result={"schema":1,"origin":"verified local source-built AAR against exact staged installed outputs","upstream_version":"5.5.52","coordinate":"com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1","aar_sha256":digest.hexdigest(),"aar_size":aar.stat().st_size,"stage_provenance_sha256":sha(stageproof.read_bytes()),"abis":sorted(expected),"complete_abi_set":expected==FULL,"runtime_dependencies":[":".join(x) for x in RUNTIME],"optional_compile_only":OPTIONAL_COMPILE_ONLY,"assets":expected_assets,"native":proof["native"],"native_build_flags":proof["native_build_flags"],"android_runtime_verified":False,"source_package_complete":False,"public_release_approved":False}
    if proof.get("optional_audio_profile"):
        result["optional_audio_profile"]=proof["optional_audio_profile"]
        result["optional_audio_stage_sha256"]=proof["optional_audio_stage_sha256"]
    return result
def local_maven(aar,out,proof):
    require(proof["complete_abi_set"],"one-ABI engineering AAR cannot occupy full-ABI Maven coordinate")
    require(not out.exists() and out.parent.is_dir(),"fresh local Maven output required")
    with tempfile.TemporaryDirectory(dir=out.parent,prefix=".local-maven-") as t:
        root=pathlib.Path(t)/"repo"
        dest=root/"com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1";dest.mkdir(parents=True)
        stem="linphone-sdk-android-5.5.52-dlp.1"
        digest=hashlib.sha256();n=0
        with aar.open("rb") as i,(dest/(stem+".aar")).open("xb") as o:
            while chunk:=i.read(1024*1024):
                o.write(chunk);digest.update(chunk);n+=len(chunk)
        require(n==proof["aar_size"] and digest.hexdigest()==proof["aar_sha256"],"AAR changed after verification")
        # Explicit metadata, no remote publication, no vendor fallback.
        pom=ET.Element("project",{"xmlns":"http://maven.apache.org/POM/4.0.0"})
        def val(p,k,v):ET.SubElement(p,k).text=v
        for k,v in {"modelVersion":"4.0.0","groupId":"com.darkline.thirdparty","artifactId":"linphone-sdk-android","version":"5.5.52-dlp.1","packaging":"aar","name":"DarkLine source-built Linphone engineering SDK","description":"Local verified voice-only source build; not official vendor AAR or release approval"}.items():val(pom,k,v)
        licenses=ET.SubElement(pom,"licenses");lic=ET.SubElement(licenses,"license")
        val(lic,"name","GNU Affero General Public License v3 with component-specific licenses");val(lic,"url","https://www.gnu.org/licenses/agpl-3.0.html")
        deps=ET.SubElement(pom,"dependencies")
        for g,a,v in RUNTIME:
            d=ET.SubElement(deps,"dependency")
            for k,x in (("groupId",g),("artifactId",a),("version",v),("scope","runtime")):val(d,k,x)
            if g in ("androidx.media","androidx.core"):val(d,"type","aar")
        ET.indent(pom)
        pom_bytes=ET.tostring(pom,encoding="utf-8",xml_declaration=True)
        (dest/(stem+".pom")).write_bytes(pom_bytes)
        (dest/(stem+".pom.sha256")).write_text(sha(pom_bytes)+"\n")
        (dest/(stem+".aar.sha256")).write_text(proof["aar_sha256"]+"\n")
        (root/"sdk-build-provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
        root.rename(out)
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--aar",type=pathlib.Path,required=True);p.add_argument("--stage-provenance",type=pathlib.Path,required=True);p.add_argument("--proof",type=pathlib.Path,required=True);p.add_argument("--local-maven",type=pathlib.Path)
    a=p.parse_args(); require(not a.proof.exists(),"fresh proof destination required")
    proof=verify(a.aar,a.stage_provenance)
    if a.local_maven:local_maven(a.aar,a.local_maven,proof)
    with a.proof.open("x") as f:json.dump(proof,f,indent=2);f.write("\n")
    print(json.dumps({"aar_sha256":proof["aar_sha256"],"abis":proof["abis"],"complete_abi_set":proof["complete_abi_set"],"public_release_approved":False}))
if __name__=="__main__":main()
