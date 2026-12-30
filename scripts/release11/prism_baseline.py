#!/usr/bin/env python3
"""Narrow synthetic-only baseline probe. Never signs or uploads APKs."""
import hashlib, json, os, pathlib, re, subprocess, time
from patch112_targeted import PKG, RUNNER, command, need, parse_one, row, png_dimensions
from patch120_targeted import candidate_failure_summary

BASE="a6f02e409c5cd229323b537fe8dc75105496a39e"
need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")=="DarkLineDIXX/darkline-phone","CI only")
command("git","merge-base","--is-ancestor",BASE,"HEAD")
need(not command("git","diff","--name-only",BASE,"HEAD","--","app/src/main","app/build.gradle.kts").stdout.strip(),"production source unchanged")
devs=[l.split()[0] for l in command("adb","devices").stdout.decode().splitlines() if len(l.split())==2 and l.split()[1]=="device"]
need(len(devs)==1 and re.fullmatch(r"emulator-\d+",devs[0]),"fresh disposable AVD")
serial=devs[0]
def adb(*a,timeout=180,ok=True): return command("adb","-s",serial,*a,timeout=timeout,ok=ok)
def shell(*a,timeout=180,ok=True): return adb("shell",*a,timeout=timeout,ok=ok)
def prop(n):return shell("getprop",n).stdout.decode().strip()
need((prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1") and prop("ro.hardware") in ("ranchu","goldfish") and prop("ro.product.cpu.abi")=="x86_64","disposable x86_64 AVD")
need(prop("ro.build.version.sdk")=="37","API37 baseline")
apk=pathlib.Path("app/build/outputs/apk/debug/app-debug.apk");test=pathlib.Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
need(not shell("pm","path",PKG,ok=False).stdout.strip(),"fresh install")
for args in ((str(apk),),("-t",str(test))):
    need(b"Success" in adb("install",*args,timeout=240).stdout.splitlines(),"installed test fixture")
need("instrumentation:"+RUNNER+" (target="+PKG+")" in shell("pm","list","instrumentation").stdout.decode().splitlines(),"exact runner")
role_help=shell("cmd","role","help",ok=False).stdout.decode("utf-8","replace")
def held(role):
    if "get-role-holders" in role_help:
        r=shell("cmd","role","get-role-holders","--user","0",role,ok=False)
        return r.returncode==0 and PKG in {v.strip() for v in re.split(r"[;\r\n]",r.stdout.decode("utf-8","replace"))}
    r=shell("dumpsys","role",ok=False)
    if r.returncode!=0:return False
    user=right=found=own=False
    for line in r.stdout.decode("utf-8","replace").splitlines():
        line=line.strip()
        if re.match(r"^user_id\s*[:=]",line):
            user=re.sub(r"^user_id\s*[:=]\s*","",line)=="0";right=False
        elif re.match(r"^name\s*[:=]",line):
            right=user and re.sub(r"^name\s*[:=]\s*","",line)==role
            found|=right
        elif re.match(r"^holders\s*[:=]",line) and right:
            own|=re.sub(r"^holders\s*[:=]\s*","",line)==PKG
    return found and own
for role in ("android.app.role.DIALER","android.app.role.CALL_SCREENING"):
    for _ in range(3):
        if held(role):break
        try:shell("cmd","role","add-role-holder","--user","0",role,PKG,timeout=20,ok=False)
        except subprocess.TimeoutExpired:pass
        for _ in range(8):
            if held(role): break
            time.sleep(1)
    need(held(role),"role assigned")
for permission in ("READ_CONTACTS","READ_CALL_LOG","READ_PHONE_STATE","POST_NOTIFICATIONS"):
    shell("pm","grant",PKG,"android.permission."+permission)
shell("wm","size","786x1772");shell("wm","density","320")
shell("settings","put","system","font_scale","1.0")
shell("cmd","locale","set-app-locales",PKG,"--user","0","--locales","ru-RU")
print("Fixture window",shell("wm","size").stdout.decode().strip(),shell("wm","density").stdout.decode().strip(),flush=True)
shell("am","force-stop",PKG)
out=pathlib.Path("prism-baseline")
out.mkdir(exist_ok=False)
cls="com.darkline.phone.debug.PrismBaselineAndroidTest";method="actualDebugLabFiveStates"
r=shell("am","instrument","-w","-r","-e","class",cls+"#"+method,RUNNER,timeout=240,ok=False)
status=None
try:
    need(r.returncode==0,"instrumentation shell")
    status=parse_one(r.stdout,cls,method)
except ValueError:
    print("SANITIZED_BASELINE_FAILURE",json.dumps(candidate_failure_summary(r.stdout),sort_keys=True),flush=True)
pngs={}
for theme in ("dark","amoled"):
    for st in range(1,6):
        name=f"{theme}-C0{st}.png"
        rr=adb("exec-out","run-as",PKG,"cat","cache/prism-baseline-evidence/"+name,ok=False)
        if rr.returncode==0 and 24<len(rr.stdout)<=10_000_000:
            w,h=png_dimensions(rr.stdout);path=out/name;path.write_bytes(rr.stdout);pngs[name]={**row(path),"width":w,"height":h}
rr=adb("exec-out","run-as",PKG,"cat","cache/prism-baseline-evidence/bounds.json",ok=False)
if rr.returncode==0 and 0<len(rr.stdout)<=200_000:
    bounds=json.loads(rr.stdout)
    need(bounds["schema"]=="darkline-prism-baseline-v1" and bounds["synthetic_only"],"bounded synthetic evidence")
    (out/"bounds.json").write_bytes(rr.stdout)
else:bounds={}
proof={"source":BASE,"test_control":command("git","rev-parse","HEAD").stdout.decode().strip(),"debug_apk":row(apk),"test_apk":row(test),"api":prop("ro.build.version.sdk"),"full_api":prop("ro.build.version.sdk_full"),"test_passed":status is not None,"synthetic_only":True,"physical_verified":False,"actual_real_calls":False,"captures":pngs,"observed_states":len(bounds.get("states",[]))}
(out/"proof.json").write_text(json.dumps(proof,indent=2)+"\n")
print("BASELINE EVIDENCE",json.dumps({"test_passed":proof["test_passed"],"states":proof["observed_states"],"png_count":len(pngs)}),flush=True)
need(status is not None and len(pngs)==10 and len(bounds.get("states",[]))==10,"ten actual synthetic observations required")
