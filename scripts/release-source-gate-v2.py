#!/usr/bin/env python3
"""Release-only source package gate. No downloads, signing, or publication."""
import argparse,gzip,hashlib,json,os,pathlib,re,ssl,stat,subprocess,tarfile,tempfile,zipfile
from pathlib import Path,PurePosixPath

SHA=re.compile(r"[0-9a-f]{64}\Z")
COMMIT=re.compile(r"[0-9a-f]{40}\Z")
RUN=re.compile(r"[1-9][0-9]*\Z")
ABIS={"arm64-v8a","armeabi-v7a","x86","x86_64"}
COORD="com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1"
STEM="com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1/linphone-sdk-android-5.5.52-dlp.1"
BUNDLE="DarkLine-Phone-1.0.0-corresponding-source.tar.gz"
FLAGS=("source_package_complete","notices_complete","codec_rights_reviewed","rebuild_inputs_verified","sdk_runtime_bound_to_build","public_release_approved","security_acceptance_confirmed","hardware_support_unverified_acknowledged")
FORBIDDEN={".amr",".wma",".mov",".avi",".mpg",".png",".jpg",".jpeg",".gif",".webp",".bmp",".ico",".onnx",".class",".belr",".blr",".pfx",".wav",".mp3",".ogg",".flac",".aac",".m4a",".mid",".midi",".mp4",".mkv",".webm",".so",".a",".o",".aar",".apk",".p12",".jks",".keystore",".pem",".key",".zip",".gz",".xz",".7z",".bin",".pth",".pt"}
# Exact two aliases of the same reviewed public Mozilla CA certificate bundle.
# Any version change requires a new explicit source review; never permit arbitrary PEM.
PUBLIC_CA_PATHS={
    "native-cache/liblinphone/source/share/rootca.pem",
    "native-cache/sdk-controls/source/liblinphone/share/rootca.pem",
    "cache/liblinphone/source/share/rootca.pem",
    "cache/sdk-controls/source/liblinphone/share/rootca.pem",
}
PUBLIC_CA_SHA256="9ba805fb1a23b19c1ac490fa55aaa2f5e96a36c2275d8ca4cd48b082b6dacabe"
PUBLIC_CA_SIZE=200090
PUBLIC_CA_CERTS=118

def public_ca_payload(path,data):
    require(path in PUBLIC_CA_PATHS and len(data)==PUBLIC_CA_SIZE and hashlib.sha256(data).hexdigest()==PUBLIC_CA_SHA256,"unreviewed public CA bytes "+path)
    require(b"PRIVATE KEY" not in data.upper() and b"\0" not in data,"private key or binary payload in CA bundle")
    text=data.decode("utf-8")
    markers=re.findall(r"(?m)^-----[^\r\n]+-----\r?$",text)
    require([x.rstrip("\r") for x in markers]==["-----BEGIN CERTIFICATE-----","-----END CERTIFICATE-----"]*PUBLIC_CA_CERTS,"unexpected PEM block type/order")
    certs=re.findall(r"-----BEGIN CERTIFICATE-----\r?\n[A-Za-z0-9+/=\r\n]+?-----END CERTIFICATE-----",text)
    require(len(certs)==PUBLIC_CA_CERTS,"public CA certificate grammar/count differs")
    # OpenSSL through the platform's TLS library validates X.509 structure, not
    # merely Base64 delimiters. There is no private material or trust-store write.
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.load_verify_locations(cadata="\n".join(certs)+"\n")
    require(ctx.cert_store_stats()["crl"]==0,"unexpected noncertificate trust material")
    return PUBLIC_CA_SHA256

def require(ok,msg):
    if not ok: raise ValueError(msg)
def digest(path):
    regular(path)
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def regular(path):
    require(path.is_file() and not path.is_symlink(),"missing/unsafe regular file: "+str(path))
def jsonfile(path):
    regular(path)
    def unique(pairs):
        d={}
        for k,v in pairs:
            require(k not in d,"duplicate JSON key "+k);d[k]=v
        return d
    return json.loads(path.read_text(encoding="utf-8"),object_pairs_hook=unique)
def safe(rel):
    require(isinstance(rel,str) and "\\" not in rel and "\0" not in rel,"unsafe path")
    p=PurePosixPath(rel)
    require(p.parts and not p.is_absolute() and p.as_posix()==rel and not any(x in ("..",".git") for x in p.parts),"unsafe path "+rel)
    require(p.suffix.lower() not in FORBIDDEN or rel in PUBLIC_CA_PATHS,"forbidden release source path "+rel)
    require(p.suffix.lower()!=".jar","binary wrapper is excluded and independently regenerated: "+rel)
    require(not any(n.lower() in {".env","local.properties","key.properties","keystore.properties","google-services.json"} for n in p.parts),"secret configuration path "+rel)
    return p
def exact(root,rel):
    p=root/safe(rel)
    require(p.resolve().is_relative_to(root.resolve()),"source path escapes root")
    for parent in p.relative_to(root).parents:
        require(not (root/parent).is_symlink(),"symlink source parent")
    regular(p);return p
