#!/usr/bin/env python3
"""Build current no-SIP source/notice candidate from actual selected byte artifacts.
The pinned public 1.0 source archive is only historical reviewed source evidence,
not a runtime SDK, not an assertion of current native SDK or license approval.
"""
import argparse, collections, gzip, hashlib, importlib.util, io, json, re, subprocess, tarfile, tempfile, zipfile
from pathlib import Path, PurePosixPath
import sdk_reuse as history
from lean_apk import payload, GRAPHICS
from release_profile import VERSION, VERSION_CODE, CANDIDATE_ARCHIVE
from prepare_source11 import source_files, load_gate

def need(ok,label):
    if not ok:raise ValueError(label)
def json_bytes(x):return (json.dumps(x,sort_keys=True,indent=2)+"\n").encode()
def write(path,data): 
    with path.open("xb") as f:f.write(data)
def digest(path):return history.row(path)["sha256"]
def clean(s):
    need(isinstance(s,str) and len(s)<=4000 and not re.search(r"://[^/\s]+:[^/\s]+@|[?&](?:token|password|secret|api_key)=",s,re.I),"unreviewed metadata")
    return s
GAV=re.compile(r"[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+\Z")
def coord(row):
    x=row["coordinate"];need(GAV.fullmatch(x) and x==":".join(row[k] for k in ("group","name","version")),"exact selected coordinate");return x
def allowed(c):return not c.startswith(("org.linphone:","com.darkline.thirdparty:","com.google.firebase:","com.google.android.gms:"))
def read_history(archive):
    history.verify_archive(archive)
    with tarfile.open(archive,"r:gz") as t:
        def read(n):return t.extractfile(n).read()
        rows,doc=history.manifest_rows(read("RELEASE-SOURCE-INVENTORY.json"),history.MANIFEST_SHA,history.SOURCE,8807)
        old=history.strict_json(read("RELEASE-RUNTIME-SIGNATURE.json"))
        lock=history.strict_json(read("RELEASE-SOURCE-SUPPLEMENT-LOCK.json"))
        index=history.strict_json(read("app/docs/NOTICE-ORIGIN-INDEX.json"))
        notices=read("THIRD_PARTY_NOTICES.txt")
    need(old["app_commit"]==lock["app_commit"]==history.SOURCE and index["notice_file_sha256"]==history.NOTICES["sha256"] and
         lock["runtime_signature_sha256"]==history.RUNTIME_SIG_SHA,"exact historical runtime/source index")
    return rows,old,lock,index,notices
def original_blocks(raw,index):
    pattern=re.compile(br"(?m)^===== ORIGINAL TEXT SHA256 ([0-9a-f]{64}) \| ([0-9]+) bytes =====\n")
    expected={x["sha256"]:x["size"] for x in index["original_blocks"]}
    result={}
    for m in pattern.finditer(raw):
        h=m[1].decode();n=int(m[2]);mark=b"===== BEGIN ORIGINAL BYTES =====\n"
        start=raw.index(mark,m.end())+len(mark)
        payload=raw[start:start+n]
        need(h in expected and h not in result and n==expected[h] and len(payload)==n and history.sha(payload)==h and
             raw[start+n:].startswith(b"\n===== END ORIGINAL BYTES =====\n"),"exact original historical notice block")
        payload.decode("utf-8");result[h]=payload
    need(set(result)==set(expected) and len(result)==60,"complete historical original notice blocks")
    return result
def coverage_precheck(raw,old,commit):
    """Report every unreviewed selected coordinate and exact artifact identity,
    not only the first failure. No cache paths or arbitrary Gradle strings."""
    observed=set();artifacts=collections.defaultdict(set)
    need(len(raw["components"])<=512 and len(raw["artifacts"])<=512,"bounded resolved inventory")
    for item in raw["components"]:
        if item["type"]=="project":continue
        observed.add(coord(item))
    for a in raw["artifacts"]:
        c=coord(a);n=a["filename"];h=a["sha256"]
        need(bool(re.fullmatch(r"[A-Za-z0-9._+-]+\.(?:jar|aar)",n)) and len(n)<=200 and bool(re.fullmatch(r"[a-f0-9]{64}",h)),"safe artifact identity")
        artifacts[c].add(c+"/"+n+"/"+h)
    unreviewed_coords=sorted(c for c in observed if not allowed(c) or c not in old["components"])
    unreviewed_artifacts=sorted(a for ids in artifacts.values() for a in ids if a not in old["external_artifacts"])
    differing=[]
    for c in sorted(observed & set(old["components"])):
        expected=set(old["components"][c]["artifact_ids"]);actual=artifacts[c]
        if expected!=actual:
            differing.append({"coordinate":c,"unreviewed":sorted(actual-expected),"previous_only":sorted(expected-actual)})
    return {"schema":"darkline-1.1-lean-source-coverage-precheck-v1","source_commit":commit,"selected_component_count":len(observed),
            "selected_unique_artifact_count":sum(len(v) for v in artifacts.values()),"unknown_or_forbidden_selected_coordinates":unreviewed_coords,
            "unknown_selected_artifact_ids":unreviewed_artifacts,"changed_component_artifact_sets":differing,
            "actual_selected_byte_source_coverage_precheck_passed":not(unreviewed_coords or unreviewed_artifacts or differing),
            "public_release_approved":False}

