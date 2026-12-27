#!/usr/bin/env python3
"""Create text-only success attestation for an actual maintained-Opus ARM64
install with exact optional audio source and link proof. No binaries or release. Old pilot input skips."""
import argparse, hashlib, json, pathlib, re, shutil, subprocess, sys, tempfile

RECEIPTS=("darkline-assembly-provenance.json","darkline-grammar-provenance.json","darkline-optional-audio-provenance.json")
AUDIO_PROOF="optional-audio-native-attestation.json"
BUILD_REPORTS=("CMakeCache.txt","install_manifest.txt","native-build.log")
STAGE_PROOF="darkline-aar-stage-provenance.json"
MARKER="native-install-attestation.json"

def require(ok,msg):
    if not ok:raise ValueError(msg)
def file_hash(p):
    require(p.is_file() and not p.is_symlink() and p.stat().st_size>0,"missing ordinary report: "+str(p))
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def read_json(p):
    return json.loads(p.read_text())
def attest(a):
    checkout=a.checkout.resolve();src=a.source.resolve();build=a.build.resolve();install=a.install.resolve();out=a.output.resolve()
    commit=subprocess.run(["git","-C",str(checkout),"rev-parse","HEAD"],capture_output=True,text=True,check=True,timeout=20).stdout.strip()
    require(re.fullmatch(r"[0-9a-f]{40}",a.source_sha) and a.source_sha==commit,"native checkout differs from original source-cache run SHA")
    require(all(re.fullmatch(r"[1-9][0-9]*",x) for x in (a.source_run_id,a.native_run_id,a.native_run_attempt)),"invalid workflow run identity")
    assembly=read_json(src/RECEIPTS[0])
    opus={e["component"] for p,e in assembly["files"].items() if p.startswith("external/opus/")}
    if opus!={"opus-1.6.1"}:
        print("No full-ABI attestation: older or mixed Opus source.")
        return
    require("liblinphone/coreapi/help/doc/doxygen/provisioning_configuration_key.dox.in" in assembly["files"],"missing locked Java wrapper provisioning input")
    audio=read_json(src/RECEIPTS[2])
    require(set(audio["features"])=={"aaudio","rnnoise","webrtc"} and not audio["public_release_approved"],"Exact optional audio source stage absent")
    require(not out.exists() and out.parent.is_dir(),"attestation output must be fresh")
    reports={n:src/n for n in RECEIPTS}|{n:build/n for n in BUILD_REPORTS}
    for p in reports.values():file_hash(p)
    require("-- Installing:" in reports["native-build.log"].read_text(errors="replace") or "-- Up-to-date:" in reports["native-build.log"].read_text(errors="replace"),"no actual install output")
    prepare=pathlib.Path(__file__).resolve().parent/"prepare-local-aar.py"
    # Run the same real ELF/JNI, generated-wrapper, asset and install-prefix gate
    # before launching expensive additional ABIs. Temporary native stage stays local.
    with tempfile.TemporaryDirectory(dir=out.parent,prefix=".arm64-attestation-") as tmp:
        work=pathlib.Path(tmp);stage=work/"stage";result=work/"reports";result.mkdir()
        subprocess.run([sys.executable,"-B",str(prepare),"--engineering-arm64","--source",str(src),
                        "--ndk",str(a.ndk.resolve()),"--output",str(stage),
                        "--install","arm64-v8a="+str(install),
                        "--install-manifest","arm64-v8a="+str(build/"install_manifest.txt"),
                        "--build-cache","arm64-v8a="+str(build/"CMakeCache.txt")],check=True,timeout=600)
        subprocess.run([sys.executable,"-B",str(prepare.with_name("attest-optional-audio.py")),"--profile","all","--abi","arm64-v8a",
                        "--source",str(src),"--build",str(build),"--install",str(install),"--ndk",str(a.ndk.resolve()),
                        "--source-sha",commit,"--source-run-id",a.source_run_id,"--output",str(work/AUDIO_PROOF)],check=True,timeout=600)
        audioproof=read_json(work/AUDIO_PROOF)
        stageproof=read_json(stage/STAGE_PROOF)
        require(stageproof["abis"]==["arm64-v8a"] and not stageproof["complete_abi_set"] and not stageproof["public_release_approved"],"not an ARM64 engineering proof")
        info=stageproof["native"]["arm64-v8a"]["liblinphone.so"]
        require(info["machine"]=="AArch64" and info["class"]=="ELF64","wrong installed native ABI")
        require(stageproof["optional_audio_profile"]=="all" and stageproof["optional_audio_stage_sha256"]==file_hash(src/RECEIPTS[2]),"AAR source overlay identity mismatch")
        for name,e in audioproof["installed_libraries"].items():
            require(stageproof["native"]["arm64-v8a"][name]["sha256"]==e["sha256"],"Actual AAR/audio native install differs "+name)
        source=reports|{STAGE_PROOF:stage/STAGE_PROOF,AUDIO_PROOF:work/AUDIO_PROOF}
        hashes={}
        for name,p in source.items():
            original=file_hash(p);shutil.copyfile(p,result/name)
            require(file_hash(result/name)==original,"artifact receipt copy changed "+name)
            hashes[name]={"size":(result/name).stat().st_size,"sha256":original}
        marker={"schema":2,"scope":"actual ARM64 native install and staging checks; engineering only",
                "source_sha":commit,"source_cache_run_id":a.source_run_id,"native_run_id":a.native_run_id,
                "native_run_attempt":a.native_run_attempt,"abi":"arm64-v8a","maintained_opus_component":"opus-1.6.1",
                "install_completed":True,"engineering_arm64_stage_verified":True,"optional_audio_profile":"all",
                "liblinphone_sha256":info["sha256"],"files":hashes,
                "android_runtime_verified":False,"source_package_complete":False,"public_release_approved":False}
        (result/MARKER).write_text(json.dumps(marker,indent=2)+"\n")
        result.rename(out)
    print("Verified maintained-Opus + optional audio ARM64 install attestation for "+commit)
def main():
    p=argparse.ArgumentParser(description=__doc__)
    for n in ("checkout","source","build","install","ndk","output"):p.add_argument("--"+n,type=pathlib.Path,required=True)
    for n in ("source-sha","source-run-id","native-run-id","native-run-attempt"):p.add_argument("--"+n,required=True)
    attest(p.parse_args())
if __name__=="__main__":main()