def approval(folder,commit,run,verification_only=False):
    name="RELEASE-VERIFICATION-REQUEST.json" if verification_only else "RELEASE-SOURCE-APPROVAL.json"
    a=jsonfile(folder/name)
    if verification_only:
        require(a.get("schema")=="darkline-release-verification-request-v1","verification-only request missing")
        require(a.get("verification_only") is True and a.get("preflight_reviewed") is True,"explicit verification-only request missing")
        require(a.get("public_release_approved") is False and a.get("launch_stable_release") is False,"verification must not authorize publication")
        require(a.get("security_acceptance_confirmed") is False and a.get("sdk_runtime_bound_to_build") is False,"verification request cannot assert unrun same-run outcomes")
        require(a.get("hardware_support_unverified_acknowledged") is True,"physical device limitation missing")
        require(a.get("source_package_complete") is False and a.get("notices_complete") is False,"verification cannot assert final distribution completeness")
        for f in ("source_inventory_reviewed","source_notice_bytes_reviewed","codec_rights_reviewed","rebuild_inputs_verified"):
            require(a.get(f) is True,"reviewed source preflight input missing: "+f)
    else:
        require(a.get("schema")=="darkline-release-source-approval-v2","independent source approval v2 missing")
        require(a.get("verification_only") is not True,"verification request cannot approve release")
        for f in FLAGS:require(a.get(f) is True,"explicit approval missing: "+f)
    require(COMMIT.fullmatch(commit) and a.get("app_commit")==commit,"record applies to different app commit")
    require(RUN.fullmatch(run) and a.get("source_cache_run_id")==run,"record applies to different source-cache run")
    for f in ("source_bundle_sha256","notices_sha256","inventory_sha256","runtime_signature_sha256","source_supplement_lock_sha256","approval_text_sha256","release_notes_sha256","signing_certificate_sha256"):
        require(isinstance(a.get(f),str) and SHA.fullmatch(a[f]),"invalid approval digest "+f)
    for field,name in (("notices_sha256","THIRD_PARTY_NOTICES.txt"),("inventory_sha256","RELEASE-SOURCE-INVENTORY.json"),("runtime_signature_sha256","RELEASE-RUNTIME-SIGNATURE.json"),("source_supplement_lock_sha256","RELEASE-SOURCE-SUPPLEMENT-LOCK.json"),("approval_text_sha256","RELEASE-APPROVAL.md"),("release_notes_sha256","RELEASE-NOTES-1.0.md")):
        require(digest(folder/name)==a[field],"approval file changed "+name)
    require(a.get("sdk_coordinate")==COORD,"unapproved SDK coordinate")
    return a
def tracked(root):
    data=subprocess.check_output(["git","-C",str(root),"ls-files","-z"],timeout=30)
    return {("app/"+x.decode("utf-8")) for x in data.split(b"\0") if x}
def cachepaths(root):
    result=set()
    for p in root.rglob("*"):
        if p.is_symlink():raise ValueError("symlink in reviewed source cache")
        if p.is_file():result.add("cache/"+p.relative_to(root).as_posix())
    require(result,"empty reviewed source cache")
    return result
def source_candidate(folder,commit):
    mpath=folder/"SOURCE-CANDIDATE-MANIFEST.json";m=jsonfile(mpath)
    require(m["schema"]=="darkline-corresponding-source-candidate-v1" and m["app_commit"]==commit,"engineering source candidate revision mismatch")
    require(m["native_4abi_aar_chain_verified"] is True and m["archived_source_only_stage_reproduced"] is True and m["same_source_debug_emulator_evidence_included"] is True and m["actual_resolved_runtime_metadata_and_notice_texts_included"] is True,"incomplete actual engineering source candidate")
    require(all(m[f] is False for f in ("source_package_complete","notices_complete","public_release_approved","signed_release_runtime_verified","physical_device_runtime_verified")),"engineering candidate cannot substitute for final approval")
    files=m["files"];expected=set(files)|{"SOURCE-CANDIDATE-MANIFEST.json"}
    archive=folder/"DarkLine-Phone-1.0.0-engineering-source.tar.gz";sums=folder/"SOURCE-CANDIDATE-SHA256SUMS"
    s={}
    for line in sums.read_text().splitlines():
        h,n=line.split("  ",1);require(SHA.fullmatch(h) and n not in s,"invalid candidate checksum list");s[n]=h
    require(set(s)=={archive.name,mpath.name,"THIRD_PARTY_NOTICES-CANDIDATE.txt"},"candidate checksum paths differ")
    for n,h in s.items():require(digest(folder/n)==h,"engineering source candidate bytes changed "+n)
    rows={}
    with tarfile.open(archive,"r:gz") as t:
        seen=set()
        for member in t:
            n=str(safe(member.name));require(member.isreg() and n in expected and n not in seen,"unexpected archive member "+n)
            seen.add(n);f=t.extractfile(member);require(f is not None,"missing archive stream")
            if n==mpath.name:
                require(member.size==mpath.stat().st_size and hashlib.file_digest(f,"sha256").hexdigest()==s[mpath.name],"archived engineering manifest differs")
            else:
                e=files[n];require(member.size==e["size"] and SHA.fullmatch(e["sha256"]) and member.mode==int(e["mode"],8),"engineering archive source/evidence metadata differs "+n)
                if n in PUBLIC_CA_PATHS:
                    require(member.size==PUBLIC_CA_SIZE,"unreviewed CA size");actual_digest=public_ca_payload(n,f.read(PUBLIC_CA_SIZE+1))
                else:actual_digest=hashlib.file_digest(f,"sha256").hexdigest()
                require(actual_digest==e["sha256"],"engineering archive source/evidence bytes differ "+n)
                if n.startswith(("app-src/","native-cache/")):
                    rel=n.replace("app-src/","app/",1) if n.startswith("app-src/") else n.replace("native-cache/","cache/",1)
                    rows[rel]={"path":rel,"size":e["size"],"sha256":e["sha256"],"mode":int(e["mode"],8)}
        require(seen==expected,"incomplete engineering archive inventory")
    excluded={}
    for e in m["omitted_general_purpose_binary_tools"]:
        require(e["path"]=="gradle/wrapper/gradle-wrapper.jar" and COMMIT.fullmatch(e["git_blob_sha"]),"unexpected excluded app input")
        excluded["app/"+e["path"]]=e["reason"]
    require(set(excluded)=={"app/gradle/wrapper/gradle-wrapper.jar"},"wrapper omission evidence absent")
    require(set(m["excluded_superseded_components"])=={"sqlite3","mbedtls-sha256"},"unexpected superseded source scope")
    require(any(n.startswith("app/") for n in rows) and any(n.startswith("cache/") for n in rows),"engineering source rows absent")
    return rows,excluded,{"engineering_candidate_manifest_sha256":s[mpath.name],"engineering_candidate_archive_sha256":s[archive.name],"engineering_candidate_aar_sha256":m["sdk_aar_sha256"]}