def selected_runtime(raw,old,index,apk,commit):
    need(raw["schema"]==1 and raw["configuration"]=="releaseRuntimeClasspath","exact current Gradle runtime")
    home=Path(raw["gradleHome"]).resolve();need(home.is_dir(),"verified Gradle cache root")
    roots=[];components={};artifacts={};paths={};notices={};native={}
    for item in raw["components"]:
        if item["type"]=="project":
            roots.append(item["coordinate"]);continue
        c=coord(item);need(allowed(c) and c in old["components"] and c not in components,"unknown or forbidden selected dependency: "+c)
        components[c]={"coordinate":c,"group":item["group"],"name":item["name"],"version":item["version"],
                       "selectionReasons":sorted(clean(x) for x in item["selectionReasons"]),"artifact_ids":[]}
    need(set(roots)=={":app"},"unexpected project component")
    edges=[]
    for item in raw["dependencies"]:
        need(item["from"] in components or item["from"]==":app","missing dependency origin")
        need(item["to"] in components or item["to"]==":app","missing dependency destination")
        need(type(item["constraint"]) is bool,"dependency constraint type")
        edges.append({**{k:clean(item[k]) for k in ("from","requested","to")},"constraint":item["constraint"]})
    for a in raw["artifacts"]:
        c=coord(a);need(c in components and allowed(c),"unknown artifact coordinate")
        p=Path(a["path"]);resolved=p.resolve()
        need(p==resolved and resolved.is_relative_to(home) and p.is_file() and not p.is_symlink() and p.name==a["filename"] and p.suffix.lower() in {".jar",".aar"},"unexpected selected artifact path")
        aid=c+"/"+a["filename"]+"/"+a["sha256"]
        need(aid in old["external_artifacts"],"new unreviewed runtime artifact: "+c)
        before=old["external_artifacts"][aid]
        need(history.row(p)=={"size":a["size"],"sha256":a["sha256"]}=={"size":before["size"],"sha256":before["sha256"]},"actual selected artifact differs from reviewed source counterpart")
        observation={"variant":clean(a["variant"]),"attributes":{clean(k):clean(v) for k,v in a["attributes"].items()}}
        if aid in artifacts:
            artifacts[aid]["variant_observations"].append(observation)
            artifacts[aid]["resolution_occurrence_count"]+=1
            continue
        need(aid not in paths,"duplicate artifact path")
        components[c]["artifact_ids"].append(aid);paths[aid]=p
        # Exact entire selected artifact SHA already covers its classes,
        # native code, embedded notices, and assets; retain current variant
        # observations rather than misrepresenting the historical graph.
        artifacts[aid]={"coordinate":c,"filename":p.name,"size":a["size"],"sha256":a["sha256"],
                         **observation,"variant_observations":[observation],"resolution_occurrence_count":1,
                         "native_entries":before["native_entries"],"embedded_legal_entries":before["embedded_legal_entries"]}
        notices[aid]=old["external_artifact_notices"][aid]
        for name,row in before["native_entries"].items():
            need(name.split("/")[-1]==GRAPHICS and name not in native,"unexpected native library origin")
            native[name]={"artifact_id":aid,"size":row["size"],"sha256":row["sha256"]}
    edges.sort(key=lambda x:json.dumps(x,sort_keys=True))
    for row in artifacts.values():
        row["variant_observations"].sort(key=lambda x:json.dumps(x,sort_keys=True))
        first=row["variant_observations"][0];row["variant"]=first["variant"];row["attributes"]=first["attributes"]
    for c,row in components.items():
        row["artifact_ids"].sort();row["metadata_only_no_selected_artifact"]=not row["artifact_ids"]
        historical=old["components"][c]
        need(set(row["artifact_ids"])==set(historical["artifact_ids"]),"selected component artifact-set differs: "+c)
    need(artifacts and len(native)==4 and set(native)=={x+"/"+GRAPHICS for x in history.ABIS},"actual remaining graphics native library closure")
    expected={"lib/"+k:{"size":v["size"],"sha256":v["sha256"]} for k,v in native.items()}
    app,entry,nat=payload(apk,expected)
    # Exact historical artifact identities are current, but the no-SIP
    # dependency graph is newly measured, not copied from 1.0.
    result={"schema":"darkline-1.1-lean-runtime-signature-v1","app_commit":commit,"configuration":"releaseRuntimeClasspath",
            "components":components,"resolved_dependency_edges":edges,"artifacts":artifacts,"external_artifact_notices":notices,
            "apk_native_origins":native,"no_linphone_or_gms_runtime":True,"graph_artifact_inventory_verified":True,
            "native_sdk_compiled_or_reused":False,"public_release_approved":False}
    return result,paths,expected,app
