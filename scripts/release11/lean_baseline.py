#!/usr/bin/env python3
"""Verify exact baseline diagnostics and privacy methods; no duplicates/skips."""
import argparse, hashlib, json, re
from pathlib import Path
from xml.etree import ElementTree as ET
DIAG="com.darkline.phone.diagnostics.DiagnosticsAndroidTest"
REQUIRED={(DIAG,x) for x in ("productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip","crashMarkerRoundTripAndExplicitDiscard","collectorDoesNotExposeSensitiveIdentifiers")}
REQUIRED|={("com.darkline.phone.media.ArchiveRetentionAndroidTest","workerExpiresOnlyAuthorizedEntriesWithoutArchiveScreenOrNewCommit"),
           ("com.darkline.phone.telecom.CallNoticePrivacyAndroidTest","realNotificationNeverCarriesSyntheticCallerIdentifiers"),
           ("com.darkline.phone.data.BackupRecoveryInstrumentationTest","legacyCallArchivesRemainReadableExportableAndExplicitlyRemovable"),
           ("com.darkline.phone.data.BackupRecoveryInstrumentationTest","archivedMessageStatusPersistsAndOldBackupDefaultsUnread")}
def need(ok,label):
    if not ok:raise ValueError(label)
def collect(baseline):
    counts={x:0 for x in REQUIRED};passed=0;skipped=0;xmls={}
    for p in sorted(baseline.rglob("*.xml")):
        need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=8*1024*1024,"bounded baseline XML")
        raw=p.read_bytes();need(not re.search(br"<!\s*(DOCTYPE|ENTITY)\b",raw,re.I),"unexpected XML declaration")
        cases=list(ET.fromstring(raw).iter("testcase"));need(len(cases)<=512,"baseline XML cases bound")
        if not cases:continue
        h=hashlib.sha256(raw).hexdigest();need(h not in xmls,"duplicate baseline XML");xmls[h]=len(cases)
        for x in cases:
            k=(x.get("classname"),x.get("name"))
            need(x.find("failure") is None and x.find("error") is None,"actual baseline failure")
            if x.find("skipped") is not None:
                need(k not in REQUIRED,"required baseline test skipped: "+str(k));skipped+=1;continue
            passed+=1
            if k in counts:counts[k]+=1
    need(passed>0 and all(v==1 for v in counts.values()),"exact required baseline cases missing/duplicate")
    return {"schema":"darkline-1.1-lean-baseline-proof-v1","required_methods":[{"class":c,"method":m} for c,m in sorted(REQUIRED)],
            "actual_diagnostic_methods_passed":4,"actual_privacy_methods_passed":2,"actual_legacy_archive_migration_passed":True,"actual_archived_message_state_migration_passed":True,
            "baseline_passed":passed,"baseline_skipped":skipped,"xml_sha256_case_counts":xmls,
            "physical_device_runtime_verified":False,"public_release_approved":False}
if __name__=="__main__":
    a=argparse.ArgumentParser();a.add_argument("--baseline",type=Path,required=True);a.add_argument("--output",type=Path,required=True);x=a.parse_args()
    r=collect(x.baseline)
    with x.output.open("x",encoding="utf-8") as f:json.dump(r,f,sort_keys=True,indent=2);f.write("\n")
    print("Actual baseline diagnostics 4/4, privacy 2/2, legacy archive migration passed, total passing:",r["baseline_passed"])
