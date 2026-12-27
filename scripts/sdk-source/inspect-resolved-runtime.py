#!/usr/bin/env python3
"""Inspect exact existing Gradle runtime dependencies and actual local unsigned APK.
No fetch, no APK/AAR/JAR/JNI output, no source/license approval.
"""
import argparse, hashlib, io, json, pathlib, re, stat, struct, xml.etree.ElementTree as ET, zipfile

ABIS={"arm64-v8a":(2,183),"armeabi-v7a":(1,40),"x86":(1,3),"x86_64":(2,62)}
GAV=re.compile(r"[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+\Z")
NOTICE=re.compile(r"(?i)(?:^|/)(?:licen[cs]es?|copying|copyright|authors|notice|patents|third[-_ ]party[-_ ]notices?)(?:[._-].*|/.*)?$")
NATIVE=re.compile(r"(?:jni|lib)/(arm64-v8a|armeabi-v7a|x86|x86_64)/(lib[A-Za-z0-9_.+-]+\.so)\Z")
MEDIA={".mkv",".mp3",".wav",".ogg",".m4a",".flac",".aac",".webm",".mp4",".amr",".mid",".midi",".avi",".mov",".pth",".pt"}
MAX_LEGAL=2*1024*1024

def require(ok,msg):
    if not ok:raise ValueError(msg)

def sha(b):return hashlib.sha256(b).hexdigest()
def digest(path):
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def json_read(path):return json.loads(path.read_text(encoding="utf-8"))
def json_write(path,obj):
    require(not path.exists(),"fresh report required "+path.name)
    path.write_text(json.dumps(obj,indent=2,sort_keys=True)+"\n",encoding="utf-8")
def clean(value):
    # Do not disclose URL credentials or sensitive query parameters from metadata.
    s=str(value)
    require(not re.search(r"://[^/\s]+:[^/\s]+@|[?&](?:token|password|secret|api_key)=",s,re.I),"credential-like metadata")
    return s
def gav(x):
    c=x["coordinate"]
    require(GAV.fullmatch(c) and all(v not in {".",".."} for v in c.split(":")),"unexpected module coordinate")
    require(c==":".join(x[k] for k in ("group","name","version")),"inconsistent artifact coordinate")
    return c
def safe_zip_name(n):
    p=pathlib.PurePosixPath(n.rstrip("/"))
    require(p.parts and not p.is_absolute() and ".." not in p.parts and p.as_posix()==n.rstrip("/") and "\\" not in n,"unsafe ZIP name")
def zip_inventory(z):
    seen=set();out=[]
    for e in z.infolist():
        safe_zip_name(e.filename)
        require(e.filename not in seen and not stat.S_ISLNK(e.external_attr>>16),"duplicate/symlink ZIP member")
        seen.add(e.filename)
        if not e.is_dir():
            require(not e.flag_bits&1,"encrypted unexpected ZIP entry")
            out.append(e)
    return out
def actual_elf(z,entry,abi):
    h=hashlib.sha256()
    with z.open(entry) as f:
        head=f.read(20);require(len(head)==20 and head[:4]==b"\x7fELF" and head[5]==1,"invalid native ELF header")
        require((head[4],struct.unpack("<H",head[18:20])[0])==ABIS[abi],"APK/AAR native architecture mismatch "+entry.filename)
        h.update(head);n=len(head)
        while chunk:=f.read(1024*1024):h.update(chunk);n+=len(chunk)
    require(n==entry.file_size,"unexpected native member size")
    return {"sha256":h.hexdigest(),"size":n,"elf_class":ABIS[abi][0],"elf_machine_id":ABIS[abi][1]}