def observed_variants(e):
    obs=e.get("variant_observations");count=e.get("resolution_occurrence_count")
    require(isinstance(obs,list) and type(count) is int and 1<=count<=2048 and count==len(obs),"missing/invalid complete artifact variant observations")
    for o in obs:
        require(isinstance(o,dict) and set(o)=={"variant","attributes"} and isinstance(o["variant"],str) and bool(o["variant"]) and isinstance(o["attributes"],dict),"invalid artifact variant observation")
        require(all(isinstance(k,str) and isinstance(v,str) for k,v in o["attributes"].items()),"non-string artifact variant attribute")
    require(e.get("variant")==obs[0]["variant"] and e.get("attributes")==obs[0]["attributes"],"legacy artifact variant conflicts with first actual observation")
    # Gradle can enumerate equal-byte variants in a different order. Bind the
    # complete multiset, preserving duplicate counts, rather than unstable order.
    canonical=sorted(obs,key=lambda o:json.dumps(o,sort_keys=True,separators=(",",":")))
    return {"variant":canonical[0]["variant"],"attributes":canonical[0]["attributes"],
            "variant_observations":canonical,"resolution_occurrence_count":count}

def runtime_signature(reports,commit,aar,apk):
    runtime=jsonfile(reports/"resolved-runtime-inventory.json")
    notice=jsonfile(reports/"runtime-notices-index.json")
    inv=jsonfile(reports/"apk-library-inventory.json")
    require(runtime["app_commit"]==notice["app_commit"]==inv["app_commit"]==commit,"resolved artifact report source revision differs")
    require(runtime["configuration"]=="releaseRuntimeClasspath" and runtime["graph_artifact_inventory_verified"] is True,"unverified runtime resolution")
    require(runtime["source_sdk_aar_sha256"]==inv["sdk_aar_sha256"]==aar and runtime["app_apk_sha256"]==inv["apk_sha256"]==apk,"runtime artifact report bound to another SDK or APK")
    require(runtime["actual_runtime_corresponding_source_and_notices_verified"] is False and notice["embedded_source_and_notice_audit_complete"] is False and inv["public_release_approved"] is False,"engineering report cannot assert legal approval")
    arts=runtime["artifacts"];comps=runtime["components"]
    local=[k for k,e in arts.items() if e["coordinate"]==COORD]
    require(len(local)==1 and arts[local[0]]["sha256"]==aar and arts[local[0]]["filename"].endswith(".aar"),"resolved exact local source SDK missing")
    lk=local[0];out={};origins={};notices={};local_selection=None
    require(set(notice["artifact_notices"])==set(arts),"runtime notice artifact coverage differs")
    for aid,e in arts.items():
        require(SHA.fullmatch(e["sha256"]) and type(e["size"]) is int and e["size"]>0,"invalid artifact identity")
        require(e["coordinate"] in comps and aid in comps[e["coordinate"]]["artifact_ids"],"artifact component mismatch")
        require(not re.match(r"(?:org\.linphone|com\.google\.(?:firebase|android\.gms)):",e["coordinate"]),"unapproved runtime group")
        require(aid==e["coordinate"]+"/"+e["filename"]+"/"+e["sha256"],"runtime artifact ID differs from content identity")
        for n in notice["artifact_notices"][aid]:
            if n["status"]!="original_text_copied":continue
            rel=n["notice_file"];require(re.fullmatch(r"dependency-notices/[0-9a-f]{64}-[0-9]+\.txt",rel),"unreviewed notice path")
            f=reports/rel;require(f.stat().st_size==n["size"] and digest(f)==n["sha256"],"runtime notice bytes changed")
        observations=observed_variants(e)
        if aid==lk:
            local_selection={"coordinate":e["coordinate"],"filename":e["filename"],**observations}
            continue
        out[aid]={**{k:e[k] for k in ("coordinate","filename","size","sha256","native_entries","embedded_legal_entries")},**observations}
        notices[aid]=notice["artifact_notices"][aid]
    normalized={}
    for c,row in comps.items():
        require(c==row["coordinate"] and not re.match(r"(?:org\.linphone|com\.google\.(?:firebase|android\.gms)):",c),"invalid selected component")
        require(all(k in arts for k in row["artifact_ids"]),"unknown selected artifact")
        normalized[c]={**row,"artifact_ids":sorted("local-source-sdk" if k==lk else k for k in row["artifact_ids"])}
    for name,e in inv["native_libraries"].items():
        ids={v["artifact_id"] for v in e["candidate_resolved_artifacts"]}
        require(ids and ids<=set(arts),"unmapped actual APK native library "+name)
        origins[name]=sorted("local-source-sdk" if k==lk else k for k in ids)
    require(not inv["unmapped_native_libraries"],"unmapped actual APK native library inventory")
    require({n.split("/")[0] for n in origins}==ABIS,"resolved APK native ABI set incomplete")
    require(local_selection is not None,"missing local SDK variant observations")
    return {"schema":"darkline-approved-external-runtime-signature-v2","app_commit":commit,"local_sdk_coordinate":COORD,"local_sdk_selection":local_selection,
            "components":normalized,"resolved_dependency_edges":runtime["resolved_dependency_edges"],
            "external_artifacts":out,"external_artifact_notices":notices,"apk_native_origins":origins,
            "scope":"actual external resolved artifact bytes, complete variant-observation multisets/counts and notice identities; source-owned SDK bytes independently verified in same run"}

