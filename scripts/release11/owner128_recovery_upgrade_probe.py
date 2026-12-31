#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Disposable same-signer release chain 1.2.5 -> 1.2.7 -> 1.2.8 recovery.

No owner key, owner APK, user data, uninstall, clear, app-private files, network or calls.
An observed intermediate launch failure is recorded, not treated as recovery success.
Verify ordinary launcher after second replacement and retained production UI markers.
"""
import argparse
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET
import owner127_startup_upgrade_probe as startup

common = startup.common
require = startup.require
ProbeError = startup.ProbeError
RECOVERY_SOURCE = "faaa7ff2eb0549206f7d2b8673fac001998a3b7c"


def run(args):
    identities = (
        (args.old_source, startup.OLD_SOURCE, args.old_apk, "1.2.5", 10),
        (args.broken_source, startup.NEW_SOURCE, args.broken_apk, "1.2.7", 12),
        (args.recovery_source, RECOVERY_SOURCE, args.recovery_apk, "1.2.8", 13),
    )
    metadata = []
    certs = []
    for checkout, revision, apk, version, code in identities:
        startup.check_source(checkout, revision)
        record, cert = startup.verify_release(args.tools, apk, version, code)
        metadata.append(dict(record, source=revision))
        certs.append(cert)
    require(len(set(certs)) == 1 and len({r["sha256"] for r in metadata}) == 3,
            "exact distinct same-test-signer APKs required")
    require(not args.output.exists(), "fresh report output required")
    device = startup.UpgradeDevice(args.serial)
    require(device.path() is None, "not a fresh AVD")
    report = {"schema":"darkline-recovery-retained-release-v1", "versions": metadata,
              "same_test_signer":True, "owner_signer":False, "api":36,
              "synthetic_only":True, "physical_device_verified":False, "passed":False}
    stage = "old_install"
    try:
        old_events = common.crash_events(device)
        device.install(args.old_apk,False); device.installed(metadata[0]["sha256"]); uid=device.uid()
        device.grant_initial_roles()
        for permission in ("READ_CALL_LOG","READ_CONTACTS","WRITE_CONTACTS","READ_PHONE_STATE","POST_NOTIFICATIONS"):
            device.shell("pm","grant",startup.PKG,"android.permission."+permission)
        stage = "seed_old_ui"
        device.launch()
        device.visible("legal_welcome"); device.press("legal_reviewed"); device.visible("settings")
        device.require_no_legal_prompt()
        device.seed_appearance(); device.vibration(True); device.require_no_legal_prompt()
        require(not (common.crash_events(device)-old_events),"old app crash/ANR during fixture")
        device.appearance()
        device.shell("input","keyevent","KEYCODE_HOME")
        stage = "replace_with_127"
        device.install(args.broken_apk,True);device.installed(metadata[1]["sha256"])
        require(device.uid()==uid,"uid changed at 1.2.7")
        device.assert_roles()
        stage = "attempt_127_launcher"
        try:
            device.launch(force_stop=False)
        except ProbeError as exc:
            # Only bounded, known launcher failures are tolerated on this intermediate step.
            require(str(exc) in {"new app crash/ANR after launcher start","launcher am start failed",
                                "MainActivity not sustained resumed for eight seconds"},
                    "unexpected intermediate probe failure")
            report["intermediate_launcher"]="failed"
            report["intermediate_crash_or_anr_observed"]=bool(common.crash_events(device)-old_events)
        else:
            report["intermediate_launcher"]="passed"
            report["intermediate_crash_or_anr_observed"]=False
        device.shell("input","keyevent","KEYCODE_HOME")
        stage = "replace_with_recovery"
        baseline=common.crash_events(device)
        device.install(args.recovery_apk,True);device.installed(metadata[2]["sha256"])
        require(device.uid()==uid,"uid changed at recovery")
        device.assert_roles()
        stage = "recovery_first_launcher"
        device.launch(force_stop=False)
        stage = "recovery_repeated_cold_launcher"
        device.require_no_legal_prompt();device.require_no_legal_prompt()
        stage = "recovery_retained_ui_markers"
        device.verify_appearance()
        require(device.vibration()==True,"retained vibration marker changed")
        device.require_no_legal_prompt()
        require(not (common.crash_events(device)-baseline),"new app crash/ANR during recovery")
        report.update({"passed":True,"uid_retained":True,"roles_retained":True,
                       "legal_retained":True,"appearance_retained":True,"vibration_retained":True,
                       "first_launch_without_force_stop":True,"sustained_cold_launch":True})
    except (ProbeError,OSError,subprocess.TimeoutExpired,ET.ParseError) as exc:
        report.update({"failed_stage":stage,"failure_class":type(exc).__name__})
        raise
    finally:
        device.cleanup_dump()
        args.output.write_text(json.dumps(report,indent=2)+"\n")


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--serial",required=True)
    for name in ("old-source","broken-source","recovery-source","old-apk","broken-apk","recovery-apk","tools","output"):
        p.add_argument("--"+name,type=Path,required=True)
    try:
        run(p.parse_args())
    except (ProbeError,OSError,subprocess.TimeoutExpired,ET.ParseError) as exc:
        print("Disposable recovery probe failed:",str(exc) if isinstance(exc,ProbeError) else type(exc).__name__)
        return 1
    print("Disposable recovery probe passed")
    return 0


if __name__=="__main__":
    raise SystemExit(main())
