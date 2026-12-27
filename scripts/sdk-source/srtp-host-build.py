#!/usr/bin/env python3
"""Direct host-only C99 build from reviewed, hash-verified SRTP source; not Android."""
import argparse
import hashlib
import json
import pathlib
import platform
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent
PLAN = json.loads((ROOT/"srtp-source-plan.json").read_text())
SOURCES = """
srtp/srtp.c
crypto/cipher/cipher.c
crypto/cipher/cipher_test_cases.c
crypto/cipher/null_cipher.c
crypto/cipher/aes.c
crypto/cipher/aes_icm.c
crypto/hash/auth.c
crypto/hash/auth_test_cases.c
crypto/hash/null_auth.c
crypto/hash/hmac.c
crypto/hash/sha1.c
crypto/kernel/alloc.c
crypto/kernel/crypto_kernel.c
crypto/kernel/err.c
crypto/kernel/key.c
crypto/math/datatypes.c
crypto/replay/rdb.c
crypto/replay/rdbx.c
""".split()
CC = "cc"

def run(args):
    subprocess.run([str(x) for x in args],check=True)

def verify(source, proof):
    expected={e["path"]:e["git_blob_sha"] for e in PLAN["reviewed_internal_crypto_files"]}
    entries=proof["files"]
    assert proof["commit"]==PLAN["commit"]
    assert len(entries)==len(expected) and {e["path"]:e["git_blob_sha"] for e in entries}==expected
    actual={str(p.relative_to(source)) for p in source.rglob("*") if p.is_file()}
    assert actual==set(expected) and not any(p.is_symlink() for p in source.rglob("*"))
    for entry in entries:
        data=(source/entry["path"]).read_bytes()
        blob=hashlib.sha1(b"blob "+str(len(data)).encode()+b"\0"+data).hexdigest()
        assert (blob,hashlib.sha256(data).hexdigest(),len(data)) == (entry["git_blob_sha"],entry["sha256"],entry["size"])
    assert hashlib.sha256((source/"LICENSE").read_bytes()).hexdigest()==PLAN["license_sha256"]
    assert hashlib.sha256((source/"CMakeLists.txt").read_bytes()).hexdigest()==PLAN["cmake_sha256"]

