#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Targeted post-fix Android verification and synthetic evidence only."""
import argparse, collections, hashlib, io, json, os, pathlib as P, re, signal, subprocess, tempfile, time
from patch112_targeted import PKG,RUNNER,command,need,parse_one,row,png_dimensions
from patch120_targeted import candidate_failure_summary

SOURCE=os.environ["PRISM_SOURCE_SHA"]
api_arg=argparse.ArgumentParser()
api_arg.add_argument("--api",choices=("29","37.2"),required=True)
api_arg.add_argument("--mode",choices=("missing","final-changed"),default="missing")
options=api_arg.parse_args()
api=options.api
mode=options.mode
need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")=="DarkLineDIXX/darkline-phone","CI only")
command("git","merge-base","--is-ancestor",SOURCE,"HEAD")
need(not command("git","diff","--name-only",SOURCE,"HEAD","--","app/src/main","app/build.gradle.kts").stdout.strip(),"exact integrated production source")
out=P.Path("prism-post")/api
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
    # The legacy default AVD clamps forced size to 2x its physical 320x640.
    # Use 160dpi (1px/dp) on API29 for exact logical geometry; never compare these pixels to modern 2x.
    scale=1 if api=="29" else 2
    dpi=160*scale
    expected=sorted((scale*w,scale*h))
    # Fresh API29 AVD gets the long matched viewport first, not after shrinking.
    # Avoid resetting forced size/density between cases, which was unstable on API29.
    for attempt in range(3):
        result=shell("wm","size",f"{scale*min(w,h)}x{scale*max(w,h)}",ok=False)
        shell("wm","density",str(dpi),ok=False)
        time.sleep(3)
        size=shell("wm","size").stdout.decode()
        density=shell("wm","density").stdout.decode()
        sizes=re.findall(r"Override size:\s*(\d+)x(\d+)",size)
        if not sizes:sizes=re.findall(r"Physical size:\s*(\d+)x(\d+)",size)
        density_ok=(f"Override density: {dpi}" in density or ("Override density:" not in density and f"Physical density: {dpi}" in density))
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
def contrast(p,bounds):
    """Outcome tagged title rect: compare dominant background with visible frequent glyph colors."""
    try:
        s=next(v for v in bounds["states"] if v["state"]=="C05")
        r=s["tags_dp"]["debug_lab_outcome"][0];root=s["root_bounds_dp"];density=s["density"]
        box=[round((v-root[0 if i%2==0 else 1])*density) for i,v in enumerate(r)]
        try:
            from PIL import Image
            im=Image.open(p).convert("RGB").crop(tuple(box))
            colors=collections.Counter(im.getdata())
        except ImportError:
            # Android Bitmap.compress outputs non-interlaced 8-bit RGB/RGBA PNG.
            import struct,zlib
            raw=p.read_bytes();pos=8;parts=[]
            while pos<len(raw):
                length=struct.unpack(">I",raw[pos:pos+4])[0];typ=raw[pos+4:pos+8];data=raw[pos+8:pos+8+length];pos+=length+12
                if typ==b"IHDR":
                    width,height,bits,col,comp,flt,inter=struct.unpack(">IIBBBBB",data)
                    need(bits==8 and col in (2,6) and not inter,"expected Android RGB/RGBA PNG")
                if typ==b"IDAT":parts.append(data)
                if typ==b"IEND":break
            bpp=4 if col==6 else 3;stride=width*bpp;decoded=zlib.decompress(b"".join(parts));prev=bytearray(stride);colors=collections.Counter();x0,y0,x1,y1=box
            need(0<=x0<x1<=width and 0<=y0<y1<=height and len(decoded)==height*(stride+1),"tag bounded in PNG")
            def paeth(a,b,c):
                p=a+b-c;pa,pb,pc=abs(p-a),abs(p-b),abs(p-c)
                return a if pa<=pb and pa<=pc else b if pb<=pc else c
            for y in range(y1):
                off=y*(stride+1);mode=decoded[off];cur=bytearray(decoded[off+1:off+1+stride])
                for x in range(stride):
                    a=cur[x-bpp] if x>=bpp else 0;b=prev[x];c=prev[x-bpp] if x>=bpp else 0
                    if mode:cur[x]=(cur[x]+(a if mode==1 else b if mode==2 else (a+b)//2 if mode==3 else paeth(a,b,c)))&255
                if y>=y0:
                    colors.update(tuple(cur[x:x+3]) for x in range(x0*bpp,x1*bpp,bpp))
                prev=cur
        n=sum(colors.values());bg=colors.most_common(1)[0][0]
        def lum(rgb):
            c=[v/255 for v in rgb];c=[v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4 for v in c]
            return sum(a*k for a,k in zip(c,(.2126,.7152,.0722)))
        l=lum(bg)
        freq=[((max(l,lum(c))+.05)/(min(l,lum(c))+.05),c,k) for c,k in colors.items() if c!=bg and k>=max(20,n*.001)]
        best=max(freq,default=(1.0,bg,n))
        return {"measured":True,"background_rgb":bg,"glyph_rgb":best[1],"glyph_pixels":best[2],"ratio":best[0],"passed":best[0]>=4.5}
    except Exception as ex:
        return {"measured":False,"passed":False,"error_type":type(ex).__name__}
CLS="com.darkline.phone.debug.PrismPostGeometryAndroidTest";METHOD="fiveStateGeometry"
def video_observation(extra,target):
    force_stop();folder="cache/prism-post-evidence";record="/data/local/tmp/prism-synthetic-sequence.mp4"
    shell("rm","-f",record,ok=False)
    proc=rec=None;started=False;finished=False
    with tempfile.TemporaryFile() as raw:
        try:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",CLS+"#"+METHOD,*extra,RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            deadline=time.monotonic()+120
            while proc.poll() is None and time.monotonic()<deadline:
                if not started and read_remote(folder+"/video.ready",100)==b"synthetic lab only":
                    rec=subprocess.Popen(["adb","-s",serial,"shell","screenrecord","--bit-rate","2000000","--time-limit","100",record],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                    started=True
                if started and not finished and read_remote(folder+"/video.finished",100)==b"synthetic sequence complete":
                    shell("pkill","-INT","screenrecord",ok=False,timeout=5)
                    finished=True
                time.sleep(.25)
            if proc.poll() is None:proc.kill();proc.wait(timeout=5);force_stop()
            raw.seek(0);result=status(raw.read(),proc.returncode,CLS,METHOD)
        finally:
            if rec is not None:
                if rec.poll() is None:
                    shell("pkill","-INT","screenrecord",ok=False,timeout=5)
                    try:rec.wait(timeout=12)
                    except subprocess.TimeoutExpired:rec.kill();rec.wait(timeout=5)
                if started and finished:
                    # No outside application or personal data: capture only between test-owned markers.
                    r=adb("exec-out","cat",record,timeout=30,ok=False)
                    if r.returncode==0 and 12<len(r.stdout)<=30_000_000 and r.stdout[4:8]==b"ftyp":
                        p=target/"synthetic-sequence.mp4";p.write_bytes(r.stdout);result["video"]={**row(p),"started_after_lab":True,"stopped_before_exit":True}
                shell("rm","-f",record,ok=False)
            if proc is not None and proc.poll() is None:proc.kill();proc.wait(timeout=5)
    return result
def run_case(w,h,f,theme,locale,palette="system",capture="none",video=False,retry=0):
    label=f"{locale}-{w}x{h}-{str(f).replace('.','_')}-{theme}-{palette}"+("-retry" if retry else "")
    target=out/label;target.mkdir()
    try:set_geometry(w,h,f,locale)
    except Exception as ex:
        row={"case":label,"passed":False,"failure":"fixture_geometry_override_"+type(ex).__name__,"observed":[]}
        matrix_results.append(row)
        if retry==0:run_case(w,h,f,theme,locale,palette,capture,video,1)
        else:failures.append(label)
        return
    folder="cache/prism-post-evidence"
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
    extra=[]
    for k,v in {"prism_case":label,"prism_theme":theme,"prism_palette":palette,"prism_capture":capture,
                   "prism_video":"1" if video else "0","prism_width":str(w),"prism_height":str(h),"prism_font":str(f)}.items():
        extra.extend(["-e",k,str(v)])
    try:r=video_observation(extra,target) if video else instrument(CLS,METHOD,extra,timeout=100)
    except Exception as ex:r={"passed":False,"failure":type(ex).__name__}
    b=read_remote(folder+"/bounds.json",500_000)
    bounds={}
    if b:
        bounds=json.loads(b);need(bounds.get("synthetic_only") is True,"safe synthetic bounds only");(target/"bounds.json").write_bytes(b)
    names=["C01.png","C02.png","C03.png","C04.png","C05.png"] if capture=="five" else ["C01.png","C02.png"] if capture=="pair" else []
    if b and bounds.get("entry_stages") and not bounds.get("states"): names+=["entry-failure.png"]
    if video:names += ["X01-repeat-ring.png","X02-answer.png","X03-audio.png","X04-keypad.png","X05-hold.png","X06-resume.png","X07-second-ring.png","X08-two-lines.png","X09-merge.png","X09-lines.png","X10-result.png","X11-repeat.png"]
    missing=[]
    for name in names:
        image=read_remote(folder+"/"+name,10_000_000,png=True)
        if image:
            try:save_png(name,image,target)
            except ValueError:missing.append(name)
        elif name not in ("X09-merge.png","X09-lines.png","entry-failure.png"):missing.append(name)
    expected=["C01","C02","C03","KEYPAD","C04","RESUME","C05"]
    actual=[v["state"] for v in bounds.get("states",[])]
    r.update({"case":label,"requested_dp":[w,h],"font":f,"theme":theme,"locale":locale,"observed":actual,"violations":bounds.get("violations",[]),"bounds_present":bool(bounds)})
    r["missing_required_pngs"]=missing
    r["entry_stages"]=bounds.get("entry_stages",[])
    if capture=="pair":r["passed"]=bool(r.get("passed")) and not missing
    if capture=="five":
        r["contrast_C05"]=contrast(target/"C05.png",bounds)
        r["passed"]=bool(r.get("passed")) and all((target/f"C0{i}.png").is_file() for i in range(1,6)) and r["contrast_C05"]["passed"]
    if video:
        r["continuous_frame_sequence"]=all((target/name).is_file() for name in ("X01-repeat-ring.png","X02-answer.png","X03-audio.png","X04-keypad.png","X05-hold.png","X06-resume.png","X07-second-ring.png","X08-two-lines.png","X10-result.png","X11-repeat.png")) and any((target/name).is_file() for name in ("X09-merge.png","X09-lines.png"))
        r["passed"]=bool(r.get("passed")) and r["continuous_frame_sequence"]
    r["passed"]=bool(r.get("passed")) and actual==expected and not r["violations"]
    only_geometry_mismatch=any(v=="actual window differs from requested dp" for v in r["violations"])
    if retry==0 and only_geometry_mismatch:
        r["superseded_by_explicit_viewport_retry"]=True
    matrix_results.append(r)
    if not r["passed"] and not (retry==0 and only_geometry_mismatch):failures.append(label)
    print("PRISM_CASE",json.dumps({"case":label,"passed":r["passed"],"observed":actual,"violations":r["violations"],"failure":r.get("failure"),"contrast":r.get("contrast_C05"),"entry_stages":r.get("entry_stages") if not r["passed"] else []},ensure_ascii=False),flush=True)
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
    if retry==0 and only_geometry_mismatch:run_case(w,h,f,theme,locale,palette,capture,video,1)
def run_method(cls,m):
    r=instrument(cls,m)
    results.append(r)
    if not r["passed"]:failures.append(cls+"#"+m)
    print("PRISM_METHOD",json.dumps({"class":cls,"method":m,"passed":r["passed"],"failure":r.get("failure")}),flush=True)
if api=="37.2":
    if mode=="final-changed":
        run_case(393,886,1.0,"dark","ru-RU",capture="five",video=True)
        run_case(393,886,1.0,"amoled","ru-RU",capture="five")
        for w,h in ((320,568),(360,640),(393,886),(640,360)):
            for f in (1.0,1.3,2.0):
                if (w,h,f)==(393,886,1.0):continue
                run_case(w,h,f,"dark","ru-RU",capture="pair" if (w,h,f)==(320,568,2.0) else "none")
        run_case(840,600,1.0,"dark","ru-RU",capture="pair")
    else:
        run_case(320,568,2.0,"dark","ru-RU",capture="pair")
        run_case(360,640,2.0,"dark","ru-RU",capture="pair")
    run_case(393,886,1.0,"light","en-US",palette="prism",capture="pair")
else:
    run_case(393,886,1.0,"dark","en-US",capture="pair")
    if mode=="final-changed":run_case(320,568,2.0,"dark","en-US",capture="pair")
PFX="com.darkline.phone."
def emu(*args):
    r=adb("emu",*args,timeout=15,ok=False)
    need(r.returncode==0 and b"OK" in r.stdout.splitlines(),"disposable emulator modem command")
    return r.stdout
def modem(priority=False):
    force_stop();number="2025550100"
    if priority:
        cls=PFX+"debug.DebugLabRealPriorityAndroidTest";m="actualEmulatorIngressInvalidatesSyntheticRun";marker="cache/prism-lab-real-priority.txt";pre=b"lab-running\n";arrive=b"real-arrival\n"
    else:
        cls=PFX+"telecom.CallRuntimeRealEmulatorTest";m="emulatorIncomingBindsAndRemoteCancelClearsNotification";marker="cache/verify121-gsm-ringing.txt";pre=None;arrive=b"ringing-and-notification-present\n"
    shell("run-as",PKG,"rm","-f",marker,ok=False)
    need(shell("settings","get","global","zen_mode").stdout.strip()==b"0","foreground modem fixture requires actual DND off; not modifying setting")
    shell("input","keyevent","KEYCODE_WAKEUP");shell("wm","dismiss-keyguard",ok=False)
    started=cancelled=False;proc=None
    try:
        with tempfile.TemporaryFile() as raw:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+m,RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            if pre:
                until=time.monotonic()+40
                while proc.poll() is None and time.monotonic()<until and read_remote(marker,100)!=pre:time.sleep(.3)
                need(read_remote(marker,100)==pre,"actual synthetic lab visible")
            else:time.sleep(5)
            need(proc.poll() is None,"instrumentation waiting for actual modem")
            need(number.encode() not in emu("gsm","list"),"clean modem")
            started=True;emu("gsm","call",number)
            until=time.monotonic()+30;seen=False
            while proc.poll() is None and time.monotonic()<until:
                if read_remote(marker,100)==arrive:seen=True;break
                time.sleep(.3)
            emu("gsm","cancel",number);cancelled=True
            rc=proc.wait(timeout=55);raw.seek(0);r=status(raw.read(),rc,cls,m)
            r.update({"actual_emulator_modem_ingress":True,"actual_marker_observed":seen,"emulator_remote_cancel":True,
                    "physical_carrier_call":False,"passed":bool(r["passed"] and seen and number.encode() not in emu("gsm","list"))})
    except Exception as ex:r={"class":cls,"method":m,"passed":False,"failure":type(ex).__name__}
    finally:
        if started and not cancelled:adb("emu","gsm","cancel",number,ok=False,timeout=15)
        if proc is not None and proc.poll() is None:proc.kill();proc.wait(timeout=5)
        shell("run-as",PKG,"rm","-f",marker,ok=False)
    results.append(r)
    if not r["passed"]:failures.append(cls+"#"+m)
    print("PRISM_MODEM",json.dumps(r),flush=True)
def marked_video(cls,method,target,folder,ready,finished,extras=(),pngs=(),proof_name="proof.json",timeout=100,require_optics=None):
    # Capture only within positive synthetic markers. Native timer test deliberately does not use ComposeTestRule.
    force_stop();target.mkdir()
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
    record="/data/local/tmp/prism-proof-record.mp4"
    shell("rm","-f",record,ok=False)
    proc=rec=None;started=done=False
    r={"passed":False,"class":cls,"method":method}
    try:
        with tempfile.TemporaryFile() as raw:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+method,*extras,RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            until=time.monotonic()+65
            while proc.poll() is None and time.monotonic()<until:
                if read_remote(folder+"/video.ready",100)==ready:
                    started=True
                    rec=subprocess.Popen(["adb","-s",serial,"shell","screenrecord","--time-limit","120",record],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                    break
                time.sleep(.1)
            if started:
                until=time.monotonic()+timeout
                while proc.poll() is None and time.monotonic()<until:
                    if read_remote(folder+"/video.finished",100)==finished:
                        done=True;break
                    time.sleep(.1)
                if rec is not None and rec.poll() is None:
                    shell("pkill","-INT","screenrecord",ok=False,timeout=5)
                    try:rec.wait(timeout=15)
                    except subprocess.TimeoutExpired:rec.kill();rec.wait(timeout=5)
            rc=proc.wait(timeout=35);raw.seek(0);r=status(raw.read(),rc,cls,method)
    except Exception as ex:r={"passed":False,"class":cls,"method":method,"failure":type(ex).__name__}
    finally:
        if rec is not None and rec.poll() is None:rec.kill();rec.wait(timeout=5)
        if proc is not None and proc.poll() is None:proc.kill();proc.wait(timeout=5)
        if started:
            p=adb("exec-out","cat",record,ok=False,timeout=30)
            if p.returncode==0 and 1000<len(p.stdout)<=80_000_000 and p.stdout[4:8]==b"ftyp":
                video=target/"actual-sequence.mp4";video.write_bytes(p.stdout)
                r["video"]=row(video)
        shell("rm","-f",record,ok=False)
    data=read_remote(folder+"/"+proof_name,200_000)
    if data:
        evidence=json.loads(data)
        (target/proof_name).write_bytes(data)
        r["structured_proof"]=evidence
    found=[]
    for name in pngs:
        pic=read_remote(folder+"/"+name,10_000_000,png=True)
        if pic:
            try:save_png(name,pic,target);found.append(name)
            except ValueError:pass
    r["video_ready"]=started;r["video_finished"]=done;r["pngs"]=found
    acceptable=bool(r.get("passed") and started and done and r.get("video") and data)
    e=r.get("structured_proof",{})
    if require_optics is not None:
        acceptable=acceptable and e.get("synthetic_assets_only") is True and e.get("audio_tracks")==0 and e.get("complete") is True
        acceptable=acceptable and e.get("policy_eligible")==require_optics
        required=set(pngs)-({"02-edge-optical.png"} if not require_optics else set())
        acceptable=acceptable and required.issubset(found)
        if require_optics:
            acceptable=acceptable and e.get("local_edge_energy_after",1e9)<e.get("local_edge_energy_before",0)*.85 and e.get("outside_pixel_delta",1e9)<4.0
        else:
            acceptable=acceptable and e.get("optical")=="policy_fallback"
    else:
        acceptable=acceptable and e.get("synthetic_only")==True and e.get("virtual_compose_clock")==False and e.get("passed") is True
    r["passed"]=bool(acceptable)
    r["case"]=target.name
    results.append(r)
    if not r["passed"]:failures.append(target.name)
    print("PRISM_MARKED_VIDEO",json.dumps(r,ensure_ascii=False),flush=True)
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
if api=="37.2":
    # Native clock is independently measured and continuously recorded. No frozen Compose test clock.
    try:
        set_geometry(393,886,1.0,"ru-RU")
        setup=instrument(PFX+"ui.PrismP1FixtureSetupAndroidTest","freshVisualFixture")
        results.append(setup)
        if setup["passed"]:
            marked_video(PFX+"debug.PrismNativeTimerAndroidTest","realClockProgressesAcrossAudioHoldResumeAndEnded",
                out/"native-wall-clock", "cache/prism-native-timer-evidence",b"synthetic native lab only",b"native timer complete",
                proof_name="timer.json",timeout=75)
        else:failures.append("native-fixture-setup")
    except Exception as ex:failures.append("native_timer_setup_"+type(ex).__name__)
    # The direct media fixture tests actual decoded local pixels/decoder and optical policy,
    # not a live carrier call or an inference of device capability.
    media_pngs=("01-edge-plain.png","02-edge-optical.png","03-photo-auto.png","04-photo-off.png","05-video-auto.png","05b-video-auto.png","06-video-off.png")
    animation=shell("settings","get","global","animator_duration_scale",ok=False).stdout.decode().strip()
    try:
        for theme in ("light","dark","amoled"):
            marked_video(PFX+"telecom.PrismOpticalMediaAndroidTest","localPhotoAndSilentVideoOptics",
                out/("optical-"+theme),"cache/prism-media-proof",b"ready\n",b"finished\n",
                extras=("-e","prism_media_theme",theme),pngs=media_pngs,require_optics=True)
        # Only the disposable emulator is modified for explicit reduced-motion proof and restored.
        shell("settings","put","global","animator_duration_scale","0")
        need(shell("settings","get","global","animator_duration_scale").stdout.strip() in (b"0",b"0.0"),"actual reduced motion setting")
        marked_video(PFX+"telecom.PrismOpticalMediaAndroidTest","localPhotoAndSilentVideoOptics",
            out/"optical-reduced-motion","cache/prism-media-proof",b"ready\n",b"finished\n",
            extras=("-e","prism_media_theme","dark"),pngs=media_pngs,require_optics=False)
    finally:
        if animation and animation!="null":shell("settings","put","global","animator_duration_scale",animation,ok=False)
        else:shell("settings","delete","global","animator_duration_scale",ok=False)

if api=="37.2" and mode=="final-changed":
    # Explicit compact configuration user-entry and selected second-call control coverage.
    for sw,sh in ((320,568),(360,640)):
        try:
            set_geometry(sw,sh,2.0,"ru-RU")
            run_method(PFX+"debug.DebugLabAndroidTest","compactConfigurationKeepsStartReachable")
        except Exception as ex:failures.append(f"compact_explicit_{sw}_{type(ex).__name__}")
    try:
        set_geometry(393,886,1.0,"ru-RU")
        run_method(PFX+"debug.DebugLabAndroidTest","secondAnswerForegroundSwitchAndEndTargetAreAuthoritative")
    except Exception as ex:failures.append("dual_line_setup_"+type(ex).__name__)
    # Narrow native renderer/Telecom regression after final typography / hero changes.
    run_method(PFX+"telecom.PrismCallGeometryAndroidTest","actualLabGeometryAndSingleEndedReturn")
    run_method(PFX+"telecom.PrismCallGeometryAndroidTest","conferenceTargetsDisappearAndUnknownDurationStaysUnknown")
    # Notification builder and actual foreground modem passed on the same exact source run 52698026260.
    # Retain those proofs separately; only failed geometry and native/media tests rerun.
def locked_c08(mode):
    # Separate actual emulator modem attempt, with app background and display sleeping.
    # appops changed ONLY on the disposable emulator, restored after both scenarios.
    cls=PFX+"telecom.CallRuntimeBackgroundLockEmulatorTest"
    m="backgroundLockedIncomingAndRemoteCancel"
    marker="cache/prism-c08-stage.txt"
    proof_file="cache/prism-c08-proof.json"
    target=out/("C08-"+mode);target.mkdir()
    force_stop();number="5550101"
    shell("run-as",PKG,"rm","-f",marker,proof_file,ok=False)
    requested="allow" if mode=="allowed" else "deny"
    appop=shell("cmd","appops","set",PKG,"USE_FULL_SCREEN_INTENT",requested,ok=False)
    current=shell("cmd","appops","get",PKG,"USE_FULL_SCREEN_INTENT",ok=False)
    op_ok=appop.returncode==0 and requested in current.stdout.decode("utf-8","replace")
    print("C08_APP_OP",json.dumps({"case":mode,"set_exit":appop.returncode,"requested":requested,"observed":op_ok}),flush=True)
    # Do not change DND: the actual test observes it independently. No external network.
    shell("input","keyevent","KEYCODE_WAKEUP")
    shell("wm","dismiss-keyguard",ok=False)
    started=cancelled=False
    proc=None
    def wait_stage(name,seconds):
        until=time.monotonic()+seconds;expected=(name+"\n").encode()
        while proc is not None and proc.poll() is None and time.monotonic()<until:
            if read_remote(marker,100)==expected:return True
            time.sleep(.3)
        return read_remote(marker,100)==expected
    def snapshot(label):
        pic=adb("exec-out","screencap","-p",timeout=15,ok=False)
        b=pic.stdout
        if pic.returncode==0 and 24<len(b)<=10_000_000 and b[:8]==b"\x89PNG\r\n\x1a\n" and b[-8:-4]==b"IEND":
            try:save_png(label,b,target)
            except ValueError:pass
    r={"passed":False,"class":cls,"method":m,"case":mode,"appop_verified":op_ok}
    try:
        need(op_ok,"disposable appop requested mode must be observed")
        with tempfile.TemporaryFile() as raw:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+m,
                "-e","prism_fsi_expected",mode,"-e","prism_channel_expected","usable",RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            need(wait_stage("ready",30),"actual lab-independent Home background ready")
            shell("input","keyevent","KEYCODE_SLEEP")
            need(wait_stage("sleep-observed",20),"actual display off acknowledged")
            need(number.encode() not in emu("gsm","list"),"clean emulator modem")
            started=True;emu("gsm","call",number)
            seen=wait_stage("ingress-observed",60)
            if seen:snapshot("C08-incoming-observed.png")
            emu("gsm","cancel",number);cancelled=True
            rc=proc.wait(timeout=60);raw.seek(0);actual=status(raw.read(),rc,cls,m)
            r.update(actual)
            r.update({"actual_emulator_modem_ingress":True,"actual_marker_observed":seen,
                "remote_cancel":True,"physical_carrier_call":False,"passed":bool(actual["passed"] and seen and number.encode() not in emu("gsm","list"))})
            snapshot("C08-after-cancel.png")
    except Exception as ex:
        r["failure"]=type(ex).__name__
    finally:
        if started and not cancelled:adb("emu","gsm","cancel",number,ok=False,timeout=15)
        if proc is not None and proc.poll() is None:proc.kill();proc.wait(timeout=5)
        b=read_remote(proof_file,200_000)
        if b:
            data=json.loads(b)
            (target/"c08-proof.json").write_bytes(b)
            r["actual_proof_present"]=True
        else:
            r["actual_proof_present"]=False
        r["passed"]=bool(r.get("passed") and r["actual_proof_present"])
        shell("input","keyevent","KEYCODE_WAKEUP",ok=False)
        shell("wm","dismiss-keyguard",ok=False)
        shell("run-as",PKG,"rm","-f",marker,proof_file,ok=False)
    results.append(r)
    if not r["passed"]:failures.append("C08-"+mode)
    print("PRISM_C08",json.dumps(r,ensure_ascii=False),flush=True)
if api=="37.2" and os.environ.get("PRISM_C08_ALREADY_VERIFIED")!="1":
    original=shell("cmd","appops","get",PKG,"USE_FULL_SCREEN_INTENT",ok=False).stdout.decode("utf-8","replace")
    mo=re.search(r"USE_FULL_SCREEN_INTENT:\s*(allow|deny|ignore|default|foreground)",original)
    initial=mo.group(1) if mo else "default"
    try:
        locked_c08("allowed")
        locked_c08("denied")
    finally:
        shell("cmd","appops","set",PKG,"USE_FULL_SCREEN_INTENT",initial,ok=False)

proof={"schema":"darkline-prism-post-runtime-v1","source":SOURCE,"control":command("git","rev-parse","HEAD").stdout.decode().strip(),
       "version":version.get("versionName"),"version_code":version.get("versionCode"),"api":api,"debug_apk":ar,"test_apk":tr,
       "cases":matrix_results,"tests":results,"captures":screens,"failures":failures,"physical_verified":False,
       "carrier_calls_verified":False,"release_uploaded":False,"owner_signer_used":False,"apk_bytes_unchanged":ar==row(apk) and tr==row(test),
       "prior_verified_same_source":{"source":SOURCE,"run":52698026260,"artifact":18219451185,"sha256":"390f28962777efbf2edb57d3e5e37d1231d63da3c523e2dd5ea8b37152f657eb","scope":["C08-allowed","C08-denied","4 notification builder methods","2 foreground emulator modem methods"]} if os.environ.get("PRISM_C08_ALREADY_VERIFIED")=="1" else None}
(out/"proof.json").write_text(json.dumps(proof,ensure_ascii=False,indent=2)+"\n")
print("PRISM_POST_SUMMARY",json.dumps({"api":api,"cases":len(matrix_results),"methods":len(results),"failures":failures},ensure_ascii=False),flush=True)
need(not failures and proof["apk_bytes_unchanged"],"actual targeted post-change acceptance failed")