def source_subset(lock,index,artifacts):
    records={x["artifact_id"]:x for x in index["artifact_records"]}
    ids=set();families=set();blocks=set()
    for aid,row in artifacts.items():
        need(aid in lock["artifact_bindings"] and aid in records,"missing old source/notice binding for actual byte artifact")
        bind=lock["artifact_bindings"][aid];record=records[aid]
        need(bind["binary_sha256"]==row["sha256"]==record["artifact_sha256"] and bind["binary_size"]==row["size"]==record["artifact_size"],"source/notice byte binding mismatch")
        ids.update(bind["source_ids"]);families.add(record["source_family"]);blocks.update(record["notice_sha256"])
    inputs={x["id"]:x for x in lock["inputs"]}
    need(ids<=set(inputs),"missing reviewed source input")
    for id,x in inputs.items():
        if id.startswith("family-") and any(x.get("target","").startswith("upstream-family-license-texts/"+family+"/") for family in families):
            ids.add(id)
    selected=[inputs[id] for id in sorted(ids)]
    expected={}
    for x in selected:
        # Source-only files, never transport archives or binary classifiers.
        for r in x["members"] if x["kind"]=="zip" else [x]:
            target=r.get("target")
            if target is None:continue
            history.safe_path(target)
            name="supplement/"+target
            val={"path":name,"mode":r["mode"],"size":r["size"],"sha256":r["sha256"]}
            need(name not in expected or expected[name]==val,"conflicting source target")
            expected[name]=val
    return {k:lock["artifact_bindings"][k] for k in sorted(artifacts)},selected,expected,[records[k] for k in sorted(artifacts)],blocks
def import_alias(checkout):
    p=checkout/"scripts/sdk-source/verify-runtime-aliases.py"
    spec=importlib.util.spec_from_file_location("reviewed_alias",p);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
def alias_check(checkout,raw,current,paths,lock,supplement):
    m=import_alias(checkout);rows=[];prior=dict(current)
    for case in m.CASES:
        coord,via,s_hash,s_size,lic,c_hash,c_size,c_code=case
        chain=[coord]+via;m.graph_chain(raw,prior,chain)
        a=[k for k,r in current["artifacts"].items() if r["coordinate"]==coord]
        c=[k for k,r in current["artifacts"].items() if r["coordinate"]==via[-1]]
        need(len(a)==len(c)==1,"exact current alias/counterpart artifacts")
        a,c=a[0],c[0]
        ars=m.source_receipt(lock,supplement,a,coord,s_hash,s_size,0,lic)
        crs=m.source_receipt(lock,supplement,c,via[-1],c_hash,c_size,c_code)
        ai=m.inspect_artifact(paths[a],current["artifacts"][a]["sha256"])
        ci=m.inspect_artifact(paths[c])
        need(ai["own_runtime_payload_empty"] and ci["outer_classes"]+ci["nested_classes"]>0 and crs["source_code_member_count"]>0,"actual alias source/class correlation")
        rows.append({"alias":coord,"dependency_chain":chain,"alias_artifact_id":a,"counterpart_artifact_id":c,
                     "alias_source":ars,"counterpart_source":crs,"alias_inventory":ai,"counterpart_inventory":ci})
    need(len(rows)==7,"all expected AndroidX aliases")
    return rows
def make_tar(out,entries):
    with out.open("xb") as f, gzip.GzipFile(filename="",mode="wb",fileobj=f,mtime=0,compresslevel=6) as gz,tarfile.open(fileobj=gz,mode="w",format=tarfile.PAX_FORMAT) as t:
        for name,(data,mode) in sorted(entries.items()):
            info=tarfile.TarInfo(name);info.size=len(data);info.mode=mode;info.mtime=0;info.uid=info.gid=0;info.uname=info.gname=""
            t.addfile(info,io.BytesIO(data))