def text_notice(data):
    if len(data)>MAX_LEGAL or b"\0" in data:return False
    try:data.decode("utf-8")
    except UnicodeDecodeError:return False
    return not bool(re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$",data))

def notice_entries(z,scope,artifact_sha,out,index):
    for e in zip_inventory(z):
        # Read only existing legal text entries explicitly identified by name.
        # Do not read media/data/other embedded payloads.
        if not NOTICE.search(e.filename):continue
        rel=e.filename
        if pathlib.PurePosixPath(rel).suffix.lower() in MEDIA|{".png",".jpg",".pdf",".zip",".jar",".so",".bin"}:
            index.append({"entry":scope+rel,"status":"nontext_or_container_not_copied","size":e.file_size})
            continue
        if e.file_size>MAX_LEGAL:
            index.append({"entry":scope+rel,"status":"oversize_not_copied","size":e.file_size});continue
        b=z.read(e)
        if not text_notice(b):
            index.append({"entry":scope+rel,"status":"non_utf8_or_unreviewed_not_copied","sha256":sha(b),"size":len(b)})
            continue
        name=f"{artifact_sha}-{len(index):04d}.txt"
        p=out/name;require(not p.exists(),"duplicate notice output")
        p.write_bytes(b)
        index.append({"entry":scope+rel,"status":"original_text_copied","notice_file":"dependency-notices/"+name,"sha256":sha(b),"size":len(b)})

def pom_metadata(file):
    require(file.is_file() and not file.is_symlink() and file.stat().st_size<=MAX_LEGAL,"unexpected local POM")
    raw=file.read_bytes()
    require(b"<!DOCTYPE" not in raw.upper() and b"<!ENTITY" not in raw.upper(),"unreviewed XML DTD/entity")
    root=ET.fromstring(raw)
    def node(e,name):
        q=e.find("./{*}"+name);return clean(q.text.strip()) if q is not None and q.text else None
    def spec(e,fields):return {k:node(e,k) for k in fields if node(e,k) is not None}
    lic=root.find("./{*}licenses");scm=root.find("./{*}scm");parent=root.find("./{*}parent")
    return {"sha256":sha(raw),"size":len(raw),
            "name":node(root,"name"),"project_url":node(root,"url"),
            "licenses":[spec(e,("name","url","distribution","comments")) for e in lic.findall("./{*}license")] if lic is not None else [],
            "scm":spec(scm,("url","connection","developerConnection","tag")) if scm is not None else {},
            "parent":spec(parent,("groupId","artifactId","version")) if parent is not None else {},
            "license_source_verified":False}

def pom_receipts(c,home,repo):
    g,n,v=c.split(":")
    paths=[]
    if c=="com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1":
        p=repo/pathlib.PurePosixPath(g.replace(".","/"))/n/v/(n+"-"+v+".pom")
        if p.is_file():paths.append(p)
    else:
        p=home/"caches/modules-2/files-2.1"/g/n/v
        if p.is_dir():
            for x in p.iterdir():
                # Only exact GAV POM path in normal resolved Gradle cache.
                f=x/(n+"-"+v+".pom")
                if x.is_dir() and not x.is_symlink() and f.is_file():paths.append(f)
    result={}
    for f in paths:
        m=pom_metadata(f);result[m["sha256"]]=m
    return {"status":"missing_cached_pom" if not result else "multiple_metadata_candidates" if len(result)>1 else "cached_pom_metadata",
            "candidates":[result[k] for k in sorted(result)]}

def artifacts(raw,notice_root):
    require(raw["configuration"]=="releaseRuntimeClasspath","wrong Gradle configuration")
    home=pathlib.Path(raw["gradleHome"]).resolve();repo=pathlib.Path(raw["localSdkRepo"]).resolve()
    require(home.is_dir() and repo.is_dir(),"missing exact resolved local artifact roots")
    comps={};root_projects=[]
    for item in raw["components"]:
        if item["type"]=="project":root_projects.append(clean(item["coordinate"]));continue
        c=gav(item);require(c not in comps,"duplicate selected runtime component")
        require(not c.startswith(("org.linphone:","com.google.firebase:","com.google.android.gms:")),"forbidden vendor or Google push runtime")
        comps[c]={k:clean(item[k]) for k in ("group","name","version","coordinate")}
        comps[c]["selectionReasons"]=[clean(x) for x in item["selectionReasons"]]
        comps[c]["pom_metadata"]=pom_receipts(c,home,repo)
        comps[c]["artifact_ids"]=[]
    require(root_projects==[":app"] or set(root_projects)=={":app"},"unexpected runtime project roots")
    dep=[]
    for d in raw["dependencies"]:
        require(d["from"] in comps or d["from"] in root_projects,"unknown dependency origin")
        require(d["to"] in comps or d["to"] in root_projects,"unknown resolved dependency")
        dep.append({k:clean(d[k]) for k in ("from","requested","to")}|{"constraint":bool(d["constraint"])})
    out={};native={};notice_index={};named_identity={}
    for a in raw["artifacts"]:
        c=gav(a);require(c in comps,"artifact without selected component")
        p=pathlib.Path(a["path"]).resolve();require(p.is_file() and (p.is_relative_to(home) or p.is_relative_to(repo)),"artifact outside exact resolved local cache/repo")
        require(p.name==a["filename"] and p.suffix.lower() in {".jar",".aar"},"unexpected selected runtime artifact type")
        require(p.stat().st_size==a["size"] and digest(p)==a["sha256"],"resolved runtime bytes changed "+c)
        aid=c+"/"+a["filename"]+"/"+a["sha256"]
        # Gradle can report the same physical byte artifact multiple times
        # from distinct selected variants. Verify every observation's file
        # and SHA first; preserve all variant/attribute observations while
        # inspecting each identical byte identity exactly once.
        name_key=(c,a["filename"])
        byte_identity=(a["size"],a["sha256"])
        require(named_identity.setdefault(name_key,byte_identity)==byte_identity,
                "inconsistent selected artifact bytes for "+c+"/"+a["filename"])
        observation={"variant":clean(a["variant"]),
                     "attributes":{clean(k):clean(v) for k,v in a["attributes"].items()}}
        if aid in out:
            e=out[aid]
            require((e["coordinate"],e["filename"],e["size"],e["sha256"])==(c,a["filename"],a["size"],a["sha256"]),
                    "inconsistent duplicate artifact identity "+aid)
            e["variant_observations"].append(observation)
            e["resolution_occurrence_count"]+=1
            continue
        comps[c]["artifact_ids"].append(aid)
        entries=[];artifact_native={}
        with zipfile.ZipFile(p) as z:
            files=zip_inventory(z)
            notice_entries(z,"",sha(aid.encode()),notice_root,entries)
            if p.suffix.lower()==".aar":
                # Native entries and classes JARs already present in approved local
                # resolved dependency. Never extract unrelated asset/media payloads.
                for e in files:
                    match=NATIVE.fullmatch(e.filename)
                    if match:
                        abi,name=match.groups()
                        val=actual_elf(z,e,abi);key=abi+"/"+name
                        require(key not in artifact_native,"duplicate JNI artifact basename")
                        artifact_native[key]=val
                        native.setdefault(key,[]).append({"artifact_id":aid,**val})
                    elif e.filename=="classes.jar" or re.fullmatch(r"libs/[^/]+\.jar",e.filename):
                        require(e.file_size<=128*1024*1024,"oversize nested class archive")
                        with zipfile.ZipFile(io.BytesIO(z.read(e))) as nested:
                            notice_entries(nested,e.filename+"!/",sha(aid.encode()),notice_root,entries)
            else:
                for e in files:
                    m=NATIVE.fullmatch(e.filename)
                    if m:
                        abi,name=m.groups();key=abi+"/"+name;val=actual_elf(z,e,abi)
                        native.setdefault(key,[]).append({"artifact_id":aid,**val});artifact_native[key]=val
        notice_index[aid]=entries
        out[aid]={"coordinate":c,"filename":a["filename"],"size":a["size"],"sha256":a["sha256"],"variant":clean(a["variant"]),
                  "attributes":observation["attributes"],"variant_observations":[observation],"resolution_occurrence_count":1,"native_entries":artifact_native,
                  "embedded_legal_entries":len(entries),"license_review_complete":False}
    local=[a for a in out.values() if a["coordinate"]=="com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1"]
    require(len(local)==1 and local[0]["filename"].endswith(".aar"),"exact source-built local AAR missing")
    # Platform/BOM components may have no binary artifact; keep their coordinates
    # and metadata rather than pretending they are shipped classes.
    for c,v in comps.items():v["artifact_ids"].sort();v["metadata_only_no_selected_artifact"]=not v["artifact_ids"]
    return comps,dep,out,native,notice_index,local[0]["sha256"]

def apk_inventory(apk,app,sdk,origin):
    require(apk.is_file() and not apk.is_symlink() and digest(apk)==app["apk_sha256"],"unsigned app APK changed")
    result={};dex={};entries=[]
    with zipfile.ZipFile(apk) as z:
        for e in zip_inventory(z):
            n=e.filename;entries.append(n)
            require(pathlib.PurePosixPath(n).suffix.lower() not in MEDIA,"unexpected media/opaque weights in APK")
            m=NATIVE.fullmatch(n)
            if m and n.startswith("lib/"):
                abi,name=m.groups();key=abi+"/"+name;v=actual_elf(z,e,abi)
                candidates=origin.get(key,[])
                result[key]={**v,"candidate_resolved_artifacts":candidates,"exact_resolved_jni_hash_match":any(c["sha256"]==v["sha256"] for c in candidates),
                             "local_sdk_native_entry":name in sdk["native"].get(abi,{})}
                if result[key]["local_sdk_native_entry"]:
                    result[key]["local_sdk_staged_sha256"]=sdk["native"][abi][name]["sha256"]
                    result[key]["unchanged_from_local_sdk_aar"]=sdk["native"][abi][name]["sha256"]==v["sha256"]
            elif n.startswith("lib/") and n.endswith(".so"):
                raise ValueError("unexpected native APK path "+n)
            elif re.fullmatch(r"classes(?:[0-9]+)?\.dex",n):
                with z.open(e) as f:
                    h=hashlib.sha256()
                    while b:=f.read(1024*1024):h.update(b)
                dex[n]={"sha256":h.hexdigest(),"size":e.file_size}
    require(set(k.split("/")[0] for k in result)==set(ABIS),"APK ABI closure differs")
    require(set("lib/"+k for k in result)==set(app["native_entries"]),"actual APK native inventory differs from prior app proof")
    require(all(abi+"/"+name in result for abi,libs in sdk["native"].items() for name in libs),"local source SDK native closure absent")
    return {"apk_sha256":app["apk_sha256"],"sdk_aar_sha256":sdk["aar_sha256"],"native_libraries":result,
            "dex_files":dex,"apk_entry_names":sorted(entries),"unmapped_native_libraries":sorted(k for k,v in result.items() if not v["candidate_resolved_artifacts"]),
            "native_libraries_not_exact_origin_hash":sorted(k for k,v in result.items() if not v["exact_resolved_jni_hash_match"]),
            "class_to_artifact_and_license_mapping_complete":False,"signed_release_runtime_verified":False,"public_release_approved":False}

def main():
    a=argparse.ArgumentParser(description=__doc__)
    for k in ("private-gradle-inventory","apk","reports"):a.add_argument("--"+k,type=pathlib.Path,required=True)
    a.add_argument("--app-commit",required=True);x=a.parse_args()
    require(re.fullmatch(r"[0-9a-f]{40}",x.app_commit),"invalid app source commit")
    base=x.reports.resolve();sdk=json_read(base/"sdk-build-provenance.json");app=json_read(base/"app-source-sdk-proof.json")
    chain=json_read(base/"sdk-derived-chain.json")
    require(chain["app_commit"]==x.app_commit and chain["aar_sha256"]==sdk["aar_sha256"]==app["sdk_aar_sha256"],"same-source app/AAR binding missing")
    require(chain["files"]["sdk-build-provenance.json"]==digest(base/"sdk-build-provenance.json") and app["firebase_gms_runtime_dependencies_absent"] is True and sdk["complete_abi_set"] is True,"prior actual engineering proof invalid")
    notices=base/"dependency-notices";require(not notices.exists(),"fresh dependency notice dir required");notices.mkdir()
    raw=json_read(x.private_gradle_inventory)
    comps,edges,arts,origin,notice_index,aar=artifacts(raw,notices)
    require(aar==sdk["aar_sha256"],"resolved local SDK artifact SHA differs")
    runtime={"schema":1,"app_commit":x.app_commit,"configuration":"releaseRuntimeClasspath","source_sdk_aar_sha256":aar,
             "app_apk_sha256":app["apk_sha256"],"components":comps,"resolved_dependency_edges":edges,
             "artifacts":arts,"graph_artifact_inventory_verified":True,"actual_runtime_corresponding_source_and_notices_verified":False,
             "public_release_approved":False}
    json_write(base/"resolved-runtime-inventory.json",runtime)
    json_write(base/"runtime-notices-index.json",{"schema":1,"app_commit":x.app_commit,"artifact_notices":notice_index,
        "embedded_source_and_notice_audit_complete":False,"public_release_approved":False})
    apk=apk_inventory(x.apk,app,sdk,origin);apk["app_commit"]=x.app_commit
    json_write(base/"apk-library-inventory.json",apk)
    print("Resolved runtime artifact inventory:",len(comps),"components,",len(arts),"unique binary byte artifacts,",sum(a["resolution_occurrence_count"] for a in arts.values()),"Gradle artifact observations;",len(apk["native_libraries"]),"actual APK native libraries. License/source review remains false.")
if __name__=="__main__":main()
