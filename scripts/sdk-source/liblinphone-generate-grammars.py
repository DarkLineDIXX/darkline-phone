#!/usr/bin/env python3
"""Regenerate the four reviewed ABNF grammar assets with a locally built Belr compiler."""
import argparse
import hashlib
import importlib.util
import json
import subprocess
import sys
sys.dont_write_bytecode=True
from pathlib import Path

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("verified_liblinphone",here/"liblinphone-native-source-acquire.py")
acquire=importlib.util.module_from_spec(spec); spec.loader.exec_module(acquire)
def generate(compiler,source,dest):
    acquire.verify(source)
    if not compiler.is_file() or not compiler.is_absolute():
        raise ValueError("explicit absolute locally built Belr compiler required")
    if dest.exists(): raise ValueError("fresh derived destination required")
    plan=json.loads(acquire.PLAN.read_text())
    official={Path(x["path"]).name:x for x in plan["excluded_generated_grammars"]}
    dest.mkdir(parents=True)
    share=dest/"share";share.mkdir()
    proof={}
    for name,inputpath in plan["grammar_source_inputs"].items():
        src=(source/"grammar-inputs/identitygrammar.txt") if name.startswith("identity") else source/"source"/inputpath
        out=share/name
        subprocess.run([str(compiler),str(src),str(out)],check=True,timeout=60)
        b=out.read_bytes(); oid=hashlib.sha1(f"blob {len(b)}\0".encode()+b).hexdigest()
        row=official[name]
        if len(b)!=row["size"] or oid!=row["sha"]:
            raise ValueError(f"regenerated {name} differs from exact upstream tree metadata; inspect local compiler")
        proof[name]={"source":inputpath,"size":len(b),"git_blob_sha":oid,"sha256":hashlib.sha256(b).hexdigest()}
    meta={"sdk_commit":acquire.COMMIT,"compiler_sha256":hashlib.sha256(compiler.read_bytes()).hexdigest(),"generated_locally":True,"matches_official_binary_blob_metadata":True,"files":proof}
    (dest/"provenance.json").write_text(json.dumps(meta,indent=2)+"\n")
    print("Locally regenerated four grammars; exact upstream blob sizes and SHA1 verified")
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--compiler",required=True,type=Path);p.add_argument("--source",required=True,type=Path);p.add_argument("--dest",required=True,type=Path)
    a=p.parse_args(); generate(a.compiler,a.source.absolute(),a.dest.absolute())
