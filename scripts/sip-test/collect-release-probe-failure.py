#!/usr/bin/env python3
"""Read only a fresh synthetic SIP overlay XML; never retain raw XML/logcat."""
import argparse
import hashlib
import itertools
import json
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

CASE_CLASS="com.darkline.phone.sip.SipLoopbackTest"
CASE_METHOD="digestRegistrationOutgoingAndIncomingCallsWithRemoteToneAndPrivacyGuards"
MAX_XML=2*1024*1024

def sanitize(s):
    # No terminal controls, credentials, SIP addresses, IPs, paths or phone-like
    # values from an exception; keep bounded assertion labels and test frames.
    s=re.sub(r"[\x00-\x1f\x7f-\x9f]", " ", str(s))
    s=re.sub(r"(?i)\b(?:sips?|tel):[^\s,;)\]]+", "[address]", s)
    s=re.sub(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", "[ip]", s)
    s=re.sub(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b", "[id]", s)
    s=re.sub(r"(?i)\b(?:password|passphrase|pin|credential|token|authorization|bearer)\s*[:=]\s*[^\s,;)\]]+", "[credential]", s)
    s=re.sub(r"(?<!\w)\+?\d[\d ()-]{3,}\d(?!\w)", "[number]", s)
    s=re.sub(r"(?i)darkline-synthetic-fixture-only|7531", "[fixture-credential]", s)
    s=re.sub(r"(?:/[A-Za-z0-9_.-]+){2,}", "[path]", s)
    return s[:800]

def failure_detail(element):
    first_lines=(element.text or "").splitlines()
    msg=element.get("message") or (first_lines[0] if first_lines else "")
    typ=element.get("type","")
    if not re.fullmatch(r"[A-Za-z0-9_.$]{0,160}",typ):
        typ="unclassified"
    # Own compiled test frames only, not logcat or arbitrary stack context.
    frames=[]
    for line in (element.text or "").splitlines():
        m=re.fullmatch(r"\s*at (com\.darkline\.phone\.sip\.SipLoopbackTest(?:\$[A-Za-z0-9_.$]+)?\.[A-Za-z0-9_$<>]+\(SipLoopbackTest\.kt:\d{1,4}\))\s*",line)
        if m:
            frames.append(m[1])
        if len(frames)>=12:
            break
    return {"kind":element.tag,"type":typ,"message":sanitize(msg),"test_frames":frames}

def collect(root,start,api,exit_status):
    result={"schema":"darkline-sip-overlay-failure-diagnostic-v1","api":api,"exit_status":exit_status,
            "scope":"synthetic disposable emulator overlay diagnostics only",
            "case":CASE_CLASS+"#"+CASE_METHOD,"fresh_matching_xml":[],"public_release_approved":False,
            "signed_release_runtime_verified":False,"actual_privacy_probe_passed":False}
    if not root.is_dir() or root.is_symlink():
        return result
    entries=sorted(itertools.islice(root.rglob("*.xml"),129))
    if len(entries)>128:
        result["diagnostic_limit"]="too many XML entries"
        return result
    for f in entries:
        if not f.is_file() or f.is_symlink() or not f.resolve().is_relative_to(root.resolve()):
            continue
        if any((root/p).is_symlink() for p in f.relative_to(root).parents if p != pathlib.Path(".")):
            # Relative path check above already fails paths escaping the root.
            continue
        st=f.stat()
        if st.st_mtime<start or not (0<st.st_size<=MAX_XML):
            continue
        raw=f.read_bytes()
        if len(raw)!=st.st_size or b"<!DOCTYPE" in raw.upper() or b"<!ENTITY" in raw.upper():
            continue
        try:
            tree=ET.fromstring(raw)
        except ET.ParseError:
            continue
        for c in tree.iter("testcase"):
            if c.get("classname")==CASE_CLASS and c.get("name")==CASE_METHOD:
                details=[failure_detail(x) for x in c if x.tag in ("failure","error","skipped")]
                result["fresh_matching_xml"].append({"sha256":hashlib.sha256(raw).hexdigest(),"size":len(raw),"reported_failure_nodes":details})
                if len(result["fresh_matching_xml"])>=4:
                    result["diagnostic_limit"]="matching XML limit reached"
                    return result
    return result

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root",type=pathlib.Path,required=True)
    p.add_argument("--start",type=int,required=True)
    p.add_argument("--api",choices=("29","37.2"),required=True)
    p.add_argument("--exit-status",type=int,required=True)
    p.add_argument("--output",type=pathlib.Path,required=True)
    a=p.parse_args()
    if a.exit_status==0 or a.start<=0:
        raise ValueError("failure diagnostic requires real nonzero overlay status and start time")
    result=collect(a.root,a.start,a.api,a.exit_status)
    a.output.write_text(json.dumps(result,indent=2,ensure_ascii=True)+"\n",encoding="utf-8")
    # One controlled ASCII JSON line; no terminal escapes or raw XML/logcat.
    print("Privacy overlay failure diagnostic: "+json.dumps(result,ensure_ascii=True,separators=(",",":")))

if __name__=="__main__":
    main()
