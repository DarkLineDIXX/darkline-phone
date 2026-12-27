#!/usr/bin/env python3
"""Fail-closed unpacking of the exact previously verified engineering source archive.
No release approval; no binary assets; only exact tracked Gradle tool exception.
"""
import argparse, hashlib, io, json, os, pathlib, re, stat, subprocess, tarfile, zipfile

SRC=OUTER=ARM_OUTER=ARM_RUN=ARM_HEAD=SOURCE_RUN=SOURCE_ARTIFACT=None
SOURCE_ARCHIVE="DarkLine-Phone-1.0.0-engineering-source.tar.gz"
MANIFEST="SOURCE-CANDIDATE-MANIFEST.json"
NOTICE="THIRD_PARTY_NOTICES-CANDIDATE.txt"
SUMS="SOURCE-CANDIDATE-SHA256SUMS"
WRAPPER="gradle/wrapper/gradle-wrapper.jar"
WRAPPER_BLOB="b1b8ef56b44f16b14dc800fa8103a6d89abb526f"
MAX_FILE=100_000_000; MAX_TOTAL=300_000_000
MAX_ARCHIVE=90_000_000
FORBIDDEN={".wav",".mp3",".ogg",".flac",".aac",".amr",".m4a",".wma",".mid",".midi",".mp4",".mkv",".webm",".mov",".avi",".mpg",".png",".jpg",".jpeg",".gif",".webp",".bmp",".ico",".bin",".pth",".pt",".onnx",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".class",".belr",".blr",".jks",".keystore",".p12",".pfx",".key"}
SECRET={".env","local.properties","key.properties","keystore.properties","google-services.json",".git"}

def need(cond,msg):
    if not cond: raise ValueError(msg)