def check_reviewed_runtime(approval,reports,commit,aar,apk):
    actual=runtime_signature(reports,commit,aar,apk)
    reviewed=jsonfile(approval/"RELEASE-RUNTIME-SIGNATURE.json")
    require(actual==reviewed,"actual resolved dependency/notice signature differs from independent approval")
    return {"runtime_signature_sha256":digest(approval/"RELEASE-RUNTIME-SIGNATURE.json"),
            **{n.replace(".json","_sha256").replace("-","_"):digest(reports/n) for n in ("resolved-runtime-inventory.json","runtime-notices-index.json","apk-library-inventory.json")}}

# Exact reviewed zero-code classifiers and resolved counterpart dependency chains.
ALIAS_CHAINS={"androidx.activity:activity-ktx:1.13.1":["androidx.activity:activity:1.13.1"],"androidx.collection:collection-ktx:1.6.0":["androidx.collection:collection:1.6.0","androidx.collection:collection-jvm:1.6.0"],"androidx.core:core-ktx:1.20.0":["androidx.core:core:1.20.0"],"androidx.lifecycle:lifecycle-common-java8:2.11.1":["androidx.lifecycle:lifecycle-common:2.11.1","androidx.lifecycle:lifecycle-common-jvm:2.11.1"],"androidx.lifecycle:lifecycle-runtime-ktx-android:2.11.1":["androidx.lifecycle:lifecycle-runtime:2.11.1","androidx.lifecycle:lifecycle-runtime-android:2.11.1"],"androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1":["androidx.lifecycle:lifecycle-viewmodel:2.11.1","androidx.lifecycle:lifecycle-viewmodel-android:2.11.1"],"androidx.savedstate:savedstate-ktx:1.5.0":["androidx.savedstate:savedstate:1.5.0","androidx.savedstate:savedstate-android:1.5.0"]}
def check_runtime_aliases(reports,commit,report,lock_sha):
    path=reports/"alias-class-source-correlation.json"
    a=jsonfile(path);runtime=jsonfile(reports/"resolved-runtime-inventory.json")
    require(a["schema"]=="darkline-runtime-alias-class-source-correlation-v1" and a["source_commit"]==commit and a["configuration"]=="releaseRuntimeClasspath","invalid alias proof scope")
    require(a["resolved_runtime_inventory_sha256"]==digest(reports/"resolved-runtime-inventory.json") and a["source_supplement_lock_sha256"]==lock_sha and a["source_sdk_aar_sha256"]==report["sdk_aar_sha256"] and a["unsigned_apk_sha256"]==report["unsigned_apk_sha256"],"alias proof input identity differs")
    require(a["alias_count"]==7 and a["all_aliases_have_no_own_runtime_payload"] is True and a["full_class_to_source_mapping_verified"] is False and a["public_release_approved"] is False,"alias proof incomplete or overclaims")
    rows=a["aliases"];require(len(rows)==7 and {r["alias"] for r in rows}==set(ALIAS_CHAINS),"exact seven reviewed aliases required")
    keys=("outer_classes","nested_classes","dex_entries","native_entries","resource_entries","asset_entries","unclassified_entries")
    for row in rows:
        alias=row["alias"];chain=[alias]+ALIAS_CHAINS[alias]
        require(row["dependency_chain"]==chain,"alias counterpart chain differs")
        for kind,coordinate in (("alias",alias),("counterpart",chain[-1])):
            aid=row[kind+"_artifact_id"];art=runtime["artifacts"][aid]
            require(art["coordinate"]==coordinate and art["size"]==row[kind+"_artifact_size"] and row[kind+"_source"]["coordinate"]==coordinate,"alias artifact/source identity differs")
            inv=row[kind+"_inventory"]
            require(all(type(inv[k]) is int and inv[k]>=0 for k in keys),"invalid alias inventory count")
        require(all(row["alias_inventory"][k]==0 for k in keys) and row["alias_inventory"]["own_runtime_payload_empty"] is True and row["alias_source"]["source_code_member_count"]==0,"alias runtime/source nonempty")
        require(row["counterpart_inventory"]["outer_classes"]+row["counterpart_inventory"]["nested_classes"]>0 and row["counterpart_source"]["source_code_member_count"]>0 and row["counterpart_has_classes"] is True and row["alias_empty_with_reviewed_counterpart"] is True,"alias counterpart missing")
    return digest(path)
