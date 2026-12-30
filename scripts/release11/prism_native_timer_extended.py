#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Targeted post-fix Android verification and synthetic evidence only."""
import shutil, argparse, collections, hashlib, io, json, os, pathlib as P, re, signal, subprocess, tempfile, time
from patch112_targeted import PKG,RUNNER,command,need,parse_one,row,png_dimensions
from patch120_targeted import candidate_failure_summary

SOURCE=os.environ["PRISM_SOURCE_SHA"]
api_arg=argparse.ArgumentParser()
api_arg.add_argument("--api",choices=("29","37.2"),required=True)
options=api_arg.parse_args()
api=options.api
need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")=="DarkLineDIXX/darkline-phone","CI only")
command("git","merge-base","--is-ancestor",SOURCE,"HEAD")
need(not command("git","diff","--name-only",SOURCE,"HEAD","--","app/src/main","app/build.gradle.kts").stdout.strip(),"exact integrated production source")
out=P.Path("prism-native-timer-extended")/api
out.mkdir(parents=True,exist_ok=False)
devs=[x.split()[0] for x in command("adb","devices").stdout.decode().splitlines() if len(x.split())==2 and x.split()[1]=="device"]
need(len(devs)==1 and re.fullmatch(r"emulator-\d+",devs[0]),"one disposable AVD")
serial=devs[0]
def adb(*a,timeout=180,ok=True):return command("adb","-s",serial,*a,timeout=timeout,ok=ok)
def shell(*a,timeout=180,ok=True):return adb("shell",*a,timeout=timeout,ok=ok)
def prop(n):return shell("getprop",n).stdout.decode().strip()
need((prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1") and prop("ro.hardware") in ("ranchu","goldfish") and prop("ro.product.cpu.abi")=="x86_64","disposable x86_64 only")
need((api=="29" and prop("ro.build.version.sdk")=="29") or (api=="37.2" and prop("ro.build.version.sdk")=="37" and (prop("ro.build.version.sdk_full")=="37.2" or prop("ro.build.version.sdk_minor")=="2")),"exact requested API")
apk=P.Path("app/build/outputs/apk/debug/app-debug.apk");test=P.Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
ar,tr=row(apk),row(test)
need(not shell("pm","path",PKG,ok=False).stdout.strip(),"fresh AVD")
for x in ((str(apk),),("-t",str(test))):need(b"Success" in adb("install",*x,timeout=240).stdout.splitlines(),"installed fixture")
tool=P.Path(os.environ["ANDROID_HOME"])/"build-tools/36.0.0/aapt2"
badging=command(str(tool),"dump","badging",str(apk)).stdout.decode()
version=dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'",next(x for x in badging.splitlines() if x.startswith("package:"))))
need(version.get("name")==PKG and version.get("versionName")=="1.2.1" and version.get("versionCode")=="6","actual version 1.2.1 code6")
role_help=shell("cmd","role","help",ok=False).stdout.decode()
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
            right=user and re.sub(r"^name\s*[:=]\s*","",line)==role;found|=right
        elif re.match(r"^holders\s*[:=]",line) and right:own|=re.sub(r"^holders\s*[:=]\s*","",line)==PKG
    return found and own
for role in ("android.app.role.DIALER","android.app.role.CALL_SCREENING"):
    for _ in range(3):
        if held(role):break
        try:shell("cmd","role","add-role-holder","--user","0",role,PKG,timeout=20,ok=False)
        except subprocess.TimeoutExpired:pass
        for _ in range(8):
            if held(role):break
            time.sleep(1)
    need(held(role),"assigned role")
for p in ("READ_CONTACTS","READ_CALL_LOG","READ_PHONE_STATE"):
    shell("pm","grant",PKG,"android.permission."+p)
if api!="29":shell("pm","grant",PKG,"android.permission.POST_NOTIFICATIONS")
results=[]
matrix_results=[]
screens={}
failures=[]
def force_stop():shell("am","force-stop",PKG)
def set_geometry(w,h,f,locale):
    force_stop()
    shell("settings","put","system","accelerometer_rotation","0")
    shell("wm","user-rotation","lock","1" if w>h else "0",ok=False)
    shell("settings","put","system","user_rotation","1" if w>h else "0")
    expected=sorted((2*w,2*h))
    # Fresh API29 AVD gets the long matched viewport first, not after shrinking.
    # Avoid resetting forced size/density between cases, which was unstable on API29.
    for attempt in range(3):
        result=shell("wm","size",f"{2*min(w,h)}x{2*max(w,h)}",ok=False)
        shell("wm","density","320",ok=False)
        time.sleep(3)
        size=shell("wm","size").stdout.decode()
        density=shell("wm","density").stdout.decode()
        sizes=re.findall(r"Override size:\s*(\d+)x(\d+)",size)
        if not sizes:sizes=re.findall(r"Physical size:\s*(\d+)x(\d+)",size)
        density_ok=("Override density: 320" in density or ("Override density:" not in density and "Physical density: 320" in density))
        print("PRISM_VIEWPORT",json.dumps({"api":api,"requested_dp":[w,h],"wm_size":size.strip(),
              "wm_density":density.strip(),"attempt":attempt+1,"size_command_exit":result.returncode}),flush=True)
        if sizes and sorted(map(int,sizes[-1]))==expected and density_ok:break
    need(bool(sizes) and sorted(map(int,sizes[-1]))==expected and density_ok,"wm requested override not confirmed")
    shell("settings","put","system","font_scale",str(f))
    if api!="29":
        shell("cmd","locale","set-app-locales",PKG,"--user","0","--locales",locale)
    time.sleep(4)
    force_stop()
    time.sleep(1)
def read_remote(file,limit=200_000,png=False):
    # run-as cat on some AVDs emits an error string with exit 0. Require
    # exact independently observed byte length and PNG signature/end before retaining.
    for attempt in range(3 if png else 1):
        st=adb("shell","run-as",PKG,"stat","-c","%s",file,ok=False,timeout=10)
        size_text=st.stdout.decode("utf-8","replace").strip()
        if st.returncode or not re.fullmatch(r"\d{1,9}",size_text):return None
        size=int(size_text)
        if not 0<size<=limit:return None
        r=adb("exec-out","run-as",PKG,"cat",file,ok=False,timeout=10)
        if r.returncode==0 and len(r.stdout)==size:
            if not png or (size>24 and r.stdout[:8]==b"\x89PNG\r\n\x1a\n" and r.stdout[-8:-4]==b"IEND"):
                return r.stdout
        if png:time.sleep(.4)
    return None
def status(raw,rc,cls,m):
    try:
        need(rc==0,"instrumentation command")
        return {"passed":True,**parse_one(raw,cls,m)}
    except ValueError:
        return {"passed":False,"class":cls,"method":m,"failure":candidate_failure_summary(raw)}
def instrument(cls,m,extra=(),timeout=120):
    force_stop()
    try:
        r=shell("am","instrument","-w","-r","-e","class",cls+"#"+m,*extra,RUNNER,timeout=timeout,ok=False)
        return status(r.stdout,r.returncode,cls,m)
    except subprocess.TimeoutExpired:
        force_stop()
        return {"passed":False,"class":cls,"method":m,"failure":"timeout"}
def save_png(name,payload,target):
    need(24<len(payload)<=10_000_000,"bounded actual PNG")
    w,h=png_dimensions(payload);p=target/name;p.write_bytes(payload)
    screens[str(p.relative_to(out))]={**row(p),"width":w,"height":h}
# Extended independent-clock recording on exact current runtime, no virtual Compose clock.
set_geometry(393,886,1.0,"ru-RU")
setup=instrument("com.darkline.phone.ui.PrismP1FixtureSetupAndroidTest","freshVisualFixture")
need(setup["passed"],"fresh data-free dark fixture setup")
folder="cache/prism-native-timer-evidence"
shell("run-as",PKG,"rm","-rf",folder,ok=False)
cls="com.darkline.phone.debug.PrismNativeTimerAndroidTest"
method="sixtySecondNativeCallLifecycleWithTwoIndependentClocks"
record="/data/local/tmp/prism-native-timer-extended.mp4"
shell("rm","-f",record,ok=False)
force_stop()
proc=rec=None
started=finished=False
r={"passed":False,"class":cls,"method":method}
independent={"clock":"emulator /proc/uptime CLOCK_BOOTTIME sampled by external adb runner; host monotonic corroboration",
 "recording":"unmodified screenrecord; video PTS independent of app-display timer"}
def clock_sample():
    a=time.monotonic_ns()
    p=shell("cat","/proc/uptime",timeout=8)
    b=time.monotonic_ns()
    parts=p.stdout.decode().strip().split()
    need(len(parts)==2 and re.fullmatch(r"\d+\.\d+",parts[0]) is not None,"actual device uptime")
    return {"device_uptime_ms":int(float(parts[0])*1000),"host_monotonic_before_ns":a,"host_monotonic_after_ns":b}
def stage(name):
    b=read_remote(folder+"/"+name,400)
    if not b:return None
    try:
        v=json.loads(b)
        if v.get("synthetic_only") is True and isinstance(v.get("elapsed_realtime_ms"),int) and v["elapsed_realtime_ms"]>0:return v
    except (ValueError,TypeError,AttributeError):pass
    return None
try:
    with tempfile.TemporaryFile() as raw:
        proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+method,RUNNER],stdout=raw,stderr=subprocess.STDOUT)
        until=time.monotonic()+65
        while proc.poll() is None and time.monotonic()<until:
            ready=stage("video.ready")
            if ready:
                started=True
                independent["app_ready_marker"]=ready
                independent["before_recorder_launch"]=clock_sample()
                rec=subprocess.Popen(["adb","-s",serial,"shell","screenrecord","--time-limit","150",record],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                independent["after_recorder_launch"]=clock_sample()
                break
            time.sleep(.08)
        if started:
            until=time.monotonic()+145
            while proc.poll() is None and time.monotonic()<until:
                fin=stage("video.finished")
                if fin:
                    finished=True;independent["app_finished_marker"]=fin;independent["before_recorder_stop"]=clock_sample();break
                time.sleep(.1)
            if rec is not None and rec.poll() is None:
                shell("pkill","-INT","screenrecord",ok=False,timeout=5)
                try:rec.wait(timeout=15)
                except subprocess.TimeoutExpired:rec.kill();rec.wait(timeout=5)
                independent["after_recorder_stop"]=clock_sample()
        rc=proc.wait(timeout=35);raw.seek(0);r=status(raw.read(),rc,cls,method)
except Exception as ex:
    r={"passed":False,"class":cls,"method":method,"failure":type(ex).__name__}
finally:
    if rec is not None and rec.poll() is None:rec.kill();rec.wait(timeout=5)
    if proc is not None and proc.poll() is None:proc.kill();proc.wait(timeout=5)
    if started:
        p=adb("exec-out","cat",record,ok=False,timeout=60)
        if p.returncode==0 and 1000<len(p.stdout)<=150_000_000 and p.stdout[4:8]==b"ftyp":
            video=out/"native-continuous-original.mp4";video.write_bytes(p.stdout);r["video"]=row(video)
            if shutil.which("ffprobe"):
                probe=command("ffprobe","-v","error","-show_entries","format=duration:stream=codec_type,codec_name,width,height","-of","json",str(video),ok=False)
                if probe.returncode==0:
                    metadata=json.loads(probe.stdout);r["video_metadata"]=metadata
                    r["video_duration_seconds"]=float(metadata.get("format",{}).get("duration","0"))
                    r["video_audio_stream_count"]=sum(v.get("codec_type")=="audio" for v in metadata.get("streams",[]))
    shell("rm","-f",record,ok=False)
timer=read_remote(folder+"/timer.json",400_000)
if timer:
    evidence=json.loads(timer)
    need(evidence.get("synthetic_only")==True and evidence.get("virtual_compose_clock")==False,"actual native timer evidence")
    (out/"timer.json").write_bytes(timer);r["timer_report"]=evidence
failure_image=read_remote(folder+"/synthetic-failure.png",10_000_000,png=True)
if failure_image:
    save_png("synthetic-failure.png",failure_image,out)
(out/"independent-clock.json").write_text(json.dumps(independent,ensure_ascii=False,indent=2)+"\n")
r.update({"video_ready":started,"video_finished":finished,"source":SOURCE,"control":command("git","rev-parse","HEAD").stdout.decode().strip(),
    "version":version.get("versionName"),"version_code":version.get("versionCode"),"api":api,
    "debug_apk":ar,"test_apk":tr,"physical_verified":False,"release_uploaded":False,"independent_clock":independent})
t=r.get("timer_report",{});r["passed"]=bool(r.get("passed") and started and finished and r.get("video") and t.get("passed") is True
    and r.get("video_duration_seconds",0)>=60 and r.get("video_audio_stream_count")==0 and t.get("continuous_marker_interval_ms",0)>=64_000)
(out/"proof.json").write_text(json.dumps(r,ensure_ascii=False,indent=2)+"\n")
print("PRISM_EXTENDED_NATIVE_SUMMARY",json.dumps({"passed":r["passed"],"video_ready":started,"video_finished":finished,
    "video_duration_seconds":r.get("video_duration_seconds"),"sample_count":len(t.get("samples",[])),
    "events":t.get("events",[]),"failure":r.get("failure"),"timer_report":t},ensure_ascii=False),flush=True)
need(r["passed"],"extended native timer actual 60s gate failed; retain actual partial evidence")
