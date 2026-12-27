#!/usr/bin/env bash
# Build executable host tools from the reviewed source stage, never cross-link host libs.
set -euo pipefail
[[ $# == 2 ]] || { echo 'usage: build-host-grammars.sh reviewed-sdk-stage host-working-dir' >&2; exit 2; }
script_dir="$(cd "$(dirname "$0")" && pwd)"
stage="$(realpath "$1")";work="$(realpath -m "$2")"; mkdir -p "$work"
prefix="$work/prefix"
cp -a "$stage/bctoolbox" "$work/bctoolbox-host-source"
# This exact host-only patch retains real OpenSSL discovery and disables the
# unconditional BCUnit dependency when its test component is disabled.
python3 - "$work/bctoolbox-host-source/cmake/BCToolboxConfig.cmake.in" <<'PY'
import pathlib,sys
p=pathlib.Path(sys.argv[1]);s=p.read_text();needle="\tfind_dependency(BCUnit)"
assert s.count(needle)==1
s=s.replace(needle,"\tif(@ENABLE_TESTS_COMPONENT@)\n\t\tfind_dependency(BCUnit)\n\tendif()\n\tif(@OPENSSL_FOUND@)\n\t\tfind_dependency(OpenSSL)\n\tendif()")
p.write_text(s)
PY
cmake -S "$work/bctoolbox-host-source" -B "$work/bc-build" -G Ninja \
 -DCMAKE_INSTALL_PREFIX="$prefix" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
 -DENABLE_MBEDTLS=OFF -DENABLE_OPENSSL=ON -DENABLE_DECAF=OFF \
 -DENABLE_TESTS_COMPONENT=OFF -DENABLE_UNIT_TESTS=OFF -DENABLE_PACKAGE_SOURCE=OFF
cmake --build "$work/bc-build" --parallel 4
cmake --install "$work/bc-build"
cmake -S "$stage/belr" -B "$work/belr-build" -G Ninja \
 -DCMAKE_INSTALL_PREFIX="$prefix" -DCMAKE_PREFIX_PATH="$prefix" \
 -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
 -DENABLE_TOOLS=ON -DENABLE_UNIT_TESTS=OFF -DENABLE_PACKAGE_SOURCE=OFF
cmake --build "$work/belr-build" --parallel 4
cmake --install "$work/belr-build"
test -x "$prefix/bin/belr-compiler"
python3 - "$stage" "$prefix/bin/belr-compiler" "$script_dir/liblinphone-native-source-plan.json" "$script_dir/belle-sip-source-provenance.json" <<'PY'
import pathlib,sys,json,subprocess,hashlib
stage=pathlib.Path(sys.argv[1]);cc=pathlib.Path(sys.argv[2])
lp=json.load(open(sys.argv[3]));bs=json.load(open(sys.argv[4]))
proof={}
for row in bs["required_generated_grammar_metadata"]:
 name=row["path"]; src="src/sip/sip.txt" if "/sip/" in name else "src/sdp/sdp.txt"
 out=stage/"belle-sip"/name
 subprocess.run([str(cc),str(stage/"belle-sip"/src),str(out)],check=True,timeout=60)
 b=out.read_bytes();oid=hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()
 assert len(b)==row["size"] and oid==row["git_blob_sha"],name
 proof["belle-sip/"+name]={"sha256":hashlib.sha256(b).hexdigest(),"git_blob_sha":oid,"size":len(b)}
official={pathlib.Path(x["path"]).name:x for x in lp["excluded_generated_grammars"]}
for name,source in lp["grammar_source_inputs"].items():
 src=stage/"belr/tools/identitygrammar.txt" if name.startswith("identity") else stage/"liblinphone"/source
 out=stage/"liblinphone/share"/name
 subprocess.run([str(cc),str(src),str(out)],check=True,timeout=60)
 b=out.read_bytes();oid=hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()
 assert len(b)==official[name]["size"] and oid==official[name]["sha"], name
 proof["liblinphone/share/"+name]={"sha256":hashlib.sha256(b).hexdigest(),"git_blob_sha":oid,"size":len(b)}
(stage/"darkline-grammar-provenance.json").write_text(json.dumps(proof,indent=2)+"\n")
print("Six locally generated grammar files match exact pinned tree metadata.")
PY
