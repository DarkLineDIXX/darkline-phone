#!/usr/bin/env python3
"""Apply only the reviewed LibXML2 SDK build-control hunk to its exact input."""
import hashlib, pathlib, sys
if len(sys.argv)!=2: raise SystemExit("usage: apply-libxml2-sdk-target.py stage")
target=pathlib.Path(sys.argv[1])/"cmake/ExternalDependencies.cmake"
original=target.read_bytes()
expected="56ec7b1a7cb20857d332e4f3f303e9cbb3aa408b"
assert hashlib.sha1(f"blob {len(original)}".encode()+b"\x00"+original).hexdigest()==expected, "unexpected exact SDK build control"
lines=(pathlib.Path(__file__).parent/"libxml2-2.15.4-sdk-target.patch").read_text().splitlines()
assert lines[:3]==["--- a/cmake/ExternalDependencies.cmake","+++ b/cmake/ExternalDependencies.cmake","@@ -973,7 +973,27 @@"]
old=("\n".join(l[1:] for l in lines[3:] if l.startswith((" ","-")))+"\n").encode()
new=("\n".join(l[1:] for l in lines[3:] if l.startswith((" ","+")))+"\n").encode()
assert original.count(old)==1 and len(old.splitlines())==7 and len(new.splitlines())==27, "reviewed hunk mismatch"
target.write_bytes(original.replace(old,new,1))
print("Applied exact approved XML build-control hunk")
