#!/usr/bin/env python3
"""Actually rebuild the deterministic current source candidate offline (no SIP SDK)."""
import argparse, json, hashlib, os, re, subprocess, tarfile, tempfile
from pathlib import Path
import sdk_reuse as history
from lean_apk import metadata,payload,badging,load_toolchain,require_no_generated_vcs
from lean_source import read_history,selected_runtime,json_bytes,write
from release_profile import VERSION, VERSION_CODE, CANDIDATE_ARCHIVE

def need(ok,msg):
    if not ok:raise ValueError(msg)
def payload_differences(primary,rebuilt):
    """Bounded exact entry identities only; no binary data or private paths."""
    def safe(n):
        if len(n)<=240 and re.fullmatch(r"[A-Za-z0-9._+/@$=~-]+",n):return n
        return "entry-name-sha256:"+history.sha(n.encode())
    union=set(primary)|set(rebuilt)
    changes=[n for n in sorted(union) if primary.get(n)!=rebuilt.get(n)]
    rows=[{"entry":safe(n),"primary":primary.get(n),"clean":rebuilt.get(n)} for n in changes[:256]]
    changed=set(changes)
    def groups(pred):return all(n not in changed for n in union if pred(n))
    return {"changed_entries_total":len(changes),"listed_entries":rows,"entry_list_truncated":len(changes)>256,
            "same_dex":groups(lambda n:bool(re.fullmatch(r"classes(?:[0-9]+)?\.dex",n))),
            "same_native":groups(lambda n:n.startswith("lib/")),
            "same_runtime_assets":groups(lambda n:n.startswith("assets/")),
            "same_manifest":groups(lambda n:n=="AndroidManifest.xml"),
            "same_resource_table":groups(lambda n:n=="resources.arsc"),
            "same_resource_entries":groups(lambda n:n.startswith("res/"))}
def resource_structure(tools,apk):
    # Compare digests of aapt2 generated resource text only, never print raw values.
    args=[str(tools/"aapt2"),"dump","resources",str(apk)]
    run=subprocess.run(args,capture_output=True,timeout=90)
    if run.returncode or len(run.stdout)>16_000_000:return {"available":False,"exit_status":run.returncode}
    return {"available":True,"sha256":history.sha(run.stdout),"size":len(run.stdout)}

def clean(source_candidate,history_path,checkout,tools,primary,output):
    preview=history.strict_json((source_candidate/"SOURCE-REVIEW-PREVIEW.json").read_bytes())
    commit=preview["app_commit"];need(re.fullmatch(r"[a-f0-9]{40}",commit),"exact source")
    bundle=source_candidate/CANDIDATE_ARCHIVE
    history.check_file(bundle,preview["source_archive"],"current candidate")
    sig=history.strict_json((source_candidate/"RELEASE-RUNTIME-SIGNATURE.json").read_bytes())
    inv=history.strict_json((source_candidate/"RELEASE-SOURCE-INVENTORY.json").read_bytes())
    need(sig["app_commit"]==inv["app_commit"]==commit,"source manifest binding")
    entries={e["path"]:e for e in inv["files"]};need(len(entries)==len(inv["files"]),"duplicate source inventory")
    native=history.strict_json((source_candidate/"native-origin-proof.json").read_bytes())["native_origins"]
    prior,rows,_=payload(primary,native)
    require_no_generated_vcs(rows)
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
        require_no_generated_vcs(newrows)
        if rows!=newrows or newnative!=native:
            diff=payload_differences(rows,newrows)
            detail={"schema":"darkline-1.1-lean-clean-payload-difference-v1","source_commit":commit,
                    "source_archive":preview["source_archive"],"primary_unsigned":prior,"clean_unsigned":rebuilt,
                    "exact_offline_runtime_graph_and_selected_bytes_matched":True,"wrapper_git_blob":"b1b8ef56b44f16b14dc800fa8103a6d89abb526f",
                    **diff,"public_release_approved":False}
            if not diff["same_resource_table"]:
                detail["primary_aapt2_resource_structure"]=resource_structure(tools,primary)
                detail["clean_aapt2_resource_structure"]=resource_structure(tools,new)
            write(output.with_name("clean-rebuild-difference.json"),json_bytes(detail))
            print("Actual clean payload differences:",diff["changed_entries_total"],json.dumps(diff["listed_entries"][:40],sort_keys=True))
            raise ValueError("offline archive-only APK payload differs; exact mismatch report retained")
        need(newnative==native,"offline native payload differs")
        tool=load_toolchain(checkout)
        badging(tool.tool_output("actual clean universal APK badging",[tools/"aapt2","dump","badging",new]))
    result={"schema":"darkline-1.1-lean-clean-rebuild-proof-v1","release_version":VERSION,"release_version_code":VERSION_CODE,"app_commit":commit,"source_archive":preview["source_archive"],
            "primary_unsigned":prior,"clean_unsigned":rebuilt,"actual_archive_only_offline_build":True,
            "exact_zip_entry_payload_reproduced":True,"generated_vcs_metadata_absent_in_both":True,"exact_runtime_graph_and_selected_bytes_reproduced":True,
            "byte_identical_apk":prior==rebuilt,"native_sdk_compiled_or_reused":False,"public_release_approved":False}
    write(output,json_bytes(result));print("Actual clean offline lean APK payload reproduced. Full byte identity:",result["byte_identical_apk"])
if __name__=="__main__":
    a=argparse.ArgumentParser()
    for p in ("candidate","history","checkout","tools","primary","output"):a.add_argument("--"+p,type=Path,required=True)
    x=a.parse_args();clean(x.candidate,x.history,x.checkout,x.tools,x.primary,x.output)