def check_release_privacy(reports,commit,report):
    results={}
    for api in ("29","37.2"):
        base=reports/"runtime"/api
        proof=jsonfile(base/"runtime-acceptance.json")
        path=reports/"release-sip-probe"/api/"release-sip-privacy-proof.json"
        a=jsonfile(path)
        require(a["source_commit"]==commit==proof["source_commit"] and a["api"]==api and a["aar_sha256"]==report["sdk_aar_sha256"]==proof["aar_sha256"],"SIP privacy proof source/SDK differs")
        require(a["debug_apk_sha256_before"]==proof["debug_apk_sha256"] and a["unsigned_release_apk_sha256_before"]==report["unsigned_apk_sha256"] and a["original_test_apk_sha256"]==proof["test_apk_sha256"],"SIP privacy proof APK identity differs")
        require(SHA.fullmatch(a["overlay_test_apk_sha256"]) and a["overlay_test_apk_sha256"]!=a["original_test_apk_sha256"] and a["exit_status"]==0,"actual test-only overlay evidence absent")
        for field in ("actual_stale_dtmf_record_and_active_keyguard_test_passed","production_and_debug_apk_bytes_unchanged","test_overlay_restored"):
            require(a[field] is True,"SIP privacy probe failed: "+field)
        for field in ("physical_device_runtime_verified","signed_release_runtime_verified","source_package_complete","public_release_approved"):
            require(a[field] is False,"debug-only SIP proof overclaims")
        xml=path.with_name("privacy-probe-result.xml");regular(xml)
        require(xml.stat().st_size<=2*1024*1024,"SIP privacy XML unusually large")
        import xml.etree.ElementTree as ET
        matches=[c for c in ET.parse(xml).iter("testcase") if c.get("classname")=="com.darkline.phone.sip.SipLoopbackTest" and c.get("name")=="digestRegistrationOutgoingAndIncomingCallsWithRemoteToneAndPrivacyGuards"]
        require(len(matches)==1 and all(matches[0].find(k) is None for k in ("skipped","failure","error")),"actual passing SIP overlay testcase absent")
        results[api]={"report_sha256":digest(path),"test_xml_sha256":digest(xml)}
    return results

def entries(app,cache,manifest,commit,run,supplement=None,engineering=None):
    require(manifest.get("schema")=="darkline-corresponding-source-inventory-v1" and manifest.get("app_commit")==commit and manifest.get("source_cache_run_id")==run,"inventory revision mismatch")
    roots={"app":app,"cache":cache};rows={}
    if supplement is not None and supplement.is_dir():roots["supplement"]=supplement
    for e in manifest.get("files",[]):
        p=safe(e["path"]);require(p.parts[0] in roots and len(p.parts)>1,"bad inventory namespace")
        require(e["path"] not in rows and type(e["size"]) is int and 0<=e["size"]<=100_000_000 and SHA.fullmatch(e["sha256"]),"bad inventory row")
        f=roots[p.parts[0]].joinpath(*p.parts[1:])
        require(f.resolve().is_relative_to(roots[p.parts[0]].resolve()) and not any(q.is_symlink() for q in [f,*f.parents] if q!=roots[p.parts[0]].parent),"unsafe source entry")
        regular(f)
        require(f.stat().st_size==e["size"] and digest(f)==e["sha256"],"source bytes differ "+e["path"])
        require(f.stat().st_size<=100_000_000,"source file too large")
        b=f.read_bytes();require(b"\0" not in b and not b.startswith(b"version https://git-lfs.github.com/spec/") and not re.search(br"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$",b),"non-text or key material in source "+e["path"]);b.decode("utf-8")
        if e["path"] in PUBLIC_CA_PATHS:public_ca_payload(e["path"],b)
        if e["path"].startswith("supplement/") and p.suffix.lower()==".map":
            require(e["path"]=="supplement/graphics-path-release-inputs/graphics/graphics-path/src/main/cpp/libandroidx.graphics.path.map" and len(b)==85 and hashlib.sha256(b).hexdigest()=="bc338abd36eeb27059572903ad167cf4231a36ca92be4eae3574501aa83f0d8c","unreviewed graphics linker script")
        require(e.get("mode") in (420,493),"unreviewed file mode")
        rows[e["path"]]=(f,e)
    excluded=manifest.get("excluded_app_paths",{})
    require(isinstance(excluded,dict) and all(isinstance(k,str) and k.startswith("app/") and isinstance(v,str) and len(v.strip())>=12 for k,v in excluded.items()),"unreviewed app exclusion")
    require(not set(excluded)&set(rows),"included and excluded path")
    if engineering is None:
        expected=(tracked(app)-set(excluded))|cachepaths(cache)
    else:
        candidate,approved_excluded,_=engineering
        require(excluded==approved_excluded,"final app exclusion differs from verified engineering source archive")
        require({k for k in candidate if k.startswith("app/")}==tracked(app)-set(excluded),"engineering archive app inventory incomplete")
        expected=set(candidate)
        for name,e in candidate.items():
            require(name in rows and rows[name][1]==e,"final source inventory differs from engineering archive "+name)
    if "supplement" in roots:expected|={n.replace("cache/","supplement/",1) for n in cachepaths(roots["supplement"])}
    require(set(rows)==expected,"incomplete/redundant source inventory")
    require(set(excluded)<=tracked(app),"unknown excluded app path")
    require(sum(e["size"] for _,e in rows.values())<=350_000_000,"source inventory too large")
    return rows
