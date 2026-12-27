#!/usr/bin/env python3
"""Materialize exact published SQLite 3.55.0 production amalgamation plus the
unchanged reviewed Belledonne vendor CMake wrapper. No shell, tests, media,
binary download, repo changes or release. Existing source cache stays intact."""
import argparse, hashlib, io, json, pathlib, re, stat, tempfile, urllib.request, zipfile

VERSION="3.55.0"
URL="https://sqlite.org/2026/sqlite-amalgamation-3550000.zip"
ARCHIVE_SIZE=3076745
ARCHIVE_SHA3="d1ae05ff834bde94ce8d795034d3727ea12fae09711b96703539ba580b824214"
SQLITE_C_SHA3="0ec0baba5c3f7d2a1b50193495f90d4336bf218d7d10ee29af0c7dedf16d3156"
SOURCE_ID="2026-12-07 14:18:39 c63252be05c68d554991a6c822b67595ea358916c16f2c27d1c611000e56a985"
VENDOR_COMMIT="ceb88c26e1bde0ab02b09d09cbb481d9baeeefc4"
CMAKE_SHA256="696243f072f2ddb7e6601792c1d9eb28c1692f8f8ce6c0f4885dd001b1ce8839"
CMAKE_BLOB="7a20add2e1947f6ef89d2049d24f854c6a2d4f5a"
PREFIX="sqlite-amalgamation-3550000/"
SOURCE_FILES=("sqlite3.c","sqlite3.h","sqlite3ext.h")
NOTICE_URL="https://sqlite.org/copyright.html"
def require(condition,message):
    if not condition:raise ValueError(message)
def sha(b):return hashlib.sha256(b).hexdigest()
def sha3(b):return hashlib.sha3_256(b).hexdigest()
def git_blob(b):return hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()
def record(name,b):
    return {"path":name,"size":len(b),"sha256":sha(b),"sha3_256":sha3(b),"git_blob_sha":git_blob(b)}
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        raise ValueError("Unexpected redirect from the pinned SQLite URL")
def obtain(args):
    if args.archive:
        require(args.archive.is_file() and not args.archive.is_symlink() and args.archive.stat().st_size==ARCHIVE_SIZE,"unexpected local source archive size/type")
        b=args.archive.read_bytes()
    else:
        opener=urllib.request.build_opener(NoRedirect)
        req=urllib.request.Request(URL,headers={"User-Agent":"DarkLine-reviewed-source/1.0","Accept-Encoding":"identity"})
        with opener.open(req,timeout=90) as r:
            require(r.geturl()==URL and r.status==200,"unexpected SQLite response URL/status")
            length=r.headers.get("Content-Length")
            require(not length or int(length)==ARCHIVE_SIZE,"unexpected source archive Content-Length")
            b=r.read(ARCHIVE_SIZE+1)
    require(len(b)==ARCHIVE_SIZE and sha3(b)==ARCHIVE_SHA3,"official archive SHA3-256 mismatch")
    return b
def extract(b,expected_files):
    require(len(b)==ARCHIVE_SIZE and sha3(b)==ARCHIVE_SHA3,"archive identity mismatch")
    with zipfile.ZipFile(io.BytesIO(b)) as z:
        entries=z.infolist()
        names={e.filename for e in entries}
        require(len(entries)==len(names) and names=={PREFIX}|{PREFIX+n for n in (*SOURCE_FILES,"shell.c")},"official archive inventory mismatch")
        for e in entries:
            mode=e.external_attr>>16
            require(not stat.S_ISLNK(mode) and not e.flag_bits&1,"non-regular or encrypted ZIP entry")
            require(e.file_size<=20*1024*1024,"ZIP entry exceeds bound")
            require(e.is_dir()==(e.filename==PREFIX),"unexpected ZIP directory")
            require(not mode or stat.S_IFMT(mode) in (0,stat.S_IFREG,stat.S_IFDIR),"unexpected ZIP mode")
        source={}
        for name in SOURCE_FILES:
            e=z.getinfo(PREFIX+name);payload=z.read(e)
            require(len(payload)==e.file_size,"truncated source")
            payload.decode("utf-8")
            require(record(name,payload)==expected_files[name],"per-file official source identity differs: "+name)
            source[name]=payload
        require(sha3(source["sqlite3.c"])==SQLITE_C_SHA3,"official sqlite3.c SHA3 mismatch")
        h=source["sqlite3.h"].decode("utf8")
        require(re.search(r'^\s*#\s*define\s+SQLITE_VERSION\s+"3\.55\.0"',h,re.M),"incorrect SQLite header version")
        require(re.search(r'^\s*#\s*define\s+SQLITE_SOURCE_ID\s+"'+re.escape(SOURCE_ID)+r'"',h,re.M),"incorrect SQLite source ID")
        return source
