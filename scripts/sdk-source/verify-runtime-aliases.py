#!/usr/bin/env python3
"""Prove whether seven reviewed AndroidX source aliases have an empty runtime payload.
Inspect only exact already-resolved local artifacts. No network, copied classes, or release approval.
"""
import argparse, hashlib, io, json, pathlib, re, stat, sys, xml.etree.ElementTree as ET, zipfile

MANIFEST_SHA="566ad1a80220026d05099562645ce968ff0e7c36cde22634332605bb34cc3eff"
LICENSE_SHA="809fa1ed21450f59827d1e9aec720bbc4b687434fa22283c6cb5dd82a47ab9c0"
# Exact release-classifier source identities reviewed against dfc source supplement.
CASES=[
("androidx.activity:activity-ktx:1.13.1",["androidx.activity:activity:1.13.1"],
 "e3201cf6c56fade2fc70e2f70408260992b83ddf0ccf4b69221a98ae26c02d74",4406,"activity/activity-ktx",
 "70b854a8c9aaa0c41b532a2c7fe8f30a54a1dbe4ff26c1ba9d4f0742d74956c5",69388,29),
("androidx.collection:collection-ktx:1.6.0",["androidx.collection:collection:1.6.0","androidx.collection:collection-jvm:1.6.0"],
 "335a9cd93dcb4afab7c4daa34d5d4e24b38443ccef4ae5fffdfd6cf4f718b01e",4426,"collection/collection-ktx",
 "6cbe955cd2f5f71c416d4bdf67efcd42916dfaf681c8cb59e256e8cece87eaa8",296137,61),
("androidx.core:core-ktx:1.20.0",["androidx.core:core:1.20.0"],
 "fb591a23600d0c3dd2b8ad3c330bf830ff607fd9e751303173a8180af211e2d5",4366,"core/core-ktx",
 "651e6333d44e99bca1bb3040df9e63d83db0a9e12736d3ede758cb6ffb8be66e",1106337,368),
("androidx.lifecycle:lifecycle-common-java8:2.11.1",["androidx.lifecycle:lifecycle-common:2.11.1","androidx.lifecycle:lifecycle-common-jvm:2.11.1"],
 "895e71679cd319db8140664d650af6695b0530f5896be9b8ecccd24cc4f6674f",4452,"lifecycle/lifecycle-common-java8",
 "5865f0584cd7b3d5769a46b4d0ad2486a73ca681450997cea45a574dae5865fc",33095,21),
("androidx.lifecycle:lifecycle-runtime-ktx-android:2.11.1",["androidx.lifecycle:lifecycle-runtime:2.11.1","androidx.lifecycle:lifecycle-runtime-android:2.11.1"],
 "c5df5b7bfa9c6d61ef14047bd9de207db688188c0d5d7b5f5c4ad6613806b1fc",4448,"lifecycle/lifecycle-runtime-ktx",
 "565e41359809327b2f5244078e58bd4a5f71db15c3ffb641c61b9ededb7f29cf",27309,12),
("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1",["androidx.lifecycle:lifecycle-viewmodel:2.11.1","androidx.lifecycle:lifecycle-viewmodel-android:2.11.1"],
 "f15c9fbd9ade832f04d2deed9cdc1732697e63b8c34ffae0ada712197abcc6ec",4456,"lifecycle/lifecycle-viewmodel-ktx",
 "3ba1dccabb890c96053b81817f92065a309ea979e2ef77e4168c4596d966392b",45152,28),
("androidx.savedstate:savedstate-ktx:1.5.0",["androidx.savedstate:savedstate:1.5.0","androidx.savedstate:savedstate-android:1.5.0"],
 "b1e8d78600a68fb3c0029793146ac07ea0335819f813554e85c568caa35cb5e4",4426,"savedstate/savedstate-ktx",
 "683756e88459e2795bf0742603ce02637a9a1d8348c95d901698fc009156782c",61171,34),
]
HEX=re.compile(r"[a-f0-9]{64}\Z")
COMMIT=re.compile(r"[a-f0-9]{40}\Z")
GAV=re.compile(r"[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+\Z")
MAX_JAR=64*1024*1024
MAX_META=2*1024*1024
MAX_ENTRIES=50000
ANDROID="{http://schemas.android.com/apk/res/android}"
# Exact observed empty packaging placeholders from the seven reviewed alias
# binaries. No wildcard exemption: bind artifact SHA, outer path, size, bytes
# and semantic emptiness. Other resources or rules remain runtime payload.
EMPTY_RESOURCE=(63,"0aed495e21a70cab045e3b4792a02f2c7ad68fc1687d73474a09db0b269bc041","empty-resources")
EMPTY_RULE=(80,"db29be5ef4f07d01dcee3de1e69ba80ce066af8280ca81cd91078d2d320cfaa3","comment-only-rules")
REVIEWED_EMPTY_ALIAS_ENTRIES={
    "193a7f28bfb54b8b7b39c241452b136c6c3bdaf68f2953c1176de4a05a2d1783":{"res/values/values.xml":EMPTY_RESOURCE},
    "9b37dab1d25a6bf1e300740bde8772ecfda2d45fdfbc72382b1e0317b4b57b8d":{"res/values/values.xml":EMPTY_RESOURCE},
    "9319f246bb273721a50cd03b50536cbb29f01694ce4df3c132787946dbb32070":{"res/values/values.xml":EMPTY_RESOURCE},
    "1de99f31e90d55828e1f00f856274410e6e3e997605a40d478e7065c38b3252e":{"res/values/values.xml":EMPTY_RESOURCE},
    "939b4a8697640e77d83e4e8b4c4a9d18f8130198c5961194af8dd9db9dc7c353":{"META-INF/proguard/androidx-collection-collection-ktx.pro":EMPTY_RULE},
}

