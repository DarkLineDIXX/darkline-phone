#!/usr/bin/env python3
"""Actually rebuild the deterministic current source candidate offline (no SIP SDK)."""
import argparse, json, hashlib, os, re, subprocess, tarfile, tempfile
from pathlib import Path
import sdk_reuse as history
from lean_apk import metadata,payload,badging,load_toolchain
from lean_source import read_history,selected_runtime,json_bytes,write

def need(ok,msg):
    if not ok:raise ValueError(msg)
def clean(source_candidate,history_path,checkout,tools,primary,output):
    preview=history.strict_json((source_candidate/"SOURCE-REVIEW-PREVIEW.json").read_bytes())
    commit=preview["app_commit"];need(re.fullmatch(r"[a-f0-9]{40}",commit),"exact source")
    bundle=source_candidate/"DarkLine-Phone-1.1.0-corresponding-source-CANDIDATE.tar.gz"
    history.check_file(bundle,preview["source_archive"],"current candidate")
    sig=history.strict_json((source_candidate/"RELEASE-RUNTIME-SIGNATURE.json").read_bytes())
    inv=history.strict_json((source_candidate/"RELEASE-SOURCE-INVENTORY.json").read_bytes())
    need(sig["app_commit"]==inv["app_commit"]==commit,"source manifest binding")
    entries={e["path"]:e for e in inv["files"]};need(len(entries)==len(inv["files"]),"duplicate source inventory")
    native=history.strict_json((source_candidate/"native-origin-proof.json").read_bytes())["native_origins"]
    prior,rows,_=payload(primary,native)
    need(prior==preview["current_unsigned"],"primary unsigned APK changed")
    with tempfile.TemporaryDirectory(prefix="darkline-lean-clean-") as private:
        base=Path(private);seen=set()
        with tarfile.open(bundle,"r:gz") as t:
            for m in t:
                history.safe_tar_member(m)
                need(m.name not in seen,"duplicate source archive path");seen.add(m.name)
                raw=t.extractfile(m).read()
                if m.name in entries:
                    e=entries[m.name];need(len(raw)==e["size"] and m.mode==e["mode"] and history.sha(raw)==e["sha256"],"source member mismatch")
                    if m.name.startswith("app/"):
                        dest=base.joinpath(*history.safe_path(m.name).parts);dest.parent.mkdir(parents=True,exist_ok=True);write(dest,raw);dest.chmod(m.mode)
                else:
                    need(m.name in preview["metadata_sha256"] and history.sha(raw)==preview["metadata_sha256"][m.name],"source archive metadata mismatch")
        need(seen==set(entries)|set(preview["metadata_sha256"]),"source archive exact member set")
        wrapper=checkout/"gradle/wrapper/gradle-wrapper.jar"
        data=wrapper.read_bytes();need(hashlib.sha1(b"blob "+str(len(data)).encode()+b"\0"+data).hexdigest()=="b1b8ef56b44f16b14dc800fa8103a6d89abb526f","exact validated wrapper bytes")
        root=base/"app";write(root/"gradle/wrapper/gradle-wrapper.jar",data)
        cmd=["bash","gradlew","--offline","--no-daemon"]
        subprocess.run(cmd+[":app:assembleRelease"],cwd=root,check=True,timeout=1200)
        raw=base/"actual-clean-inventory.json"
        subprocess.run(cmd+["--no-configuration-cache","-I","scripts/release11/lean-runtime-inventory.init.gradle","-PdarklineRuntimeInventoryFile="+str(raw),":app:darklineResolvedRuntimeInventory"],cwd=root,check=True,timeout=300)
        new=metadata(root/"app/build/outputs/apk/release/output-metadata.json")
        _,old,hlock,index,_=read_history(history_path)
        current,paths,expected,_=selected_runtime(history.strict_json(raw.read_bytes()),old,index,new,commit)
        need(current==sig and expected==native,"offline clean runtime graph differs")
        rebuilt,newrows,newnative=payload(new,native)
        need(rows==newrows and newnative==native,"offline archive-only APK payload differs")
        tool=load_toolchain(checkout)
        badging(tool.tool_output("actual clean universal APK badging",[tools/"aapt2","dump","badging",new]))
    result={"schema":"darkline-1.1-lean-clean-rebuild-proof-v1","app_commit":commit,"source_archive":preview["source_archive"],
            "primary_unsigned":prior,"clean_unsigned":rebuilt,"actual_archive_only_offline_build":True,
            "exact_zip_entry_payload_reproduced":True,"exact_runtime_graph_and_selected_bytes_reproduced":True,
            "byte_identical_apk":prior==rebuilt,"native_sdk_compiled_or_reused":False,"public_release_approved":False}
    write(output,json_bytes(result));print("Actual clean offline lean APK payload reproduced. Full byte identity:",result["byte_identical_apk"])
if __name__=="__main__":
    a=argparse.ArgumentParser()
    for p in ("candidate","history","checkout","tools","primary","output"):a.add_argument("--"+p,type=Path,required=True)
    x=a.parse_args();clean(x.candidate,x.history,x.checkout,x.tools,x.primary,x.output)
