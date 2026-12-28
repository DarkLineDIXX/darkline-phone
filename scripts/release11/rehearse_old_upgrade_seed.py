#!/usr/bin/env python3
"""Branch-only actual public 1.0 fixture rehearsal; never upgrade evidence."""
import argparse,json
from pathlib import Path
import signed_upgrade_acceptance as u
p=argparse.ArgumentParser()
p.add_argument("--api",choices=("29","37.2"),required=True)
p.add_argument("--apk",type=Path,required=True)
p.add_argument("--tools",type=Path,required=True)
p.add_argument("--output",type=Path,required=True)
a=p.parse_args()
u.require(a.apk.stat().st_size==u.OLD_SIZE and u.sha(a.apk)==u.OLD_SHA,"published 1.0 APK mismatch")
row,cert=u.inspect_apk(a.tools,a.apk,"1.0.0",1,expected_signer=u.CERT)
d=u.Device(a.api)
u.require(d.path() is None,"not a fresh disposable AVD")
markers={"rule":"DLPUpgradeRule","rule_number":"+12025550101",
         "label":"DLPUpgradeLabel","label_number":"+12025550102","speed_number":"+12025550103"}
try:
    print("Rehearsal install actual public 1.0",flush=True)
    d.install(a.apk,False)
    d.installed(row["sha256"])
    uid=d.uid()
    d.launch()
    d.grant_initial_roles()
    d.adb("logcat","-c")
    print("Rehearsal seed vibration",flush=True)
    original=d.vibration()
    chosen=not original
    d.vibration(chosen)
    print("Rehearsal seed rule",flush=True)
    d.seed_rule(markers["rule"],markers["rule_number"])
    print("Rehearsal seed label",flush=True)
    d.seed_label(markers["label"],markers["label_number"])
    print("Rehearsal seed speed",flush=True)
    d.seed_speed(markers["speed_number"])
    print("Rehearsal verify markers",flush=True)
    d.verify_markers(markers,chosen)
    u.require(d.uid()==uid and d.installed(row["sha256"])==row["sha256"],"initial rehearsal identity changed")
    with a.output.open("x",encoding="utf-8") as f:
        json.dump({"schema":"darkline-published-1.0-ui-fixture-rehearsal-v1",
                   "api":a.api,"old_apk":row,"certificate_sha256":cert,
                   "real_signed_old_ui_markers_verified":True,
                   "higher_version_upgrade_verified":False,"publication_authorized":False},f,indent=2)
        f.write("\n")
    print("Actual published 1.0 fixture seed and readback passed",flush=True)
except Exception:
    # Diagnose only known fixture/labels and visible XML attributes. Never
    # print the raw hierarchy or unexpected text/identifiers.
    try:
        root=d.dump()
        report={}
        for key,labels in u.LABELS.items():
            nodes=u.label_nodes(root,labels)
            if nodes:
                report[key]=[{k:n.get(k,"") for k in ("bounds","class","clickable","checkable","checked")} for n in nodes]
        for key,value in markers.items():
            report["fixture_"+key]=len(u.label_nodes(root,(value,)))
        report["editable_nodes"]=[{k:n.get(k,"") for k in ("bounds","class","editable","focused")} for n in u.app_nodes(root)
                                  if n.get("class")=="android.widget.EditText" or n.get("editable")=="true"]
        print("Known-fixture-only UI diagnostics:",json.dumps(report,ensure_ascii=False),flush=True)
    except Exception:
        print("Known-fixture diagnostic unavailable",flush=True)
    raise
finally:
    d.cleanup_dump()
