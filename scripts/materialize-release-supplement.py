#!/usr/bin/env python3
"""Materialize independently reviewed source-only supplement into a fresh tree.
No release approval, no credentials, and no unpinned download or fallback.
"""
import argparse,base64,hashlib,importlib.util,json,os,pathlib,re,shutil,stat,tempfile,time,urllib.error,urllib.parse,urllib.request,zipfile

Path=pathlib.Path;Pure=pathlib.PurePosixPath
HEX=re.compile(r"[0-9a-f]{64}\Z");COMMIT=re.compile(r"[0-9a-f]{40}\Z")
ID=re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,95}\Z")
MAX_TRANSPORT=64*1024**2;MAX_TEXT=32*1024**2;MAX_TOTAL=350*1024**2
DENY={".wav",".mp3",".ogg",".flac",".aac",".amr",".m4a",".wma",".mid",".midi",".mp4",".mkv",".webm",".mov",".avi",".mpg",".png",".jpg",".jpeg",".gif",".webp",".bmp",".ico",".bin",".pth",".pt",".onnx",".zip",".gz",".xz",".7z",".jar",".aar",".apk",".so",".a",".o",".class",".belr",".blr",".jks",".keystore",".p12",".pfx",".key",".pem"}
TEXT={".kt",".java",".kts",".xml",".json",".txt",".md",".rst",".properties",".yml",".yaml",".py",".sh",".patch",".diff",".gradle",".toml",".bat",".c",".h",".cpp",".cc",".cxx",".hpp",".hh",".s",".asm",".in",".cmake",".conf",".cfg",".proto",".aidl",".pro",".mf",".html",".htm",".css",".js",".m",".mm",".def",".gni",".gn",".bzl",".mk",".rs",".csv",".ts",".f",".f90",".inc",".ld",".list",".tmpl",".template",".mustache",".dox",".cmake.in"}
NAMES={"LICENSE","LICENCE","NOTICE","COPYING","COPYRIGHT","AUTHORS","README","OWNERS","CHANGELOG","PATENTS","FLOSSE","Makefile","BUILD","WORKSPACE","METADATA","MODULE","CMakeLists.txt","NOTICE.toolchain"}
SECRET_NAMES={".env","local.properties","key.properties","keystore.properties","google-services.json",".git"}
def require(ok,msg):
    if not ok:raise ValueError(msg)
def jsonfile(p):
    require(p.is_file() and not p.is_symlink(),"missing ordinary JSON "+str(p))
    def unique(rows):
        d={}
        for k,v in rows:
            require(k not in d,"duplicate JSON key "+k);d[k]=v
        return d
    return json.loads(p.read_text(encoding="utf-8"),object_pairs_hook=unique)
def sha(b):return hashlib.sha256(b).hexdigest()
def digest(p):
    require(p.is_file() and not p.is_symlink(),"missing regular file")
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def safe(rel,*,directory=False):
    require(isinstance(rel,str) and bool(rel) and not any(ord(c)<32 or ord(c)==127 for c in rel) and "\\" not in rel,"unsafe supplement path")
    p=Pure(rel)
    require(not p.is_absolute() and p.parts and p.as_posix()==rel and ".." not in p.parts and not any(x.lower() in SECRET_NAMES for x in p.parts),"unsafe supplement path "+rel)
    if not directory:
        require(p.suffix.lower() not in DENY,"binary/media/key path "+rel)
        require(p.suffix.lower() in TEXT or rel=="graphics-path-release-inputs/graphics/graphics-path/src/main/cpp/libandroidx.graphics.path.map" or p.name in NAMES or re.search(r"(?:^|/)META-INF/services/[A-Za-z_$][A-Za-z0-9_$.]*$",rel) or p.name.upper().startswith(("LICENSE.","LICENCE.","NOTICE.","COPYING.","README.","COPYRIGHT.","AUTHORS.","PATENTS.")),"unreviewed source text extension "+rel)
    return p
def text_payload(rel,b):
    safe(rel);require(len(b)<=MAX_TEXT and b"\0" not in b and not b.startswith(b"version https://git-lfs.github.com/spec/"),"binary, oversize or LFS input "+rel)
    b.decode("utf-8")
    if rel=="graphics-path-release-inputs/graphics/graphics-path/src/main/cpp/libandroidx.graphics.path.map":
        require(len(b)==85 and sha(b)=="bc338abd36eeb27059572903ad167cf4231a36ca92be4eae3574501aa83f0d8c","unreviewed graphics linker script")
    require(not re.search(br"(?mi)^-----BEGIN (?:[A-Z0-9 ]*?)PRIVATE KEY-----\r?$",b),"private key marker "+rel)
    return b