def host_config(source, build):
    """Probe host headers, declarations, integer types and sizes, then substitute exact template."""
    probe=build/"probe.c"
    obj=build/"probe.o"
    def comp(code,link=False):
        probe.write_text(code)
        arg=[CC,"-std=gnu99","-Werror=implicit-function-declaration",str(probe),"-o",str(obj)]
        if not link:
            arg.insert(1,"-c")
        return subprocess.run(arg,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0
    defs={}
    for header in ("arpa/inet.h","byteswap.h","inttypes.h","machine/types.h","netinet/in.h",
                   "stdint.h","stdlib.h","sys/int_types.h","sys/socket.h","sys/types.h","unistd.h",
                   "windows.h","winsock2.h"):
        defs["HAVE_"+re.sub(r"[^a-zA-Z0-9]","_",header).upper()]=comp(f"#include <{header}>\nint main(void){{return 0;}}\n")
    for typ in ("uint8_t","uint16_t","uint32_t","uint64_t","int32_t"):
        defs["HAVE_"+typ.upper()]=comp(f"#include <stdint.h>\nint main(void){{ {typ} v=0; return (int)v; }}\n")
    for macro,header,expr in (
        ("HAVE_INET_ATON","arpa/inet.h",'struct in_addr a; return inet_aton("127.0.0.1",&a) != 1;'),
        ("HAVE_INET_PTON","arpa/inet.h",'struct in_addr a; return inet_pton(AF_INET,"127.0.0.1",&a) != 1;'),
        ("HAVE_SIGACTION","signal.h","struct sigaction a; return sigaction(SIGINT,0,&a);"),
        ("HAVE_USLEEP","unistd.h","return usleep(1);"),
    ):
        defs[macro]=comp(f"#include <{header}>\nint main(void){{{expr}}}\n",link=True)
    defs["HAVE_INLINE"]=comp("inline void func(); void func() { } int main() { func(); return 0; }",link=True)
    defs["HAVE___INLINE"]=(not defs["HAVE_INLINE"] and comp("__inline void func(); void func() { } int main() { func(); return 0; }",link=True))
    defs["HAVE_X86"]=platform.machine().lower() in ("x86_64","amd64","x86","i386","i686")
    defs["WORDS_BIGENDIAN"]=sys.byteorder=="big"
    for key in ("ENABLE_DEBUG_LOGGING","ERR_REPORTING_FILE","ERR_REPORTING_STDOUT","OPENSSL","MBEDTLS","NSS","GCM"):
        defs[key]=False
    defs["PACKAGE_VERSION"]=True
    defs["PACKAGE_STRING"]=True
    probe.write_text('#include <stdio.h>\nint main(void){printf("%zu %zu\\n",sizeof(unsigned long),sizeof(unsigned long long));return 0;}\n')
    run([CC,"-std=gnu99",probe,"-o",build/"sizes"])
    long_size,long_long_size=map(int,subprocess.check_output([str(build/"sizes")],text=True).split())
    template=(source/"config_in_cmake.h").read_text()
    result=[]
    for line in template.splitlines():
        match=re.fullmatch(r"#cmakedefine (\w+) (.+)",line)
        if match:
            key,value=match.groups()
            assert key in defs, f"new template macro {key}"
            line=f"#define {key} {value}" if defs[key] else f"/* #undef {key} */"
        result.append(line)
    config="\n".join(result)+"\n"
    for key,value in {
        "PACKAGE_VERSION":"2.7.0","PACKAGE_STRING":"libsrtp2 2.7.0",
        "SIZEOF_UNSIGNED_LONG_CODE":f"#define SIZEOF_UNSIGNED_LONG {long_size}",
        "SIZEOF_UNSIGNED_LONG_LONG_CODE":f"#define SIZEOF_UNSIGNED_LONG_LONG {long_long_size}",
    }.items():
        config=config.replace(f"@{key}@",value)
    assert not re.search(r"@\w+@|#cmakedefine",config)
    (build/"config.h").write_text(config)
    (build/"host-probes.json").write_text(json.dumps({"defines":defs,"unsigned_long_size":long_size,"unsigned_long_long_size":long_long_size},indent=2)+"\n")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage",type=pathlib.Path)
    parser.add_argument("build",type=pathlib.Path)
    args=parser.parse_args()
    stage=args.stage.resolve(strict=True); source=stage/"source"; build=args.build.absolute()
    proof=json.loads((stage/"provenance.json").read_text())
    verify(source,proof)
    build.mkdir()
    host_config(source,build)
    flags=["-std=gnu99","-O2","-fPIC","-DHAVE_CONFIG_H","-I"+str(build),"-I"+str(source/"crypto/include"),"-I"+str(source/"include")]
    objects=[]
    for path in SOURCES:
        obj=build/(path.replace("/","_")+".o")
        run([CC,*flags,"-c",source/path,"-o",obj]); objects.append(obj)
    archive=build/"libsrtp2.a"
    run(["ar","rcs",archive,*objects])
    executable=build/"srtp-host-smoke"
    run([CC,*flags,ROOT/"srtp-host-smoke.c",archive,"-o",executable])
    run([executable])
    report={"host":platform.platform(),"compiler":subprocess.check_output([CC,"--version"],text=True).splitlines()[0],
            "library_sha256":hashlib.sha256(archive.read_bytes()).hexdigest(),
            "smoke_sha256":hashlib.sha256(executable.read_bytes()).hexdigest(),
            "compiled_sources":SOURCES,"host_smoke_passed":True,"android_build_verified":False}
    (build/"host-build-report.json").write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps(report,indent=2))
if __name__=="__main__":
    main()