def digest(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()

def sha(b):return hashlib.sha256(b).hexdigest()
def blob(b):return hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()
def safe(n):
    p=pathlib.PurePosixPath(n)
    need(bool(n) and not p.is_absolute() and ".." not in p.parts and p.as_posix()==n and "\\" not in n and not any(ord(c)<32 for c in n),"unsafe path "+repr(n))
    need(not any(s.lower() in SECRET for s in p.parts) and p.suffix.lower() not in FORBIDDEN,"forbidden path "+n)
    return p

def text(n,b):
    need(len(b)<=MAX_FILE and b"\0" not in b and not b.startswith(b"version https://git-lfs.github.com/spec/"),"opaque/binary source "+n)
    b.decode("utf-8")
    need(not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$",b),"private key "+n)
    return b

def fresh(root):
    need(not root.exists(),"not a fresh extraction directory")
    root.mkdir(parents=True)

def put(root,n,b,mode=0o644):
    p=root/safe(n);p.parent.mkdir(parents=True,exist_ok=True)
    with p.open("xb") as f:f.write(b)
    p.chmod(mode)

def unique_json(b):
    def pairs(v):
        d={}
        for k,x in v:
            need(k not in d,"duplicate JSON key "+k);d[k]=x
        return d
    return json.loads(b,object_pairs_hook=pairs)

def zip_exact(p,wanted,digest_expected,limit):
    need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=MAX_ARCHIVE,"invalid artifact")
    need(digest(p)==digest_expected,"outer artifact SHA-256 mismatch")
    with zipfile.ZipFile(p) as z:
        infos=z.infolist();need(len(infos)==len(wanted) and {i.filename for i in infos}==wanted,"unexpected/duplicate ZIP member")
        total=0;result={}
        for i in infos:
            mode=(i.external_attr>>16)&0xffff
            need(not i.is_dir() and stat.S_IFMT(mode) in (0,stat.S_IFREG) and not i.flag_bits&1,"nonregular/encrypted ZIP member "+i.filename)
            need(0<i.file_size<=limit,"ZIP member size "+i.filename);total+=i.file_size
            need(total<=MAX_TOTAL,"ZIP expansion bound")
            with z.open(i) as stream:b=stream.read(i.file_size+1)
            need(len(b)==i.file_size,"ZIP member size mismatch")
            result[i.filename]=b
    return result

def git(ref,*args):
    return subprocess.run(["git","-C",str(ref),*args],check=True,capture_output=True,timeout=120,
        env={**os.environ,"GIT_NO_LAZY_FETCH":"1","GIT_CONFIG_COUNT":"1","GIT_CONFIG_KEY_0":"protocol.allow","GIT_CONFIG_VALUE_0":"never"}).stdout

def inspect_source(source_zip):
    """Read only the manifest-identified original prerequisite JSON before ARM lookup."""
    z=zip_exact(source_zip,{SOURCE_ARCHIVE,MANIFEST,NOTICE,SUMS},OUTER,MAX_FILE)
    checks={}
    for line in text(SUMS,z[SUMS]).decode().splitlines():
        m=re.fullmatch(r"([0-9a-f]{64})  (.+)",line);need(m and m[2] not in checks,"bad/duplicate inner checksum");checks[m[2]]=m[1]
    need(set(checks)=={SOURCE_ARCHIVE,MANIFEST,NOTICE} and all(sha(z[n])==h for n,h in checks.items()),"source archive inner checksums differ")
    manifest=unique_json(text(MANIFEST,z[MANIFEST]))
    need(manifest["schema"]=="darkline-corresponding-source-candidate-v1" and manifest["app_commit"]==SRC,"unexpected source manifest revision")
    for k in ("native_4abi_aar_chain_verified","archived_source_only_stage_reproduced","same_source_debug_emulator_evidence_included","actual_resolved_runtime_metadata_and_notice_texts_included"):need(manifest[k] is True,"engineering source proof incomplete")
    for k in ("source_package_complete","notices_complete","public_release_approved","clean_archive_rebuild_verified","signed_release_runtime_verified","physical_device_runtime_verified"):need(manifest[k] is False,"engineering source proof overclaims")
    prior_name="evidence/prerequisite-runs.json";wanted=set(manifest["files"])|{MANIFEST};seen=set();total=0;prior=None
    need(len(wanted)<=12000 and prior_name in wanted,"invalid manifest scope")
    with tarfile.open(fileobj=io.BytesIO(z[SOURCE_ARCHIVE]),mode="r:gz") as t:
        for member in t:
            n=member.name;safe(n)
            need(n in wanted and n not in seen and member.isreg() and not member.issparse(),"unexpected archive member")
            seen.add(n);total+=member.size;need(0<=member.size<=MAX_FILE and total<=MAX_TOTAL,"archive size bound")
            if n==prior_name:
                e=manifest["files"][n];need(0<member.size<=65536 and member.size==e["size"] and member.mode==int(e["mode"],8),"invalid prerequisite member")
                with t.extractfile(member) as f:b=f.read(member.size+1)
                need(len(b)==member.size and sha(b)==e["sha256"],"prerequisite member hash")
                prior=unique_json(text(n,b))
    need(seen==wanted and prior is not None,"source archive inventory incomplete")
    need(prior["source_sha"]==SRC and prior["actual_native_install_attested"] is True,"source prerequisite mismatch")
    for k in ("source_cache_run_id","native_run_id","native_run_attempt"):need(type(prior[k]) is str and re.fullmatch(r"[1-9][0-9]*",prior[k]),"invalid prerequisite ID "+k)
    need(re.fullmatch(r"[0-9a-f]{40}",prior["native_workflow_head_sha"]) and re.fullmatch(r"[0-9a-f]{64}",prior["attestation_sha256"]),"invalid prerequisite identity")
    return prior

def unpack(source_zip,out,reference):
    z=zip_exact(source_zip,{SOURCE_ARCHIVE,MANIFEST,NOTICE,SUMS},OUTER,MAX_FILE)
    checks={}
    for line in text(SUMS,z[SUMS]).decode().splitlines():
        m=re.fullmatch(r"([0-9a-f]{64})  (.+)",line);need(m and m[2] not in checks,"bad/duplicate inner checksum");checks[m[2]]=m[1]
    need(set(checks)=={SOURCE_ARCHIVE,MANIFEST,NOTICE},"unexpected inner checksums")
    need(all(sha(z[n])==h for n,h in checks.items()),"inner source manifest/notice/archive checksum mismatch")
    manifest=unique_json(text(MANIFEST,z[MANIFEST]))
    need(manifest["schema"]=="darkline-corresponding-source-candidate-v1" and manifest["app_commit"]==SRC,"wrong source archive revision")
    for key in ("native_4abi_aar_chain_verified","archived_source_only_stage_reproduced","same_source_debug_emulator_evidence_included","actual_resolved_runtime_metadata_and_notice_texts_included"):need(manifest[key] is True,"missing historical evidence "+key)
    for key in ("source_package_complete","notices_complete","public_release_approved","clean_archive_rebuild_verified","signed_release_runtime_verified","physical_device_runtime_verified"):need(manifest[key] is False,"invalid archive scope "+key)
    files=manifest["files"];need(MANIFEST not in files and NOTICE in files,"unexpected manifest self-inclusion")
    wanted=set(files)|{MANIFEST};need(len(wanted)<=12000,"manifest count bound")
    fresh(out);archive=out/"verified-source.tar.gz"
    with archive.open("xb") as f:f.write(z[SOURCE_ARCHIVE])
    payload=out/"payload";fresh(payload)
    total=0;seen=set()
    with tarfile.open(archive,"r:gz") as t:
        for item in t:
            n=item.name;safe(n)
            need(n in wanted and n not in seen and item.isreg() and not item.issparse(),"unexpected/duplicate/nonregular tar member "+n)
            need(0<=item.size<=MAX_FILE,"tar entry size "+n);total+=item.size;need(total<=MAX_TOTAL,"tar expansion bound")
            with t.extractfile(item) as s:b=s.read(item.size+1)
            need(len(b)==item.size,"tar member size differs "+n);text(n,b)
            if n==MANIFEST:
                need(b==z[MANIFEST] and item.mode==0o644,"inner manifest differs")
            else:
                e=files[n];mode=int(e["mode"],8)
                need(mode in (0o644,0o755) and item.mode==mode and e["size"]==len(b) and e["sha256"]==sha(b),"manifest member identity differs "+n)
                need(n.startswith(("app-src/","native-cache/","evidence/")) or n==NOTICE,"unexpected archive prefix "+n)
            if n==NOTICE:need(b==z[NOTICE],"inner notice differs")
            put(payload,n,b,item.mode);seen.add(n)
    need(seen==wanted,"missing tar manifest members")
    archive.unlink()
    # App code comes from the archive, not a second checkout. Compare Git object
    # identities and modes; checkout stays separate and is only metadata/tool.
    need(git(reference,"rev-parse","HEAD").decode().strip()==SRC,"reference checkout differs")
    app=payload/"app-src";expected={};absent=manifest["omitted_general_purpose_binary_tools"]
    need(len(absent)==1 and absent[0]["path"]==WRAPPER and absent[0]["git_blob_sha"]==WRAPPER_BLOB,"unexpected omitted tool")
    for line in git(reference,"ls-tree","-r","-z",SRC).split(b"\0"):
        if not line:continue
        ident,raw=line.split(b"\t",1);mode,typ,oid=ident.decode().split();rel=raw.decode("utf-8")
        need(typ=="blob" and mode in ("100644","100755"),"nonregular tracked file")
        if rel==WRAPPER:
            need(oid==WRAPPER_BLOB and mode=="100644","wrapper tree identity differs")
            continue
        safe(rel);expected[rel]=(oid,mode)
    actual={str(p.relative_to(app)) for p in app.rglob("*") if p.is_file()}
    need(actual==set(expected),"app archive Git file set differs")
    for rel,(oid,mode) in expected.items():
        f=app/rel;b=f.read_bytes()
        need(blob(b)==oid and stat.S_IMODE(f.stat().st_mode)==int(mode[-3:],8),"app archive differs from exact Git tree "+rel)
        need(files["app-src/"+rel]["origin"]=="app git "+SRC+" "+oid,"app origin differs "+rel)
    # General-purpose official Gradle wrapper only; never copy other binaries.
    jar=git(reference,"cat-file","blob",WRAPPER_BLOB)
    need(blob(jar)==WRAPPER_BLOB and jar.startswith(b"PK\x03\x04"),"wrapper blob identity differs")
    target=app/WRAPPER;need(not target.exists() and target.parent.is_dir(),"unexpected wrapper placement")
    with target.open("xb") as f:f.write(jar)
    target.chmod(0o644)
    # Native cache remains extracted bytes; rename exactly one directory for
    # the pinned engineering scripts, not the old cache artifact.
    (payload/"native-cache").rename(app/"reviewed-source-cache")
    return manifest,app,payload,checks[SOURCE_ARCHIVE],checks[MANIFEST]

def arm_unpack(archive,app,payload,manifest,inner_digest,manifest_digest):
    names={"native-install-attestation.json","darkline-assembly-provenance.json","darkline-grammar-provenance.json","darkline-optional-audio-provenance.json","optional-audio-native-attestation.json","darkline-aar-stage-provenance.json","CMakeCache.txt","install_manifest.txt","native-build.log"}
    z=zip_exact(archive,names,ARM_OUTER,64*1024*1024)
    marker=unique_json(text("native-install-attestation.json",z["native-install-attestation.json"]))
    need(marker["schema"]==2 and marker["source_sha"]==SRC and marker["native_run_id"]==ARM_RUN and marker["optional_audio_profile"]=="all" and marker["abi"]=="arm64-v8a" and marker["install_completed"] is True and marker["engineering_arm64_stage_verified"] is True,"wrong ARM prior receipt")
    need(marker["source_package_complete"] is False and marker["public_release_approved"] is False and marker["android_runtime_verified"] is False,"incorrect ARM prior scope")
    need(set(marker["files"])==names-{"native-install-attestation.json"},"unexpected ARM marker files")
    for n,e in marker["files"].items():
        need(len(z[n])==e["size"] and sha(z[n])==e["sha256"],"ARM prior text receipt differs "+n)
    old=unique_json((payload/"evidence/prerequisite-runs.json").read_bytes())
    need(old["source_sha"]==SRC and old["source_cache_run_id"]==marker["source_cache_run_id"] and old["native_run_id"]==ARM_RUN and old["native_run_attempt"]==marker["native_run_attempt"] and old["attestation_sha256"]==sha(z["native-install-attestation.json"]) and old["actual_native_install_attested"] is True,"archive does not bind prior ARM marker")
    need(old["native_workflow_head_sha"]==ARM_HEAD,"ARM trigger revision differs")
    for n in ("darkline-assembly-provenance.json","darkline-grammar-provenance.json","darkline-optional-audio-provenance.json"):
        need((payload/"evidence"/n).read_bytes()==z[n],"archive source differs from prior ARM receipt "+n)
    p=app/"arm64-prior-report";fresh(p)
    for n,b in z.items():put(p,n,text(n,b))
    reports=app/"engineering-reports";fresh(reports)
    put(reports,"prerequisite-runs.json",(payload/"evidence/prerequisite-runs.json").read_bytes())
    put(reports,"native-install-attestation.json",z["native-install-attestation.json"])
    proof={"scope":"clean source archive input verification, engineering only","app_commit":SRC,"source_archive_run_id":SOURCE_RUN,"source_artifact_id":SOURCE_ARTIFACT,"archive_zip_sha256":OUTER,"archive_inner_sha256":inner_digest,"archive_manifest_sha256":manifest_digest,"archive_notice_sha256":manifest["files"][NOTICE]["sha256"],"archive_manifest_files":len(manifest["files"]),"exact_app_git_tree_verified":True,"wrapper_git_blob_sha":WRAPPER_BLOB,"arm64_original_run_id":ARM_RUN,"arm64_original_zip_sha256":ARM_OUTER,"original_aar_sha256":manifest["sdk_aar_sha256"],"source_package_complete":False,"notices_complete":False,"public_release_approved":False}
    put(reports,"clean-archive-input.json",(json.dumps(proof,indent=2)+"\n").encode())
    return marker

def main():
    global SRC,OUTER,ARM_OUTER,ARM_RUN,ARM_HEAD,SOURCE_RUN,SOURCE_ARTIFACT
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--inspect-source",action="store_true")
    for k in ("source-zip","arm-zip","out","reference"):p.add_argument("--"+k,type=pathlib.Path,required=k=="source-zip")
    for k in ("source-commit","source-zip-sha256","source-archive-run","source-artifact-id","arm-zip-sha256","arm-run","arm-trigger-head"):p.add_argument("--"+k,required=k in ("source-commit","source-zip-sha256","source-archive-run","source-artifact-id"))
    a=p.parse_args();SRC=a.source_commit;OUTER=a.source_zip_sha256;SOURCE_RUN=a.source_archive_run;SOURCE_ARTIFACT=a.source_artifact_id
    need(re.fullmatch(r"[0-9a-f]{40}",SRC) and re.fullmatch(r"[0-9a-f]{64}",OUTER),"invalid source identity")
    need(all(re.fullmatch(r"[1-9][0-9]*",v) for v in (SOURCE_RUN,SOURCE_ARTIFACT)),"invalid source artifact/run ID")
    if a.inspect_source:
        print(json.dumps(inspect_source(a.source_zip),sort_keys=True));return
    need(all((a.arm_zip,a.out,a.reference,a.arm_zip_sha256,a.arm_run,a.arm_trigger_head)),"full verified extraction inputs required")
    ARM_OUTER=a.arm_zip_sha256;ARM_RUN=a.arm_run;ARM_HEAD=a.arm_trigger_head
    need(re.fullmatch(r"[0-9a-f]{64}",ARM_OUTER) and re.fullmatch(r"[1-9][0-9]*",ARM_RUN) and re.fullmatch(r"[0-9a-f]{40}",ARM_HEAD),"invalid ARM identity")
    m,app,payload,inner_digest,manifest_digest=unpack(a.source_zip,a.out,a.reference)
    marker=arm_unpack(a.arm_zip,app,payload,m,inner_digest,manifest_digest)
    with open(os.environ["GITHUB_ENV"],"a") as f:
        for k,v in (("SOURCE_SHA",SRC),("SOURCE_RUN_ID",marker["source_cache_run_id"]),("ARM_RUN_ID",ARM_RUN),("ARM_ATTEMPT",marker["native_run_attempt"]),("ARM_TRIGGER_HEAD",ARM_HEAD)):
            need(re.fullmatch("[a-zA-Z0-9_]+",str(v)),"unsafe environment receipt");f.write(f"{k}={v}\n")
    print("Verified archive sources, exact app Git tree, Gradle wrapper and prior ARM64 receipts; no release approval.")
if __name__=="__main__":main()