def make_bundle(out,rows,inventory,notices,runtime_sig=None,supplement_lock=None):
    require(not out.exists(),"fresh source bundle required")
    with out.open("xb") as raw,gzip.GzipFile(fileobj=raw,filename="",mode="wb",mtime=0,compresslevel=9) as gz,tarfile.open(fileobj=gz,mode="w|",format=tarfile.PAX_FORMAT) as t:
        def add(name,f,mode):
            regular(f);e=tarfile.TarInfo(name)
            e.size=f.stat().st_size;e.mode=mode;e.mtime=0;e.uid=e.gid=0;e.uname=e.gname=""
            with f.open("rb") as stream:t.addfile(e,stream)
        for rel,(f,e) in sorted(rows.items()):add(rel,f,e["mode"])
        add("RELEASE-SOURCE-INVENTORY.json",inventory,420)
        add("THIRD_PARTY_NOTICES.txt",notices,420)
        if runtime_sig is not None:add("RELEASE-RUNTIME-SIGNATURE.json",runtime_sig,420)
        if supplement_lock is not None:add("RELEASE-SOURCE-SUPPLEMENT-LOCK.json",supplement_lock,420)
def bind(reports,repo,apk,commit,run):
    p=jsonfile(reports/"sdk-build-provenance.json")
    chain=jsonfile(reports/"sdk-derived-chain.json")
    runtime=jsonfile(reports/"source-sdk-emulator-acceptance.json")
    app=jsonfile(reports/"app-source-sdk-proof.json")
    prior=jsonfile(reports/"prerequisite-runs.json")
    require(prior["source_sha"]==commit and prior["source_cache_run_id"]==run and prior["actual_native_install_attested"] is True,"wrong native prerequisite")
    aar=repo/(STEM+".aar")
    a=digest(aar)
    require(p["coordinate"]==COORD and p["complete_abi_set"] is True and set(p["abis"])==ABIS and p["optional_audio_profile"]=="all","full local SDK proof missing")
    require(a==p["aar_sha256"]==chain["aar_sha256"]==runtime["aar_sha256"]==app["sdk_aar_sha256"],"SDK AAR hashes differ")
    require(chain["app_commit"]==runtime["source_commit"]==commit,"SDK/runtime source commit differs")
    require(runtime["android_emulator_runtime_verified"] is True and set(runtime["api_results"])=={"29","37.2"},"both actual emulator proofs required")
    require(runtime["sdk_proof_sha256"]==digest(reports/"sdk-build-provenance.json") and runtime["sdk_derived_chain_sha256"]==digest(reports/"sdk-derived-chain.json"),"runtime receipt binding differs")
    for api,e in runtime["api_results"].items():
        expected=reports/"runtime"/api/"runtime-acceptance.json"
        require(e["path"]==f"runtime/{api}/runtime-acceptance.json" and digest(expected)==e["sha256"],"runtime per-API receipt differs")
        api_proof=jsonfile(expected)
        require(api_proof["suite_status"]=={"ui":0,"backup":0,"sip":0},"required suite failed")
        privacy=subprocess.check_output(["python3","-B",str(Path(__file__).parent/"sdk-source/baseline-privacy-evidence.py"),"--output",str(expected.parent/"baseline-privacy")],text=True,timeout=30).strip()
        require(api_proof["baseline_privacy_proof_sha256"]==e["baseline_privacy_proof_sha256"]==privacy,"required baseline privacy evidence changed")
    for n,h in chain["files"].items():
        require(safe(n).as_posix()==n and digest(reports/n)==h,"derived chain file changed "+n)
    graph=(reports/"app-release-runtime-dependencies.txt").read_text()
    require("releaseRuntimeClasspath" in graph and COORD in graph and not re.search(r"(?:org\.linphone|com\.google\.(?:firebase|android\.gms)):",graph) and not re.search(r"\bFAILED\b|Could not resolve",graph),"release graph vendor/failure")
    require(digest(apk)==app["apk_sha256"],"unsigned APK differs from audited inventory")
    return {"sdk_coordinate":COORD,"sdk_aar_sha256":a,"unsigned_apk_sha256":digest(apk),"sdk_proof_sha256":digest(reports/"sdk-build-provenance.json"),"derived_chain_sha256":digest(reports/"sdk-derived-chain.json"),"runtime_proof_sha256":digest(reports/"source-sdk-emulator-acceptance.json"),"release_dependency_graph_sha256":digest(reports/"app-release-runtime-dependencies.txt")}