def reopen(bundle,entries):
    seen=set()
    with tarfile.open(bundle,"r:gz") as t:
        for m in t:
            history.safe_tar_member(m);need(m.name not in seen and m.name in entries,"source archive extras")
            data,mode=entries[m.name];need(m.mode==mode and m.size==len(data) and history.sha(t.extractfile(m).read())==history.sha(data),"exact archive source bytes")
            seen.add(m.name)
    need(seen==set(entries),"source archive missing files")
def build(archive,inventory,apk,checkout,commit,out,diagnostic=None):
    need(not out.exists() and out.parent.is_dir(),"fresh source candidate")
    rows,old,hlock,index,original=read_history(archive)
    raw=history.strict_json(inventory.read_bytes())
    extra={};extra_blocks={}
    if VERSION in ("1.1.2","1.2.0"):
        from zxing112_source import extend
        extra,extra_blocks=extend(raw,old,hlock,index,rows)
    coverage=coverage_precheck(raw,old,commit)
    if diagnostic is not None:write(diagnostic,json_bytes(coverage))
    if not coverage["actual_selected_byte_source_coverage_precheck_passed"]:
        print("Unreviewed actual selected dependencies:",json.dumps(coverage["unknown_or_forbidden_selected_coordinates"]))
        print("Unreviewed actual selected artifact IDs:",json.dumps(coverage["unknown_selected_artifact_ids"]))
        print("Changed actual artifact sets:",json.dumps(coverage["changed_component_artifact_sets"]))
        raise ValueError("actual runtime source coverage precheck failed closed")
    current,paths,native,app=selected_runtime(raw,old,index,apk,commit)
    bindings,inputs,expected,records,selected_blocks=source_subset(hlock,index,current["artifacts"])
    need(expected and set(expected)<=set(rows),"existing reviewed source member closure")
    blocks=original_blocks(original,index)
    need(not set(extra_blocks)&set(blocks),"new original notice hash overlaps historical")
    blocks.update(extra_blocks)
    need(selected_blocks and selected_blocks<=set(blocks),"exact original selected notice payloads")
    out.mkdir()
    signature=json_bytes(current)
    lock={"schema":"darkline-release-source-supplement-lock-v1","app_commit":commit,"runtime_signature_sha256":history.sha(signature),
          "artifact_bindings":bindings,"inputs":inputs,"historical_source_archive":history.SOURCE_ARCHIVE,
          "scope":"only actual exact resolved byte artifacts; official reviewed source text subset; not upstream binary reproducibility or publication approval","public_release_approved":False}
    appfiles,excluded=source_files(checkout,commit,load_gate(checkout))
    entries={k:(p.read_bytes(),e["mode"]) for k,(p,e) in appfiles.items()}
    mrows=[e for p,e in appfiles.values()]
    with tempfile.TemporaryDirectory(prefix="darkline-lean-source-") as private:
        supp=Path(private).resolve()/"supplement";supp.mkdir()
        seen=set()
        with tarfile.open(archive,"r:gz") as t:
            for m in t:
                if m.name not in expected:continue
                history.safe_tar_member(m);e=expected[m.name];oldrow=rows[m.name]
                data=t.extractfile(m).read()
                need(e==oldrow and m.name not in seen and m.mode==e["mode"] and len(data)==e["size"] and history.sha(data)==e["sha256"],"exact selected supplement source bytes")
                data.decode("utf-8")
                dest=supp.joinpath(*history.safe_path(m.name).parts[1:]);dest.parent.mkdir(parents=True,exist_ok=True);write(dest,data)
                seen.add(m.name);entries[m.name]=(data,m.mode);mrows.append(e)
        for name,data in extra.items():
            if name not in expected:continue
            e=expected[name];need(name not in seen and e==rows[name] and len(data)==e["size"] and history.sha(data)==e["sha256"],"exact new reviewed source text")
            dest=supp.joinpath(*history.safe_path(name).parts[1:]);dest.parent.mkdir(parents=True,exist_ok=True);write(dest,data)
            seen.add(name);entries[name]=(data,e["mode"]);mrows.append(e)
        need(seen==set(expected),"missing selected corresponding source text")
        aliases=alias_check(checkout,raw,current,paths,lock,supp)
    notice=(f"DARKLINE PHONE {VERSION} — THIRD-PARTY NOTICES\n"
            "Actual lean no-SIP runtime source review\n"
            "App revision: "+commit+"\n"
            "DarkLine Phone app is GPL-3.0. Upstream components retain their original terms.\n"
            "No Linphone SDK, SIP codec/runtime or Google push SDK is distributed.\n"
            "Every listed dependency is matched by exact binary SHA-256 to the previously reviewed official source text.\n"
            "The original selected legal payloads below are reproduced verbatim. This does not assert byte-identical third-party rebuilds or universal patent clearance.\n"
            "AndroidX graphics-path native source is supplied; physical device runtime remains unverified.\n"
            "Source and notices: https://github.com/DarkLineDIXX/darkline-phone/releases\n\n").encode()
    mapping={}
    for record in records:
        aid=record["artifact_id"]
        notice+=(aid+"\n  Official source: "+str(record["source_classifier_url"])+"\n  Original notice SHA256: "+", ".join(record["notice_sha256"])+"\n").encode()
        for h in record["notice_sha256"]:mapping.setdefault(h,[]).append(aid)
    for h in sorted(selected_blocks):
        data=blocks[h]
        notice+=(f"\n===== ORIGINAL TEXT SHA256 {h} | {len(data)} bytes =====\n"+ "\n".join("Selected artifact: "+a for a in mapping[h])+"\n===== BEGIN ORIGINAL BYTES =====\n").encode()+data+b"\n===== END ORIGINAL BYTES =====\n"
    manifest={"schema":"darkline-1.1-lean-source-inventory-v1","app_commit":commit,
              "files":sorted(mrows,key=lambda e:e["path"]),"excluded_app_paths":excluded,
              "source_package_complete":False,"public_release_approved":False}
    nativeproof={"schema":"darkline-1.1-lean-native-origins-v1","app_commit":commit,"unsigned":app,"native_origins":native,
                 "all_four_graphics_native_origins_exact":True,"linphone_sdk_absent":True,"public_release_approved":False}
    aliasproof={"schema":"darkline-1.1-lean-runtime-alias-proof-v1","app_commit":commit,"aliases":aliases,
                "actual_seven_aliases_class_source_correlated":True,"public_release_approved":False}
    notice_index={"schema":"darkline-1.1-lean-notice-index-v1","app_commit":commit,"artifact_records":records,
                  "selected_original_notice_sha256":sorted(selected_blocks),"notice_file_sha256":history.sha(notice),
                  "source_package_complete":False,"public_release_approved":False}
    metadata={"RELEASE-RUNTIME-SIGNATURE.json":signature,"RELEASE-SOURCE-SUPPLEMENT-LOCK.json":json_bytes(lock),
              "RELEASE-SOURCE-INVENTORY.json":json_bytes(manifest),"THIRD_PARTY_NOTICES.txt":notice,
              "NOTICE-ORIGIN-INDEX.json":json_bytes(notice_index)}
    for k,data in metadata.items():write(out/k,data);entries[k]=(data,0o644)
    write(out/"native-origin-proof.json",json_bytes(nativeproof));write(out/"alias-proof.json",json_bytes(aliasproof))
    bundle=out/CANDIDATE_ARCHIVE
    make_tar(bundle,entries);second=out/"second.tmp";make_tar(second,entries)
    need(history.row(bundle)==history.row(second),"source package not deterministic");second.unlink();reopen(bundle,entries)
    preview={"schema":"darkline-1.1-lean-source-preview-v1","release_version":VERSION,"release_version_code":VERSION_CODE,"app_commit":commit,"source_archive":history.row(bundle),
             "actual_artifacts":len(current["artifacts"]),"actual_components":len(current["components"]),"actual_native_count":len(native),
             "source_files":len(mrows),"source_inputs":len(inputs),"original_notice_payloads":len(selected_blocks),
             "metadata_sha256":{k:history.sha(v) for k,v in metadata.items()},"alias_proof_sha256":digest(out/"alias-proof.json"),
             "native_origin_proof_sha256":digest(out/"native-origin-proof.json"),"current_unsigned":app,
             "deterministic_two_archives_verified":True,"independent_archive_reopened":True,"native_sdk_compiled_or_reused":False,
             "source_package_complete":False,"public_release_approved":False,"publication_authorized":False}
    write(out/"SOURCE-REVIEW-PREVIEW.json",json_bytes(preview))
    print("Actual lean source candidate:",len(current["components"]),"components",len(current["artifacts"]),"external artifacts",len(native),"graphics native entries;",len(mrows),"source rows")
if __name__=="__main__":
    a=argparse.ArgumentParser(description=__doc__)
    for p in ("archive","inventory","apk","checkout","output"):a.add_argument("--"+p,type=Path,required=True)
    a.add_argument("--source",required=True);a.add_argument("--diagnostic-report",type=Path,required=True);x=a.parse_args();build(x.archive,x.inventory,x.apk,x.checkout,x.source,x.output,x.diagnostic_report)
