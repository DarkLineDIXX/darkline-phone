#!/usr/bin/env python3
"""Retain bounded sanitized failure-only evidence from isolated synthetic XML.
Do not copy raw failure messages, device strings, logs, or any binary content.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
from xml.etree import ElementTree as ET

MAX_XML=8*1024*1024
NAME=re.compile(r"^[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z0-9_$]+)*$")
FRAME=re.compile(r"(?m)^\s*at (com\.darkline\.phone\.[A-Za-z0-9_.$]+)\(([A-Za-z0-9_.$]+\.(?:kt|java)):(\d{1,6})\)\s*$")
EXCEPTION=re.compile(r"(?m)^(?:Caused by: )?([A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z0-9_$]+)+)\s*(?::|$)")
def approved_name(value):
    return value if isinstance(value,str) and len(value)<=240 and NAME.fullmatch(value) else "unclassified"

def summarize(raw):
    if not 0<len(raw)<=MAX_XML or re.search(br"<!\s*(DOCTYPE|ENTITY)\b",raw,re.I):
        raise ValueError("unsafe XML")
    root=ET.fromstring(raw)
    cases=list(root.iter("testcase"))
    if len(cases)>512:
        raise ValueError("oversized test suite")
    rows=[]
    for case in cases:
        for kind in ("failure","error"):
            for outcome in case.findall(kind):
                # Raw assertion messages may include app values; retain only
                # safe class/method/type and audited app stack locations.
                frames=[{"method":approved_name(m[0]),"file":m[1],"line":int(m[2])}
                        for m in FRAME.findall(outcome.text or "")[:12]]
                rows.append({"class":approved_name(case.get("classname")),"test":approved_name(case.get("name")),
                             "kind":kind,"exception":approved_name(outcome.get("type")),
                             "stack_exception_classes":[approved_name(x) for x in EXCEPTION.findall(outcome.text or "")[:8]],
                             "app_frames":frames})
    return {"xml_sha256":hashlib.sha256(raw).hexdigest(),"case_count":len(cases),"failures":rows}

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--api",choices=("29","37.2"),required=True)
    parser.add_argument("--source",required=True)
    parser.add_argument("--exit-status",required=True,type=int)
    args=parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}",args.source) or args.exit_status==0:
        raise ValueError("exact failed source invocation required")
    base=Path("engineering-reports/runtime")/args.api
    evidence=base/"evidence"
    rows=[]
    unavailable=0
    dedup=set()
    # The standard collector copies these fixed synthetic output paths on
    # either success or failure; no scanning arbitrary app/device files.
    for rel in ("outputs/androidTest-results","sip-test","ui-test","backup-test","acceptance"):
        folder=evidence/rel
        if not folder.is_dir() or folder.is_symlink():
            continue
        for path in sorted(folder.rglob("*.xml")):
            if path.is_symlink() or not path.is_file() or len(rows)+unavailable>=256:
                continue
            if not path.resolve().is_relative_to(evidence.resolve()):
                continue
            try:
                if path.stat().st_size>MAX_XML:raise ValueError("oversize")
                raw=path.read_bytes()
                digest=hashlib.sha256(raw).hexdigest()
                if digest in dedup:continue
                dedup.add(digest)
                rows.append(summarize(raw))
            except (ValueError,ET.ParseError,OSError):
                unavailable+=1
    base.mkdir(parents=True,exist_ok=True)
    result={"schema":"darkline-release11-synthetic-emulator-failure-v1","api":args.api,"source_commit":args.source,
            "observed_exit_status":args.exit_status,"complete_suite_passed":False,
            "reports":rows,"unavailable_reports":unavailable,"public_release_approved":False}
    (base/"failure-summary.json").write_text(json.dumps(result,indent=2,sort_keys=True)+"\n")
    for r in rows:
        for f in r["failures"]:
            print("Synthetic test failure: "+f["class"]+"."+f["test"]+" "+f["kind"]+" "+f["exception"])
            for frame in f["app_frames"]:print("  "+frame["method"]+" ("+frame["file"]+":"+str(frame["line"])+")")
    print("Synthetic failure XML reports:",len(rows),"; unavailable:",unavailable)

if __name__=="__main__":
    main()