def same_apk(unsigned,signed):
    with zipfile.ZipFile(unsigned) as a,zipfile.ZipFile(signed) as b:
        def rows(z):
            names=[x.filename for x in z.infolist() if not x.is_dir()]
            require(len(names)==len(set(names)),"duplicate APK entries")
            r={}
            for n in names:
                with z.open(n) as f:r[n]=hashlib.file_digest(f,"sha256").hexdigest()
            return r
        require(rows(a)==rows(b),"signed APK ZIP payload differs from verified unsigned APK")
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--approval",type=Path,required=True);p.add_argument("--commit",required=True);p.add_argument("--source-run",required=True)
    p.add_argument("--mode",choices=("check","inventory","preview","prepare","signed"),required=True)
    p.add_argument("--app",type=Path);p.add_argument("--cache",type=Path);p.add_argument("--repo",type=Path);p.add_argument("--reports",type=Path);p.add_argument("--unsigned",type=Path);p.add_argument("--signed",type=Path);p.add_argument("--certificate");p.add_argument("--out",type=Path);p.add_argument("--approval-commit");p.add_argument("--exclusions",type=Path);p.add_argument("--candidate",type=Path)
    p.add_argument("--verification-only",action="store_true",help="Non-publishing verification scope only")
    a=p.parse_args()
    require(not a.verification_only or a.mode in ("check","prepare","signed"),"verification scope requires actual gate mode")
    if a.mode=="inventory":
        require(a.app and a.cache and a.out and a.candidate and a.reports and COMMIT.fullmatch(a.commit) and RUN.fullmatch(a.source_run),"inventory requires exact source inputs and actual engineering candidate/reports")
        require(not a.out.exists(),"fresh inventory destination required")
        require(subprocess.check_output(["git","-C",str(a.app),"rev-parse","HEAD"],text=True).strip()==a.commit,"inventory checkout differs")
        engineering=source_candidate(a.candidate,a.commit)
        candidate,exclusions,_=engineering
        require(a.exclusions is None or jsonfile(a.exclusions)==exclusions,"manual exclusions differ from exact engineering archive")
        roots={"app":a.app.resolve(),"cache":a.cache.resolve()};rows=[]
        supplement=(a.approval/"source-supplement").resolve()
        names=set(candidate)
        if supplement.is_dir():
            roots["supplement"]=supplement;names|={n.replace("cache/","supplement/",1) for n in cachepaths(supplement)}
        for name in sorted(names):
            pth=safe(name);f=roots[pth.parts[0]].joinpath(*pth.parts[1:]);regular(f)
            require(f.resolve().is_relative_to(roots[pth.parts[0]]) and not any(q.is_symlink() for q in (f,*f.parents)),"unsafe source path "+name)
            mode=candidate[name]["mode"] if name in candidate else (493 if f.stat().st_mode & stat.S_IXUSR else 420)
            rows.append({"path":name,"size":f.stat().st_size,"sha256":digest(f),"mode":mode})
        draft={"schema":"darkline-corresponding-source-inventory-v1","app_commit":a.commit,"source_cache_run_id":a.source_run,"files":rows,"excluded_app_paths":exclusions,"source_package_complete":False,"public_release_approved":False}
        entries(a.app.resolve(),a.cache.resolve(),draft,a.commit,a.source_run,a.approval/"source-supplement",engineering)
        sdk=jsonfile(a.reports/"sdk-build-provenance.json");app_runtime=jsonfile(a.reports/"app-source-sdk-proof.json")
        require(engineering[2]["engineering_candidate_aar_sha256"]==sdk["aar_sha256"]==app_runtime["sdk_aar_sha256"],"candidate SDK proof differs")
        signature=runtime_signature(a.reports,a.commit,sdk["aar_sha256"],app_runtime["apk_sha256"])
        with (a.approval/"RELEASE-RUNTIME-SIGNATURE.json").open("x") as signfile:json.dump(signature,signfile,indent=2,sort_keys=True);signfile.write("\n")
        a.out.write_text(json.dumps(draft,indent=2)+"\n")
        print("Candidate inventory only; completeness/rightsholder review not established")
        return
    if a.mode=="preview":
        require(a.app and a.cache and a.out and a.candidate and a.reports and COMMIT.fullmatch(a.commit) and RUN.fullmatch(a.source_run),"preview requires exact source inputs and actual engineering candidate/reports")
        require(not a.out.exists(),"fresh preview destination required")
        inventory=a.approval/"RELEASE-SOURCE-INVENTORY.json";notices=a.approval/"THIRD_PARTY_NOTICES.txt"
        engineering=source_candidate(a.candidate,a.commit)
        sdk=jsonfile(a.reports/"sdk-build-provenance.json");app_runtime=jsonfile(a.reports/"app-source-sdk-proof.json")
        require(engineering[2]["engineering_candidate_aar_sha256"]==sdk["aar_sha256"]==app_runtime["sdk_aar_sha256"],"candidate SDK proof differs")
        runtime_meta=check_reviewed_runtime(a.approval,a.reports,a.commit,sdk["aar_sha256"],app_runtime["apk_sha256"])
        rows=entries(a.app.resolve(),a.cache.resolve(),jsonfile(inventory),a.commit,a.source_run,a.approval/"source-supplement",engineering)
        a.out.mkdir(mode=0o700)
        lock=a.approval/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json"
        make_bundle(a.out/BUNDLE,rows,inventory,notices,a.approval/"RELEASE-RUNTIME-SIGNATURE.json",lock if lock.is_file() else None)
        print(json.dumps({"source_bundle_sha256":digest(a.out/BUNDLE),"notices_sha256":digest(notices),"inventory_sha256":digest(inventory),"runtime_signature_sha256":runtime_meta["runtime_signature_sha256"],"source_package_complete":False,"public_release_approved":False}))
        return
    app=approval(a.approval,a.commit,a.source_run,a.verification_only)
    if a.mode=="check":print("Independent verification request and exact source revision verified" if a.verification_only else "Independent approval record and exact source revision verified");return
    require(all((a.app,a.cache,a.repo,a.reports,a.candidate,a.unsigned,a.out,a.approval_commit)),"release binding inputs incomplete")
    require(COMMIT.fullmatch(a.approval_commit) and a.approval_commit!=a.commit,"approval must be separate immutable commit")
    require(subprocess.check_output(["git","-C",str(a.app),"rev-parse","HEAD"],text=True).strip()==a.commit,"source checkout differs")
    report=bind(a.reports,a.repo,a.unsigned,a.commit,a.source_run)
    engineering=source_candidate(a.candidate,a.commit)
    require(engineering[2]["engineering_candidate_aar_sha256"]==report["sdk_aar_sha256"],"engineering source candidate bound to another AAR")
    report.update(engineering[2]);report.update(check_reviewed_runtime(a.approval,a.reports,a.commit,report["sdk_aar_sha256"],report["unsigned_apk_sha256"]))
    ndk_path=a.reports/"installed-ndk-notices-proof.json";ndk=jsonfile(ndk_path)
    require(ndk["schema"]=="darkline-installed-ndk-notice-proof-v1" and ndk["source_commit"]==a.commit and ndk["ndk_version"]=="30.0.16248370" and ndk["source_supplement_lock_sha256"]==app["source_supplement_lock_sha256"],"installed NDK proof is not bound to this reviewed supplement/source")
    require(ndk["required_installed_notice_and_version_texts_exact_match"] is True and ndk["source_equivalence_approved"] is False and ndk["notices_complete"] is False and ndk["public_release_approved"] is False,"missing actual installed NDK notice text proof")
    required_ndk={"NOTICE","NOTICE.toolchain","toolchains/llvm/prebuilt/linux-x86_64/NOTICE","source.properties"}
    require(required_ndk<=set(ndk["files"]),"missing required exact installed NDK notice records")
    for n,e in ndk["files"].items():
        if e["status"]=="installed_bytes_exact_match":require(e["reviewed_sha256"]==e["installed_sha256"] and e["reviewed_size"]==e["installed_size"],"installed NDK notice identity differs "+n)
        else:require(n not in required_ndk and e["status"]=="optional_metadata_not_present_in_distribution","unverified required NDK notice "+n)
    report["installed_ndk_notice_proof_sha256"]=digest(ndk_path)
    report["alias_class_source_correlation_proof_sha256"]=check_runtime_aliases(a.reports,a.commit,report,app["source_supplement_lock_sha256"])
    report["debug_sip_privacy_probe_proofs"]=check_release_privacy(a.reports,a.commit,report)
    inventory=a.approval/"RELEASE-SOURCE-INVENTORY.json";notices=a.approval/"THIRD_PARTY_NOTICES.txt"
    manifest=jsonfile(inventory)
    if a.mode=="prepare":
        require(not a.out.exists(),"fresh release source directory required")
        rows=entries(a.app.resolve(),a.cache.resolve(),manifest,a.commit,a.source_run,a.approval/"source-supplement",engineering)
        a.out.mkdir(mode=0o700)
        make_bundle(a.out/BUNDLE,rows,inventory,notices,a.approval/"RELEASE-RUNTIME-SIGNATURE.json",a.approval/"RELEASE-SOURCE-SUPPLEMENT-LOCK.json")
        require(digest(a.out/BUNDLE)==app["source_bundle_sha256"],"generated source bundle differs from reviewed approval")
        (a.out/"THIRD_PARTY_NOTICES.txt").write_bytes(notices.read_bytes())
        result={"schema":"darkline-sdk-build-provenance-v2","app_commit":a.commit,"approval_commit":a.approval_commit,"source_cache_run_id":a.source_run,**report,"source_bundle_sha256":app["source_bundle_sha256"],"notices_sha256":app["notices_sha256"],"inventory_sha256":app["inventory_sha256"],"source_supplement_lock_sha256":app["source_supplement_lock_sha256"],"source_package_complete":not a.verification_only,"public_release_approved":not a.verification_only,"android_emulator_runtime_verified":True,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,"evidence":{n:jsonfile(a.reports/n) for n in ("sdk-build-provenance.json","sdk-derived-chain.json","source-sdk-emulator-acceptance.json","app-source-sdk-proof.json","prerequisite-runs.json","resolved-runtime-inventory.json","runtime-notices-index.json","apk-library-inventory.json","installed-ndk-notices-proof.json","alias-class-source-correlation.json","release-sip-probe/29/release-sip-privacy-proof.json","release-sip-probe/37.2/release-sip-privacy-proof.json")},"release_runtime_graph":(a.reports/"app-release-runtime-dependencies.txt").read_text()}
        if a.verification_only:
            result["schema"]="darkline-sdk-verification-provenance-v1"
            result["verification_only"]=True
            result["source_bundle_digest_verified"]=True
            result["publication_authorized"]=False
        (a.out/"sdk-build-provenance.json").write_text(json.dumps(result,indent=2)+"\n")
    else:
        require(a.signed and a.certificate==app["signing_certificate_sha256"],"APK signing certificate not approved")
        old=jsonfile(a.out/"sdk-build-provenance.json")
        if a.verification_only:
            require(old.get("schema")=="darkline-sdk-verification-provenance-v1" and old.get("verification_only") is True and old.get("publication_authorized") is False and old.get("public_release_approved") is False,"signed verification proof scope changed")
        else:
            require(old.get("schema")=="darkline-sdk-build-provenance-v2" and old.get("public_release_approved") is True,"stable proof scope changed")
        require(all(old.get(k)==v for k,v in report.items()) and old["app_commit"]==a.commit and old["approval_commit"]==a.approval_commit,"release proof changed between gate and signing")
        require(digest(a.out/BUNDLE)==app["source_bundle_sha256"] and digest(a.out/"THIRD_PARTY_NOTICES.txt")==app["notices_sha256"],"corresponding source package changed")
        same_apk(a.unsigned,a.signed)
        old["signed_apk_sha256"]=digest(a.signed);old["signing_certificate_sha256"]=a.certificate;old["signed_apk_payload_verified"]=True
        (a.out/"sdk-build-provenance.json").write_text(json.dumps(old,indent=2)+"\n")
    print("Release source and exact same-run SDK/application inputs verified")
if __name__=="__main__": main()
