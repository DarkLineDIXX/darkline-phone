#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Cold-launch 1.2.10 -> 1.2.11 retained-state release-build probe, disposable AVD only.

Inputs must be same-test-signer release builds from exact reviewed source commits.
No user device; no owner signing key; no installation on real hardware or data clear,
no app-private files, actual calls, outgoing SMS, external lookup or APK upload.
Uses production launcher and settings UI. Results contain no raw logcat or UI dumps.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

import owner122_signed_upgrade as common

PKG = common.PKG
OLD_SOURCE = "e09b9db0d191241a1adfc06393b7acc0737ae77a"
NEW_SOURCE = os.environ.get("GITHUB_SHA", "")
OWNER_CERT = common.CERT
require = common.require
ProbeError = common.ProbeError
common.LABELS.update({
    "appearance_group": ("Appearance", "Внешний вид"),
    "theme_title": ("Theme and display", "Тема и отображение"),
    "amoled": ("AMOLED",),
    "system_palette": ("System colors (Android 12+)", "Цвета системы (Android 12+)"),
    "adaptive_glass": ("Adaptive", "Адаптивные"),
})

class UpgradeDevice(common.Device):
    def __init__(self, serial, api):
        require(os.environ.get("DARKLINE_DISPOSABLE_UPGRADE_AVD") == "1",
                "explicit disposable upgrade AVD authorization required")
        devices = common.command(["adb", "devices"]).stdout.splitlines()
        rows = [line.split() for line in devices if line.strip() and line.strip() != "List of devices attached"]
        require(re.fullmatch(r"emulator-[0-9]+", serial) is not None and rows == [[serial, "device"]],
                "exact single emulator required")
        self.serial = serial
        self.api = str(api)
        require(self.prop("ro.kernel.qemu") == "1" or self.prop("ro.boot.qemu") == "1", "non-emulator")
        require(self.prop("ro.product.cpu.abi") == "x86_64" and
                self.prop("ro.hardware") in ("ranchu", "goldfish"), "not disposable hardware")
        require(self.prop("ro.build.version.sdk") == self.api, "wrong Android API")
        require(self.shell("am", "get-current-user").stdout.strip() == "0", "wrong disposable user")
        self.role_help = self.shell("cmd", "role", "help", ok=False).stdout
        self.remote = "/sdcard/darkline-1211-upgrade-synthetic.xml"
        size = re.findall(r"size:\s*(\d+)x(\d+)", self.shell("wm","size").stdout)
        require(bool(size), "unknown display size")
        self.width, self.height = map(int,size[-1])

    def launch(self,force_stop=True):
        baseline = common.crash_events(self)
        if force_stop:self.shell("am", "force-stop", PKG)
        start = self.shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                           "-c", "android.intent.category.LAUNCHER", "-n", PKG + "/.ui.MainActivity")
        require(re.findall(r"(?m)^Status:\s*([^\r\n]+)\s*$",start.stdout)==["ok"] and
                not re.search(r"(?mi)^\s*(?:Error|Exception)(?:\b|:)",start.stdout+start.stderr),
                "launcher am start failed")
        deadline = time.monotonic() + 25.0
        stable = None
        pid = None
        while time.monotonic() < deadline:
            require(not (common.crash_events(self)-baseline), "new app crash/ANR after launcher start")
            state = self.shell("dumpsys","activity","activities", timeout=6).stdout
            process = self.shell("pidof",PKG,ok=False,timeout=5).stdout.strip()
            if common.MAIN_RESUMED.search(state) and re.fullmatch(r"[0-9]+",process):
                if stable is None or pid != process:
                    stable = time.monotonic()
                    pid = process
                elif time.monotonic() - stable >= 8:
                    return
            else:
                stable = None
                pid = None
            time.sleep(.5)
        raise ProbeError("MainActivity not sustained resumed for eight seconds")

    def appearance(self):
        self.launch()
        self.press("settings")
        self.press("appearance_group",True)
        self.visible("amoled",True)

    def press_choice(self,key):
        # PhoneSettings.ChoiceRows paints the text inside the selectable Row.
        # Some Android Compose accessibility trees expose that label as a
        # non-clickable text node rather than its selectable ancestor. The
        # actual touch on the exact visible label still hits that same Row.
        try:
            target=self.query(lambda root: common.find(root,common.LABELS[key]),True)
            self.tap(common.center(target))
        except ProbeError as exc:
            raise ProbeError("tap appearance choice "+key+": "+str(exc)) from exc

    def selected(self,key):
        def check(root):
            target=common.find(root,common.LABELS[key])
            if not selected_choice(root,target):
                raise common.Absent("exact appearance selection not confirmed")
            return True
        try:
            return self.query(check,True)
        except ProbeError as exc:
            raise ProbeError("verify appearance choice "+key+": "+str(exc)) from exc

    def seed_appearance(self):
        self.appearance()
        for key in ("amoled","system_palette","adaptive_glass"):
            self.press_choice(key)
            self.selected(key)

    def verify_appearance(self):
        self.appearance()
        for key in ("amoled","system_palette","adaptive_glass"):
            self.selected(key)

