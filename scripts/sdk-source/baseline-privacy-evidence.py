#!/usr/bin/env python3
"""Require named synthetic privacy cases to actually pass, never count skips."""
import argparse,hashlib,json,pathlib,shutil,xml.etree.ElementTree as ET
CASES={
    "archive-retention":("com.darkline.phone.media.ArchiveRetentionAndroidTest","workerExpiresOnlyAuthorizedEntriesWithoutArchiveScreenOrNewCommit"),
    "carrier-notification":("com.darkline.phone.telecom.CallNoticePrivacyAndroidTest","realNotificationNeverCarriesSyntheticCallerIdentifiers"),
}
def need(ok,msg):
    if not ok:raise ValueError(msg)
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def passed_cases(p,classname,method):
    need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=2*1024*1024,"invalid baseline XML file")
    matches=[x for x in ET.parse(p).iter("testcase") if x.get("classname")==classname and x.get("name")==method]
    for x in matches:need(all(x.find(k) is None for k in ("failure","error","skipped")),"required baseline privacy case failed/skipped: "+classname+"."+method)
    return len(matches)
def collect(baseline,out):
    need(baseline.is_dir() and not out.exists(),"fresh baseline privacy report directory required")
    out.mkdir(parents=True);cases={}
    for name,(classname,method) in CASES.items():
        found=[]
        for f in baseline.rglob("*.xml"):
            count=passed_cases(f,classname,method)
            if count:found.extend([f]*count)
        need(len(found)==1,"required exact baseline privacy testcase absent/duplicated: "+classname+"."+method)
        xml=out/(name+".xml");shutil.copyfile(found[0],xml)
        cases[name]={"classname":classname,"method":method,"xml":xml.name,"xml_sha256":sha(xml),"passed":True}
    p=out/"baseline-privacy-proof.json"
    p.write_text(json.dumps({"schema":"darkline-baseline-privacy-tests-v1","scope":"actual disposable emulator instrumentation only","cases":cases,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,"public_release_approved":False},indent=2)+"\n")
    return verify(out)
def verify(out):
    f=out/"baseline-privacy-proof.json";need(f.is_file() and not f.is_symlink() and 0<f.stat().st_size<=65536,"missing baseline privacy proof")
    p=json.loads(f.read_text())
    need(p["schema"]=="darkline-baseline-privacy-tests-v1" and p["physical_device_runtime_verified"] is False and p["signed_release_runtime_verified"] is False and p["public_release_approved"] is False,"invalid baseline privacy scope")
    need(set(p["cases"])==set(CASES),"missing required baseline privacy cases")
    need({x.name for x in out.iterdir()}=={"baseline-privacy-proof.json"}|{n+".xml" for n in CASES},"unexpected baseline privacy files")
    for name,(classname,method) in CASES.items():
        e=p["cases"][name];xml=out/(name+".xml")
        need(e["classname"]==classname and e["method"]==method and e["xml"]==xml.name and e["passed"] is True and e["xml_sha256"]==sha(xml),"baseline privacy evidence identity differs")
        need(passed_cases(xml,classname,method)==1,"missing exact passed baseline privacy testcase")
    return sha(f)
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--baseline",type=pathlib.Path);p.add_argument("--output",type=pathlib.Path,required=True)
    a=p.parse_args();print(collect(a.baseline,a.output) if a.baseline else verify(a.output))
if __name__=="__main__":main()