def identity(row,maxsize):
    require(type(row.get("size")) is int and 0<=row["size"]<=maxsize and isinstance(row.get("sha256"),str) and HEX.fullmatch(row["sha256"]),"invalid reviewed byte identity")
def approved_url(url,kind):
    require(isinstance(url,str) and len(url)<=2048,"invalid URL")
    p=urllib.parse.urlsplit(url);h=p.hostname or ""
    require(p.scheme=="https" and p.netloc==h and not p.fragment and "%" not in p.path and "\\" not in p.path and ".." not in Pure(p.path).parts and not any(ord(c)<32 for c in url),"unapproved source URL")
    # This exact classifier was range-inspected and contains 541 opaque generated entries;
    # never acquire the whole archive. The approved production source uses pinned direct texts instead.
    require(not p.path.endswith("/com/googlecode/libphonenumber/libphonenumber/9.0.46/libphonenumber-9.0.46-sources.jar"),"rejected opaque libphonenumber source archive")
    if h in {"repo.maven.apache.org","repo1.maven.org"}:
        require(kind=="zip" and p.path.startswith("/maven2/") and p.path.endswith("-sources.jar") and not p.query,"unapproved Maven source URL")
    elif h=="dl.google.com":
        require(kind=="zip" and p.path.startswith(("/dl/android/maven2/","/android/maven2/")) and p.path.endswith("-sources.jar") and not p.query,"unapproved Google Maven source URL")
    elif h in {"android.googlesource.com","chromium.googlesource.com","aomedia.googlesource.com","webrtc.googlesource.com"}:
        require(kind=="gitiles-text" and re.search(r"/\+/[0-9a-f]{40}/[^/].+",p.path) and p.query=="format=TEXT","unapproved immutable Gitiles text URL")
    elif h=="raw.githubusercontent.com":
        require(kind=="text" and re.fullmatch(r"/[^/]+/[^/]+/[0-9a-f]{40}/.+",p.path) and not p.query,"unapproved immutable GitHub text URL")
    else:raise ValueError("unapproved official source host "+h)
    return url

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):raise ValueError("source URL redirected; exact reviewed URL required")