def selected_choice(root,target):
    """Only accept the exact label's RadioButton row, not another selected row."""
    def positive(node):
        return node.get("checked")=="true" or node.get("selected")=="true"
    def radio(node):
        return (node.get("class")=="android.widget.RadioButton" or
                node.get("checkable")=="true")
    if positive(target):
        return True
    parents={child:parent for parent in root.iter() for child in parent}
    tx,ty,tr,tb=common.box(target)
    center_y=(ty+tb)//2
    node=target
    while node in parents:
        node=parents[node]
        if node.tag!="node" or node.get("package")!=PKG or node.get("enabled")!="true":
            break
        nx,ny,nr,nb=common.box(node)
        # The selected semantics belong to a single row, not the whole card
        # or list. A radio ancestor is identifiable independently of clicks.
        if radio(node) and nx<=tx and nr>=tr and ny<=center_y<nb:
            return positive(node)
    # When the accessibility tree exposes the radio separately, source
    # ChoiceRows places exactly one RadioButton immediately LEFT of the
    # text in the same Row (Alignment.CenterVertically). Strict vertical
    # centre containment excludes the radio in an adjacent row.
    candidates=[]
    for node in common.app_nodes(root):
        if node is target or not radio(node):
            continue
        nx,ny,nr,nb=common.box(node)
        if nr<=tx and ty<=(ny+nb)//2<tb and ny<=center_y<nb:
            candidates.append(node)
    if not candidates:
        return False
    return positive(common.select_one(candidates,"same-row appearance radio"))


# Crash-buffer parser for this disposable fixture only. Never copy throwable
# messages, thread names, raw log lines, pid values or unrelated frames.
PROCESS_LINE=re.compile(r"^Process:\s*com\.darkline\.phone,\s*PID:\s*[0-9]+\s*$")
FATAL_LINE=re.compile(r"^FATAL EXCEPTION(?::|$)")
EXCEPTION_LINE=re.compile(r"^(?:Caused by: |Suppressed: )?((?:[A-Za-z_$][A-Za-z0-9_$]*\.){1,12}[A-Za-z_$][A-Za-z0-9_$]{0,100})(?::|$)")
FRAME_LINE=re.compile(r"^\s*at ((?:com\.darkline\.phone|androidx\.compose)\.[A-Za-z0-9_$.-]{1,220})\((?:[A-Za-z0-9_$. -]{1,100})(?::([0-9]{1,6}))?\)\s*$")