def require(ok,msg):
    if not ok:raise ValueError(msg)
def sha(b):return hashlib.sha256(b).hexdigest()
def digest(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def read_json(p):return json.loads(p.read_text(encoding="utf-8"))
def safe_name(n):
    require(isinstance(n,str) and n and not any(x in n for x in ("\\","\0",":")),"unsafe archive/member path")
    p=pathlib.PurePosixPath(n.rstrip("/"))
    require(p.parts and not p.is_absolute() and p.as_posix()==n.rstrip("/") and ".." not in p.parts,"unsafe archive/member path")
    return p
def entries(z):
    all_entries=z.infolist();require(len(all_entries)<=MAX_ENTRIES,"archive member count limit")
    seen=set();out=[]
    for e in all_entries:
        p=safe_name(e.filename);key=p.as_posix()
        require(key not in seen and not e.flag_bits&1,"duplicate or encrypted archive member")
        require(stat.S_IFMT(e.external_attr>>16) in (0,stat.S_IFDIR if e.is_dir() else stat.S_IFREG),"nonregular archive member")
        seen.add(key)
        if not e.is_dir():out.append(e)
    return out
def raw_text(z,e):
    require(e.file_size<=MAX_META,"metadata member exceeds limit")
    b=z.read(e);require(len(b)==e.file_size and b"\0" not in b,"invalid metadata bytes")
    s=b.decode("utf-8")
    require(all(ord(c)>=32 or c in "\t\r\n\f" for c in s),"nontext metadata bytes")
    return b,s
def minimal_android_manifest(b):
    require(b"<!DOCTYPE" not in b.upper() and b"<!ENTITY" not in b.upper(),"manifest DTD/entity prohibited")
    r=ET.fromstring(b)
    if r.tag!="manifest" or set(r.attrib)-{"package",ANDROID+"versionCode",ANDROID+"versionName"}:return False
    if (r.text or "").strip():return False
    for c in r:
        if (c.text or "").strip() or (c.tail or "").strip() or list(c):return False
        if c.tag=="uses-sdk":
            if set(c.attrib)-{ANDROID+"minSdkVersion",ANDROID+"targetSdkVersion",ANDROID+"maxSdkVersion"}:return False
        elif c.tag=="application":
            if c.attrib:return False
        else:return False
    return True
def metadata(z,e,scope):
    n=e.filename;low=n.lower()
    # Metadata is not executable classes/resources. Only narrow known types;
    # no arbitrary META-INF wildcard or unparsed nonempty Kotlin module records.
    if n=="AndroidManifest.xml" and not scope:
        b,s=raw_text(z,e)
        if not minimal_android_manifest(b):return None
    elif n=="META-INF/MANIFEST.MF":
        b,s=raw_text(z,e)
        if not all(not l.strip() or l.split(":",1)[0] in ("Manifest-Version","Created-By","Automatic-Module-Name","Build-Jdk-Spec") for l in s.splitlines()):return None
    elif re.fullmatch(r"META-INF/androidx/[A-Za-z0-9_./+-]+/LICENSE\.txt",n) or n in ("META-INF/LICENSE","META-INF/LICENSE.txt","META-INF/LICENSE.md"):
        b,s=raw_text(z,e)
        if sha(b)!=LICENSE_SHA:return None
    elif re.fullmatch(r"META-INF/androidx\.[A-Za-z0-9_.+-]+\.version",n):
        b,s=raw_text(z,e)
        if len(b)>128 or not re.fullmatch(r"[0-9A-Za-z.+_-]+",s.strip()):return None
    elif n=="META-INF/com/android/build/gradle/aar-metadata.properties" and not scope:
        b,s=raw_text(z,e)
        if not all(not l.strip() or l.startswith("#") or re.fullmatch(r"[A-Za-z0-9_.-]+=[A-Za-z0-9_.+-]+",l) for l in s.splitlines()):return None
    elif n in ("R.txt","public.txt","proguard.txt","consumer-rules.pro") and not scope:
        b,s=raw_text(z,e)
        if n in ("R.txt","public.txt") and s.strip():return None
        if n in ("proguard.txt","consumer-rules.pro") and not all(not l.strip() or l.lstrip().startswith("#") for l in s.splitlines()):return None
    else:return None
    return {"entry":scope+n,"size":len(b),"sha256":sha(b)}

def reviewed_empty_alias_metadata(z,e,scope,alias_sha):
    if scope or alias_sha is None:return None
    spec=REVIEWED_EMPTY_ALIAS_ENTRIES.get(alias_sha,{}).get(e.filename)
    if spec is None:return None
    size,hh,kind=spec
    if e.file_size!=size:return None
    b,s=raw_text(z,e)
    if sha(b)!=hh:return None
    if kind=="empty-resources":
        if b"<!DOCTYPE" in b.upper() or b"<!ENTITY" in b.upper():return None
        root=ET.fromstring(b)
        if root.tag!="resources" or root.attrib or list(root) or (root.text or "").strip() or (root.tail or "").strip():return None
    elif kind=="comment-only-rules":
        if not all(not line.strip() or line.lstrip().startswith("#") for line in s.splitlines()):return None
    else:return None
    return {"entry":e.filename,"size":size,"sha256":hh,"classification":kind,"reviewed_alias_artifact_sha256":alias_sha}

def inspect_artifact(path,reviewed_alias_sha=None):
    """Observe local ZIP structure: no extracted classes/assets; inspect bounded nested JARs."""
    if reviewed_alias_sha is not None:
        require(HEX.fullmatch(reviewed_alias_sha) and digest(path)==reviewed_alias_sha,"alias classifier artifact identity differs")
    counts={"outer_classes":0,"nested_classes":0,"dex_entries":0,"native_entries":0,"resource_entries":0,"asset_entries":0,"unclassified_entries":0}
    metadata_rows=[];unclassified=[];nested_jars=[]
    def scan(z,scope,allow_nested):
        for e in entries(z):
            n=e.filename;low=n.lower()
            placeholder=reviewed_empty_alias_metadata(z,e,scope,reviewed_alias_sha)
            if placeholder is not None:
                metadata_rows.append(placeholder)
                continue
            if low.endswith(".class"):
                with z.open(e) as f:require(e.file_size>=8 and f.read(4)==b"\xca\xfe\xba\xbe","invalid class header")
                counts["nested_classes" if scope else "outer_classes"]+=1
            elif low.endswith(".dex"):counts["dex_entries"]+=1
            elif low.endswith(".so") or low.startswith(("jni/","lib/")) and low.endswith((".a",".dll",".dylib")):counts["native_entries"]+=1
            elif low.startswith(("res/","resources/","aidl/","prefab/")) or low.endswith(".arsc") or low in ("resources.pb","r.jar"):counts["resource_entries"]+=1
            elif low.startswith("assets/"):counts["asset_entries"]+=1
            elif allow_nested and (n=="classes.jar" or re.fullmatch(r"libs/[^/]+\.jar",n)):
                require(e.file_size<=MAX_JAR,"nested runtime JAR exceeds limit")
                raw=z.read(e);require(len(raw)==e.file_size,"nested runtime JAR size differs")
                prev=counts["nested_classes"]
                with zipfile.ZipFile(io.BytesIO(raw)) as child:scan(child,n+"!/",False)
                nested_jars.append({"entry":n,"size":len(raw),"sha256":sha(raw),"class_count":counts["nested_classes"]-prev})
            else:
                row=metadata(z,e,scope)
                if row is None:
                    counts["unclassified_entries"]+=1
                    # Names from verified external archive, no private runner filesystem paths.
                    # Unknown name hashes avoid exposing unexpected arbitrary embedded identifiers.
                    unclassified.append({"entry_name_sha256":sha((scope+n).encode()),"size":e.file_size})
                else:metadata_rows.append(row)
    with zipfile.ZipFile(path) as z:scan(z,"",path.suffix.lower()==".aar")
    return counts|{"nested_jars":nested_jars,"metadata_entries":metadata_rows,
                  "unclassified":unclassified,"own_runtime_payload_empty":not any(counts.values())}

def one_local(raw,prior,coord):
    """Bind exact runtime report identity and every fresh observed local artifact path."""
    matches=[(a,e) for a,e in prior["artifacts"].items() if e["coordinate"]==coord]
    require(len(matches)==1,"expected one exact selected binary artifact for "+coord)
    aid,x=matches[0];require(aid==coord+"/"+x["filename"]+"/"+x["sha256"] and HEX.fullmatch(x["sha256"]),"invalid prior artifact identity")
    rows=[a for a in raw["artifacts"] if a["coordinate"]==coord]
    require(len(rows)==x["resolution_occurrence_count"] and rows,"fresh selected observation count differs for "+coord)
    roots=[pathlib.Path(raw[k]).resolve() for k in ("gradleHome","localSdkRepo")]
    require(all(p.is_dir() for p in roots),"missing exact local runtime roots")
    observations=lambda values:sorted(json.dumps({"variant":v["variant"],"attributes":v["attributes"]},sort_keys=True) for v in values)
    require(observations(rows)==observations(x["variant_observations"]),"fresh selected variant observations differ for "+coord)
    paths=[]
    for a in rows:
        require((a["filename"],a["size"],a["sha256"])==(x["filename"],x["size"],x["sha256"]),"fresh artifact identity differs for "+coord)
        p=pathlib.Path(a["path"]);r=p.resolve()
        require(p.is_absolute() and p==r and not p.is_symlink() and r.is_file() and any(r.is_relative_to(q) for q in roots),"unverified local artifact access for "+coord)
        require(r.name==x["filename"] and r.suffix.lower() in (".jar",".aar") and r.stat().st_size==x["size"] and digest(r)==x["sha256"],"local artifact bytes differ for "+coord)
        paths.append(r)
    return aid,x,paths[0]

def source_url(coord):
    g,a,v=coord.split(":");return "https://dl.google.com/dl/android/maven2/"+g.replace(".","/")+"/"+a+"/"+v+"/"+a+"-"+v+"-sources.jar"
def source_receipt(lock,supplement,artifact_id,coord,expected_sha,expected_size,expected_sources,alias_license=None):
    bound=lock["artifact_bindings"][artifact_id]
    require(bound["coordinate"]==coord and bound["binary_sha256"]==artifact_id.rsplit("/",1)[1],"source binding binary differs for "+coord)
    byid={x["id"]:x for x in lock["inputs"]}
    matches=[byid[i] for i in bound["source_ids"] if byid[i].get("url")==source_url(coord) and byid[i]["kind"]=="zip"]
    require(len(matches)==1,"missing exact source classifier binding for "+coord)
    x=matches[0];require(x["transport_sha256"]==expected_sha and x["transport_size"]==expected_size,"source classifier identity differs for "+coord)
    members={r["path"]:r for r in x["members"]};require(len(members)==len(x["members"]),"duplicate reviewed source member")
    code=[r for p,r in members.items() if pathlib.PurePosixPath(p).suffix.lower() in (".kt",".java",".aidl",".c",".cpp",".cc",".h",".hpp",".proto")]
    require(len(code)==expected_sources,"source code count differs for "+coord)
    def materialized(r):
        target=r.get("target")
        require(isinstance(target,str),"required source member was omitted for "+coord)
        p=supplement/safe_name(target);q=p.resolve()
        require(q.is_relative_to(supplement) and p==q and q.is_file() and not p.is_symlink() and q.stat().st_size==r["size"] and digest(q)==r["sha256"],"source member bytes differ for "+coord)
    if alias_license is not None:
        exact={"META-INF/MANIFEST.MF":(25,MANIFEST_SHA),"META-INF/androidx/"+alias_license+"/LICENSE.txt":(10175,LICENSE_SHA)}
        require(set(members)==set(exact),"alias source classifier is not exact manifest/license-only")
        for name,(size,hh) in exact.items():
            r=members[name];require((r["size"],r["sha256"])==(size,hh),"alias source member identity differs")
            # Manifest may be explicitly omitted from source bundle as non-source metadata;
            # materializer still verified its exact archived bytes.
            if name.endswith("LICENSE.txt") or r.get("target") is not None:materialized(r)
    else:
        for r in code:materialized(r)
    return {"coordinate":coord,"source_url":x["url"],"source_classifier_sha256":expected_sha,"source_member_count":len(members),"source_code_member_count":len(code)}

def graph_chain(raw,prior,chain):
    edges=lambda rows:{(x["from"],x["to"]) for x in rows if x["constraint"] is False}
    need=set(zip(chain,chain[1:]))
    require(need<=edges(raw["dependencies"]) and need<=edges(prior["resolved_dependency_edges"]),"alias-to-counterpart dependency edges differ")
    for c in chain[1:-1]:
        require(prior["components"][c]["metadata_only_no_selected_artifact"] is True and not any(a["coordinate"]==c for a in raw["artifacts"]),"intermediate module ceased to be metadata-only")

def classify(raw,prior,lock,supplement,cases=CASES):
    require(raw["configuration"]==prior["configuration"]=="releaseRuntimeClasspath","wrong runtime configuration")
    require(prior["graph_artifact_inventory_verified"] is True,"actual runtime inventory not verified")
    require(lock["schema"]=="darkline-release-source-supplement-lock-v1" and lock["app_commit"]==prior["app_commit"],"source lock revision mismatch")
    output=[]
    for coord,via,s_hash,s_size,license_path,c_hash,c_size,c_code in cases:
        chain=[coord]+via;graph_chain(raw,prior,chain)
        alias_id,alias_bin,alias=one_local(raw,prior,coord)
        counterpart_id,counterpart_bin,counterpart=one_local(raw,prior,via[-1])
        alias_source=source_receipt(lock,supplement,alias_id,coord,s_hash,s_size,0,license_path)
        counterpart_source=source_receipt(lock,supplement,counterpart_id,via[-1],c_hash,c_size,c_code)
        for aid,e in ((alias_id,alias_bin),(counterpart_id,counterpart_bin)):
            require(lock["artifact_bindings"][aid]["binary_size"]==e["size"],"source binding binary size differs")
        ai=inspect_artifact(alias,alias_bin["sha256"]);ci=inspect_artifact(counterpart)
        counterpart_classes=ci["outer_classes"]+ci["nested_classes"]
        ok=ai["own_runtime_payload_empty"] and counterpart_classes>0 and counterpart_source["source_code_member_count"]>0
        output.append({"alias":coord,"dependency_chain":chain,
                       "alias_artifact_id":alias_id,"alias_artifact_size":alias_bin["size"],
                       "alias_source":alias_source,"alias_inventory":ai,
                       "counterpart_artifact_id":counterpart_id,"counterpart_artifact_size":counterpart_bin["size"],
                       "counterpart_source":counterpart_source,"counterpart_inventory":ci,
                       "counterpart_has_classes":counterpart_classes>0,"alias_empty_with_reviewed_counterpart":ok})
    return output

def main():
    p=argparse.ArgumentParser(description=__doc__)
    for k in ("private-gradle-inventory","reports","lock","supplement","output"):p.add_argument("--"+k,type=pathlib.Path,required=True)
    p.add_argument("--commit",required=True);a=p.parse_args()
    require(COMMIT.fullmatch(a.commit),"invalid source commit")
    require(not a.output.exists(),"fresh alias report required")
    prior_file=a.reports/"resolved-runtime-inventory.json";prior=read_json(prior_file);lock=read_json(a.lock)
    require(prior["app_commit"]==a.commit and lock["app_commit"]==a.commit,"runtime/source lock revision differs")
    rows=classify(read_json(a.private_gradle_inventory),prior,lock,a.supplement.resolve())
    ok=len(rows)==7 and all(x["alias_empty_with_reviewed_counterpart"] for x in rows)
    out={"schema":"darkline-runtime-alias-class-source-correlation-v1","source_commit":a.commit,
         "configuration":"releaseRuntimeClasspath","resolved_runtime_inventory_sha256":digest(prior_file),
         "source_supplement_lock_sha256":digest(a.lock),"source_sdk_aar_sha256":prior["source_sdk_aar_sha256"],
         "unsigned_apk_sha256":prior["app_apk_sha256"],"alias_count":len(rows),"all_aliases_have_no_own_runtime_payload":ok,
         "full_class_to_source_mapping_verified":False,"public_release_approved":False,"aliases":rows,
         "scope":"Verified exact local artifact bytes, archive class/resource emptiness and actual counterpart dependency edges plus bound official source classifier. Not a byte-equivalent upstream rebuild or full class-to-source proof."}
    with a.output.open("x",encoding="utf8") as f:f.write(json.dumps(out,sort_keys=True,indent=2)+"\n")
    print("Reviewed AndroidX aliases:",len(rows),"with no own runtime payload and source counterpart:",sum(x["alias_empty_with_reviewed_counterpart"] for x in rows))
    if not ok:
        # Only fixed reviewed GAV and numeric payload counts; no paths/raw bytes.
        for row in rows:
            if not row["alias_empty_with_reviewed_counterpart"]:
                ai=row["alias_inventory"]
                summary={k:ai[k] for k in ("outer_classes","nested_classes","dex_entries","native_entries","resource_entries","asset_entries","unclassified_entries")}
                print("Alias correlation failed:",row["alias"],json.dumps(summary,sort_keys=True),"counterpart_has_classes:",row["counterpart_has_classes"],file=sys.stderr)
        raise ValueError("alias runtime/source correlation failed; inspect text report")
if __name__=="__main__":
    try:main()
    except (ValueError,OSError,KeyError,TypeError,zipfile.BadZipFile,ET.ParseError,UnicodeError) as exc:
        # Do not print private Gradle filesystem paths or arbitrary underlying exception text.
        print("Alias proof failed closed:",type(exc).__name__,file=sys.stderr);sys.exit(1)