def wrapper(cache):
    p=cache/"source"/"CMakeLists.txt"
    require(p.is_file() and not p.is_symlink() and p.resolve().is_relative_to(cache.resolve()) and p.stat().st_size==2637,"missing ordinary vendor CMake file")
    b=p.read_bytes()
    require(git_blob(b)==CMAKE_BLOB and sha(b)==CMAKE_SHA256,"pinned vendor CMake wrapper changed")
    b.decode("utf8")
    return b
def materialize(args):
    manifest=json.loads((pathlib.Path(__file__).resolve().parent/"sqlite3-upstream-3550000-lock.json").read_text())
    require(manifest["sqlite_version"]==VERSION and manifest["sqlite_source_id"]==SOURCE_ID and manifest["archive_sha3_256"]==ARCHIVE_SHA3,"lock release identity differs")
    expected={r["path"]:r for r in manifest["files"]}
    require(set(expected)==set(SOURCE_FILES),"lock production file inventory differs")
    target=args.output.resolve()
    require(not target.exists() and target.parent.is_dir(),"fresh separate output directory required")
    cmake=wrapper(args.vendor_cache.resolve())
    source=extract(obtain(args),expected)
    source["CMakeLists.txt"]=cmake
    provenance={"schema":1,"component":"sqlite3-upstream","sqlite_version":VERSION,"sqlite_source_id":SOURCE_ID,"archive_url":URL,"archive_size":ARCHIVE_SIZE,"archive_sha3_256":ARCHIVE_SHA3,"vendor_wrapper_commit":VENDOR_COMMIT,"files":[record(n,b) for n,b in sorted(source.items())],"source_origins":{"CMakeLists.txt":{"git_commit":VENDOR_COMMIT,"license":"GPL-2.0-or-later"},"sqlite3.c":{"release":VERSION,"license":"SQLite public domain"},"sqlite3.h":{"release":VERSION,"license":"SQLite public domain"},"sqlite3ext.h":{"release":VERSION,"license":"SQLite public domain"}},"notice":{"sqlite_upstream":NOTICE_URL,"vendor_wrapper":"Retain original GPL-2.0-or-later text/copyright and applicable license notice"},"git_blob_sha_note":"For SQLite official ZIP sources this is computed byte identity, not a claimed Git tree or vendor commit.","omitted_archive_entry":"shell.c (not extracted, not a library build input)","materialized_bytes":sum(len(b) for b in source.values()),"source_package_complete":False,"android_build_verified":False,"public_release_approved":False}
    with tempfile.TemporaryDirectory(dir=target.parent,prefix=".sqlite-source-") as tmp:
        stage=pathlib.Path(tmp)/"replacement";(stage/"source").mkdir(parents=True)
        for n,b in source.items():(stage/"source"/n).write_bytes(b)
        (stage/"provenance.json").write_text(json.dumps(provenance,indent=2)+"\n")
        stage.rename(target)
    print(f"Materialized {len(source)} verified production source/build files at {target}; NOT a release")
def main():
    p=argparse.ArgumentParser(description=__doc__)
    group=p.add_mutually_exclusive_group(required=True);group.add_argument("--archive",type=pathlib.Path);group.add_argument("--download",action="store_true")
    p.add_argument("--vendor-cache",type=pathlib.Path,required=True);p.add_argument("--output",type=pathlib.Path,required=True)
    materialize(p.parse_args())
if __name__=="__main__":main()