def verify_error_detail(line):
    """ART-generated VerifyError only; output fixed vocabulary and app symbols."""
    message=line[:12000]
    allowed_symbol=r"com\.darkline\.phone\.[A-Za-z0-9_$.]{1,180}"
    rejected=re.search(r"Verifier rejected class ("+allowed_symbol+r")(?=[:\s])",message)
    methods=re.findall(r"("+allowed_symbol+r")\(",message)
    # Capture only fixed verifier reasons, app method symbols, bounded
    # integer/offset and fixed verifier type names. No raw error text.
    reasons={
        "register_type_conflict":r"register v[0-9]+ has type .*?but expected",
        "uninitialized_reference":r"[Uu]ninitialized (?:Reference|reference)",
        "bad_register_index":r"register.*?(?:out of range|invalid register)",
        "bad_invoke":r"(?:invoke|Invocation).*?(?:invalid|cannot|not compatible|wrong)",
        "bad_branch":r"(?:branch|jump).*?(?:invalid|out of range)",
        "return_type_conflict":r"return.*?(?:type|expected).*?(?:invalid|mismatch|not compatible)",
        "rejected_class":r"Verifier rejected class",
    }
    detail={"reason_codes":[key for key,pattern in reasons.items() if re.search(pattern,message,re.I)][:6]}
    if rejected:
        detail["rejected_class"]=rejected.group(1)
    detail["app_methods"]=list(dict.fromkeys(methods))[:8]
    detail["dex_offsets"]=[int(value,16) for value in re.findall(r"\[0x([0-9a-fA-F]{1,8})\]",message)[:8]]
    detail["registers"]=[int(value) for value in re.findall(r"\bregister v([0-9]{1,5})\b",message)[:8]]
    types=("Conflict","Reference","Uninitialized Reference","UninitializedReference","Undefined","Zero","Integer","Boolean","Byte","Short","Char","Long","Double","Float","Precise Reference")
    type_pattern="|".join(re.escape(x) for x in sorted(types,key=len,reverse=True))
    match=re.search(r"has type ("+type_pattern+r")\b.*?but expected ("+type_pattern+r")\b",message)
    if match:
        detail["actual_type"]=match.group(1)
        detail["expected_type"]=match.group(2)
    return detail


def bounded_fatal(raw):
    blocks=[]
    current=None
    for line in raw.splitlines():
        if FATAL_LINE.match(line):
            current=[]
            blocks.append(current)
        elif current is not None:
            current.append(line)
    for block in reversed(blocks):
        # The exact process must be the first nonempty line after FATAL,
        # never accept a similarly named process or an unrelated throwable.
        nonempty=[line for line in block if line.strip()]
        if not nonempty or not PROCESS_LINE.fullmatch(nonempty[0]):
            continue
        chain=[]
        for line in nonempty[1:]:
            match=EXCEPTION_LINE.match(line)
            if match:
                if len(chain)>=8:
                    break
                entry={"exception_class":match.group(1)[:200],"frames":[]}
                if match.group(1)=="java.lang.VerifyError":
                    entry["verifier_detail"]=verify_error_detail(line)
                chain.append(entry)
                continue
            frame=FRAME_LINE.fullmatch(line)
            if chain and frame and len(chain[-1]["frames"])<24:
                entry={"symbol":frame.group(1)}
                if frame.group(2):
                    entry["line"]=int(frame.group(2))
                chain[-1]["frames"].append(entry)
        if chain:
            return chain
    return []


def collect_synthetic_failure(device, before):
    detail={"app_crash_event":False,"app_anr_event":False,"fatal_chain":[]}
    for attempt in range(3):
        try:
            recent=common.crash_events(device)-before
            detail["app_crash_event"] |= any(re.search(r"\bam_crash\b",x) for x in recent)
            detail["app_anr_event"] |= any(re.search(r"\bam_anr\b",x) for x in recent)
            # Reading only the emulator's AndroidRuntime crash buffer. Optical
            # and other application data are not included in the result.
            result=device.adb("logcat","-b","crash","-d","-t","400","-v","raw",
                              "AndroidRuntime:E","*:S",timeout=8,ok=False)
            if result.returncode==0:
                detail["fatal_chain"]=bounded_fatal(result.stdout)
            if detail["fatal_chain"]:
                break
        except (ProbeError,OSError,subprocess.TimeoutExpired):
            detail["collection_incomplete"]=True
        if attempt<2:
            time.sleep(.5)
    return detail


def verify_release(tools, apk, version, code):
    require(apk.is_file() and not apk.is_symlink(),"missing APK")
    checked=common.command([tools/"aapt2","dump","badging",apk]).stdout
    common.parse_badging(checked,version,code,standalone=True)
    require(not re.search(r"(?m)^application-debuggable\s*$",checked),"must use release APK, not debug")
    cert=common.signer(common.command([tools/"apksigner","verify","--verbose","--print-certs",apk],timeout=120).stdout,True)
    require(cert!=OWNER_CERT,"owner signer not allowed in disposable engineering test")
    return {"sha256":common.sha(apk),"version":version,"code":code},cert

def check_source(path, expected):
    require(common.command(["git","rev-parse","HEAD"],cwd=path).stdout.strip()==expected,"wrong source checkout")
    require(not common.command(["git","diff","--name-only","HEAD","--","app/src/main","app/build.gradle.kts"],cwd=path).stdout.strip(),
            "production source checkout differs")

