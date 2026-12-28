#!/usr/bin/env python3
"""Parse fixed synthetic DiagnosticsAndroidTest instrumentation status; no raw log output."""
import argparse
from pathlib import Path
import json
from collections import Counter
import sdk_reuse as sdk

CLASS="com.darkline.phone.diagnostics.DiagnosticsAndroidTest"
METHODS={"productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip",
         "crashMarkerRoundTripAndExplicitDiscard","collectorDoesNotExposeSensitiveIdentifiers"}


def parse(text):
    starts=[];passes=[];fields={}
    final=[]
    for ln in text.splitlines():
        if ln.startswith("INSTRUMENTATION_STATUS: "):
            v=ln.removeprefix("INSTRUMENTATION_STATUS: ")
            k,sep,val=v.partition("=")
            if sep and k in ("class","test","numtests"):
                if k in fields:raise ValueError("duplicate instrumentation identity")
                fields[k]=val
        elif ln.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(ln.removeprefix("INSTRUMENTATION_STATUS_CODE: "))
            if code not in (0,1) or fields.get("class")!=CLASS or fields.get("test") not in METHODS or fields.get("numtests")!="4":
                raise ValueError("failed/skipped or unexpected diagnostics testcase")
            (starts if code==1 else passes).append(fields["test"])
            fields={}
        elif ln.startswith("INSTRUMENTATION_CODE: "):
            final.append(ln.removeprefix("INSTRUMENTATION_CODE: "))
    if Counter(starts)!=Counter({k:1 for k in METHODS}) or Counter(passes)!=Counter({k:1 for k in METHODS}) or final!=["-1"]:
        raise ValueError("actual 4/4 diagnostics results absent")
    return sorted(METHODS)


def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("--raw",type=Path,required=True);a.add_argument("--api",choices=("29","37.2"),required=True)
    a.add_argument("--baseline",type=Path,required=True);a.add_argument("--source",required=True)
    a.add_argument("--debug-apk-sha",required=True);a.add_argument("--test-apk-sha",required=True);a.add_argument("--output",type=Path,required=True)
    x=a.parse_args()
    if x.raw.stat().st_size>2_000_000:raise ValueError("synthetic instrumentation response too large")
    r=sdk.strict_json(x.baseline.read_bytes())
    if r["status"]!="passed" or r["aar_sha256"]!=sdk.AAR["sha256"] or r["api"]!=x.api or r["source_commit"]!=x.source or r["debug_apk_sha256"]!=x.debug_apk_sha or r["test_apk_sha256"]!=x.test_apk_sha:
        raise ValueError("diagnostics APK/source differs from actual baseline")
    methods=parse(x.raw.read_text())
    p={"schema":"darkline-1.1-diagnostics-android-acceptance-v1","app_commit":x.source,"api":x.api,"sdk_aar_sha256":sdk.AAR["sha256"],
       "debug_apk_sha256":x.debug_apk_sha,"test_apk_sha256":x.test_apk_sha,"methods":methods,
       "actual_four_diagnostics_tests_passed":True,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,
       "public_release_approved":False,"publication_authorized":False}
    with x.output.open("x") as f:json.dump(p,f,indent=2);f.write("\n")
    print("Actual diagnostics Android test 4/4 passed",x.api)


if __name__=="__main__":main()