def transport_limit(row):
    if row["kind"]=="gitiles-text" and "transport_size" not in row:
        # Gitiles transport is Base64; only the decoded pinned source bytes
        # matter. Bound encoded transfer to exact Base64 length + small whitespace.
        return 4*((row["size"]+2)//3)+4096
    return row["transport_size"]

def check_transport(row,p):
    n=p.stat().st_size;require(0<n<=transport_limit(row),"source transport size exceeds reviewed bound")
    if "transport_size" in row:require(n==row["transport_size"] and digest(p)==row["transport_sha256"],"source transport bytes differ "+row["id"])

def download_once(row,destination):
    url=approved_url(row["url"],row["kind"])
    opener=urllib.request.build_opener(NoRedirect())
    req=urllib.request.Request(url,headers={"User-Agent":"DarkLine-Phone-reviewed-source/1","Accept-Encoding":"identity"})
    h=hashlib.sha256();count=0
    with opener.open(req,timeout=60) as f,destination.open("xb") as out:
        require(f.status==200 and f.geturl()==url,"unexpected source transport")
        while chunk:=f.read(1024*1024):
            count+=len(chunk);require(count<=transport_limit(row),"source larger than exact approved transport")
            h.update(chunk);out.write(chunk)
    if "transport_size" in row:require(count==row["transport_size"] and h.hexdigest()==row["transport_sha256"],"source transport bytes differ "+row["id"])
    else:require(count>0,"empty source transport")

def download(row,destination):
    """Bounded retry for transient transport failure only; never retry/relax identity failures."""
    require(not destination.exists(),"fresh source transport destination required")
    for attempt in range(6):
        try:
            download_once(row,destination)
            return
        except urllib.error.HTTPError as exc:
            if exc.code not in (408,425,429,500,502,503,504) or attempt==5:raise
        except (urllib.error.URLError,TimeoutError,ConnectionResetError) as exc:
            if attempt==5:raise
        # The original attempt may have written an incomplete transport only.
        destination.unlink(missing_ok=True)
        # The URL, source lock, exact byte limits and all downstream hashes
        # stay unchanged. No redirects, media or fallback URL are permitted.
        time.sleep(min(30,2*(2**attempt)))

def lock_rows(lock,signature,commit):
    require(lock["schema"]=="darkline-release-source-supplement-lock-v1" and lock["app_commit"]==commit and COMMIT.fullmatch(commit),"supplement revision differs")
    require(lock["runtime_signature_sha256"]==signature["sha256"],"supplement does not bind exact approved runtime signature")
    expected=signature["data"]["external_artifacts"];bindings=lock["artifact_bindings"]
    require(set(bindings)==set(expected),"supplement binary artifact coverage differs")
    targets={};inputs={}
    for row in lock["inputs"]:
        sid=row["id"];require(ID.fullmatch(sid) and sid not in inputs,"duplicate/invalid source input ID");inputs[sid]=row
        kind=row["kind"];require(kind in {"zip","text","gitiles-text","inline-text"},"unknown supplement source kind")
        if kind!="inline-text":
            approved_url(row["url"],kind)
            if kind=="gitiles-text" and "transport_size" not in row:
                require("transport_sha256" not in row and isinstance(row.get("git_blob_sha1"),str) and COMMIT.fullmatch(row["git_blob_sha1"]),"unreviewed immutable Gitiles decoded source identity")
            else:require(type(row["transport_size"]) is int and 0<row["transport_size"]<=MAX_TRANSPORT and HEX.fullmatch(row["transport_sha256"]),"unreviewed transport identity")
        else:require("url" not in row,"inline text must not fetch")
        if kind=="zip":
            members=row["members"];require(isinstance(members,list) and members,"empty reviewed source archive")
            seen=set()
            for member in members:
                orig=member["path"];safe(orig);require(orig not in seen,"duplicate reviewed member");seen.add(orig);identity(member,MAX_TEXT)
                target=member.get("target")
                if target is None:
                    require(isinstance(member.get("omission_reason"),str) and len(member["omission_reason"].strip())>=12,"unreviewed source omission")
                else:
                    safe(target);require(target not in targets and member.get("mode",420) in (420,493),"duplicate target or unsafe archive mode")
                    targets[target]={"size":member["size"],"sha256":member["sha256"],"mode":member.get("mode",420)}
        else:
            target=row["target"];safe(target);identity(row,MAX_TEXT)
            require(target not in targets and row.get("mode",420) in (420,493),"duplicate target or unsafe text mode")
            targets[target]={"size":row["size"],"sha256":row["sha256"],"mode":row.get("mode",420)}
            if kind=="inline-text":
                b=row["text"].encode("utf-8");text_payload(target,b)
                require(len(b)==row["size"] and sha(b)==row["sha256"],"inline reviewed text identity differs")
    require(sum(x["size"] for x in targets.values())<=MAX_TOTAL,"supplement source inventory too large")
    for aid,b in bindings.items():
        e=expected[aid];require(b["coordinate"]==e["coordinate"] and b["binary_sha256"]==e["sha256"] and b["binary_size"]==e["size"],"supplement binding to resolved artifact bytes differs")
        ids=b["source_ids"];require(isinstance(ids,list) and len(ids)==len(set(ids)) and ids and all(x in inputs for x in ids),"missing reviewed binding source")
        require(any(inputs[x]["kind"] in {"zip","text","gitiles-text"} for x in ids),"artifact source binding is merely inline claim")
        group,name,version=e["coordinate"].split(":")
        primary=[inputs[x] for x in ids if inputs[x]["kind"]=="zip"]
        if e["coordinate"]=="com.googlecode.libphonenumber:libphonenumber:9.0.46":
            require(not primary and len(ids)==64 and all(inputs[x]["kind"]=="text" and inputs[x]["url"].startswith("https://raw.githubusercontent.com/google/libphonenumber/15ae408750dccae67aad8a4ecae13a014da7d3d2/") for x in ids),"libphonenumber requires the exact reviewed direct production code/XML/generator text set")
        else:
            path=f"/maven2/{group.replace(chr(46),chr(47))}/{name}/{version}/{name}-{version}-sources.jar"
            require(primary and all(urllib.parse.urlsplit(z["url"]).path.endswith(path) for z in primary),"primary source classifier URL differs from exact resolved GAV")
    return inputs,targets

def materialize(inputs,targets,output,fetch=download):
    require(not output.exists() and output.parent.is_dir(),"fresh source supplement destination required")
    with tempfile.TemporaryDirectory(prefix=".reviewed-supplement-",dir=output.parent) as tmp:
        root=Path(tmp);result=root/"tree";result.mkdir()
        def put(target,b):
            e=targets[target];text_payload(target,b);require(len(b)==e["size"] and sha(b)==e["sha256"],"source member bytes differ "+target)
            p=result/safe(target);p.parent.mkdir(parents=True,exist_ok=True)
            with p.open("xb") as f:f.write(b)
            p.chmod(e["mode"])
        for sid,row in sorted(inputs.items()):
            kind=row["kind"]
            if kind=="inline-text":put(row["target"],row["text"].encode("utf-8"));continue
            wire=root/"transport";fetch(row,wire)
            check_transport(row,wire)
            if kind=="zip":
                want={e["path"]:e for e in row["members"]};seen=set();entries=set();total=0
                with zipfile.ZipFile(wire) as z:
                    for i in z.infolist():
                        n=i.filename.rstrip("/") if i.is_dir() else i.filename
                        safe(n,directory=i.is_dir())
                        require(n not in entries and not (i.flag_bits&1),"duplicate/encrypted source archive member");entries.add(n)
                        mode=stat.S_IFMT(i.external_attr>>16)
                        require(mode in (0,stat.S_IFDIR if i.is_dir() else stat.S_IFREG),"source archive contains symlink/nonregular member")
                        if i.is_dir():continue
                        require(n in want and n not in seen,"unexpected source archive member "+n);seen.add(n)
                        e=want[n];require(i.file_size==e["size"] and i.file_size<=MAX_TEXT,"source member size changed")
                        total+=i.file_size;require(total<=MAX_TOTAL,"source archive expands beyond bound")
                        with z.open(i) as f:b=f.read(MAX_TEXT+1)
                        text_payload(n,b);require(len(b)==e["size"] and sha(b)==e["sha256"],"source member hash changed "+n)
                        if e.get("target") is not None:put(e["target"],b)
                require(seen==set(want),"reviewed source archive member missing")
            else:
                b=wire.read_bytes()
                if kind=="gitiles-text":b=base64.b64decode(re.sub(rb"\s+",b"",b),validate=True)
                if "git_blob_sha1" in row:require(hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()==row["git_blob_sha1"],"immutable source Git blob identity differs")
                put(row["target"],b)
            wire.unlink()
        actual={f.relative_to(result).as_posix() for f in result.rglob("*") if f.is_file()}
        require(actual==set(targets),"supplement output inventory differs")
        for rel,e in targets.items():
            f=result/safe(rel);require(f.stat().st_size==e["size"] and digest(f)==e["sha256"] and stat.S_IMODE(f.stat().st_mode)==e["mode"],"supplement output changed "+rel)
        result.rename(output)
    print("Verified source-only supplement:",len(targets),"regular text files;",sum(e["size"] for e in targets.values()),"bytes. No legal approval inferred.")

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--lock",type=Path,required=True);p.add_argument("--signature",type=Path,required=True);p.add_argument("--commit",required=True)
    p.add_argument("--reports",type=Path);p.add_argument("--output",type=Path);p.add_argument("--check-lock",action="store_true")
    a=p.parse_args();lock=jsonfile(a.lock);sig={"data":jsonfile(a.signature),"sha256":digest(a.signature)}
    require(sig["data"]["schema"]=="darkline-approved-external-runtime-signature-v2" and sig["data"]["app_commit"]==a.commit,"runtime signature revision differs")
    inputs,targets=lock_rows(lock,sig,a.commit)
    if a.check_lock:print("Reviewed supplement lock schema and artifact coverage verified; no downloads");return
    require(a.reports and a.output,"actual release runtime reports and fresh destination required")
    path=Path(__file__).with_name("release-source-gate-v2.py");spec=importlib.util.spec_from_file_location("runtime_gate",path);gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
    sdk=jsonfile(a.reports/"sdk-build-provenance.json");app=jsonfile(a.reports/"app-source-sdk-proof.json")
    actual=gate.runtime_signature(a.reports,a.commit,sdk["aar_sha256"],app["apk_sha256"])
    require(actual==sig["data"],"actual release runtime signature differs; no source downloads")
    materialize(inputs,targets,a.output)
if __name__=="__main__":main()