def run(args):
    check_source(args.old_source,OLD_SOURCE)
    check_source(args.new_source,NEW_SOURCE)
    old,old_cert=verify_release(args.tools,args.old_apk,"1.2.10",15)
    new,new_cert=verify_release(args.tools,args.new_apk,"1.2.11",16)
    require(old_cert==new_cert and old["sha256"]!=new["sha256"],"not same disposable tester signer")
    require(not args.output.exists(),"fresh report path required")
    device=UpgradeDevice(args.serial,args.api)
    require(device.path() is None,"not a fresh AVD")
    previous_events=common.crash_events(device)
    stage="old_release_install"
    report={"schema":"darkline-1211-retained-release-startup-v1","old_source":OLD_SOURCE,"new_source":NEW_SOURCE,
            "old":old,"new":new,"same_test_signer":True,"owner_signer":False,"api":args.api,
            "physical_device_verified":False,"synthetic_only":True,"passed":False}
    try:
        device.install(args.old_apk,False); device.installed(old["sha256"]); uid=device.uid()
        device.grant_initial_roles()
        for permission in ("READ_CALL_LOG","READ_CONTACTS","WRITE_CONTACTS","READ_PHONE_STATE") + (("POST_NOTIFICATIONS",) if args.api >= 33 else ()):
            device.shell("pm","grant",PKG,"android.permission."+permission)
        stage="old_launcher_with_legal"
        device.launch()
        device.visible("legal_welcome");device.press("legal_reviewed");device.visible("settings")
        device.require_no_legal_prompt()
        stage="old_seed_retained_appearance"
        device.seed_appearance()
        device.vibration(True)
        device.require_no_legal_prompt()
        require(not (common.crash_events(device)-previous_events),"old app crash/ANR during fixture")
        # Leave an actual stopped old Activity/task for Android's normal replacement path.
        # A package update may retain or remove that task depending on the OS. Do not clear
        # its state yourself before checking the installer-style first launch.
        device.appearance()
        device.shell("input","keyevent","KEYCODE_HOME")
        stage="replace_without_clear"
        device.install(args.new_apk,True);device.installed(new["sha256"])
        require(device.uid()==uid,"package uid changed")
        device.assert_roles()
        stage="new_first_launcher_without_force_stop"
        device.launch(force_stop=False)
        stage="new_sustained_cold_launcher"
        for _ in range(3):
            device.launch(force_stop=True)
            device.require_no_legal_prompt()
        stage="verify_retained_appearance"
        device.verify_appearance()
        require(device.vibration()==True,"retained vibration marker changed")
        device.require_no_legal_prompt()
        require(not (common.crash_events(device)-previous_events),"app crash/ANR during upgrade")
        report.update({"passed":True,"uid_retained":True,"roles_retained":True,"legal_retained":True,
                       "appearance_retained":True,"vibration_retained":True,"first_launch_without_force_stop":True,
                       "sustained_cold_launch":True})
    except (ProbeError, OSError, subprocess.TimeoutExpired, ET.ParseError) as exc:
        report.update({"failed_stage":stage,"failure_class":type(exc).__name__})
        # A retained fixture launch crash remains an actual failed test;
        # this bounded synthetic artifact explains it, not suppresses it.
        if stage in ("new_first_launcher_without_force_stop","new_sustained_cold_launcher","verify_retained_appearance"):
            report["synthetic_failure"]=collect_synthetic_failure(device,previous_events)
        raise
    finally:
        device.cleanup_dump()
        args.output.write_text(json.dumps(report,indent=2)+"\n")

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--serial",required=True)
    parser.add_argument("--api",type=int,choices=(29,36),required=True)
    for name in ("old-source","new-source","old-apk","new-apk","tools","output"):
        parser.add_argument("--"+name,type=Path,required=True)
    try:
        run(parser.parse_args())
    except (ProbeError,OSError,subprocess.TimeoutExpired,ET.ParseError) as exc:
        # Never emit unbounded subprocess or UI hierarchy content.
        print("Disposable retained-release startup probe failed:",str(exc) if isinstance(exc,ProbeError) else type(exc).__name__)
        return 1
    print("Disposable retained-release startup probe passed")
    return 0

if __name__=="__main__":
    raise SystemExit(main())
