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
if api!="37.2":raise RuntimeError("Only modern focused motion retry")
PFX="com.darkline.phone."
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
def collect_images(folder,target,names):
    found=[]
    for name in names:
        image=read_remote(folder+"/"+name,10_000_000,png=True)
        if image:
            try:save_png(name,image,target);found.append(name)
            except ValueError:pass
    return found
def capture_method(cls,method,label,folder,names):
    target=out/label;target.mkdir()
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
    r=instrument(cls,method,timeout=150)
    found=collect_images(folder,target,names)
    raw=read_remote(folder+"/proof.json",400_000)
    if raw:
        e=json.loads(raw);(target/"proof.json").write_bytes(raw);r["structured_proof"]=e
    else:e={}
    r.update({"case":label,"pngs":found})
    r["passed"]=bool(r.get("passed") and raw and set(names).issubset(found) and not e.get("failures",[]))
    results.append(r)
    if not r["passed"]:failures.append(label)
    print("PRISM_THEME_CAPTURE",json.dumps(r,ensure_ascii=False),flush=True)
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
def extended_optics(theme):
    label="extended-optical-"+theme
    cls=PFX+"telecom.PrismOpticalMediaAndroidTest";method="threePhotoMaterialsAndVideoInteraction"
    folder="cache/prism-media-extended";target=out/label;target.mkdir()
    force_stop();shell("run-as",PKG,"rm","-rf",folder,ok=False)
    record="/data/local/tmp/prism-extended-optic-record.mp4"
    shell("rm","-f",record,ok=False)
    proc=rec=None;started=video_done=interaction_ready=interaction_done=False
    r={"passed":False,"class":cls,"method":method}
    try:
        with tempfile.TemporaryFile() as raw:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+method,
              "-e","prism_media_theme",theme,"-e","prism_require_optics","true",RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            until=time.monotonic()+120
            while proc.poll() is None and time.monotonic()<until:
                if read_remote(folder+"/video.ready",100)==b"ready\n":
                    started=True;rec=subprocess.Popen(["adb","-s",serial,"shell","screenrecord","--time-limit","120",record],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL);break
                time.sleep(.1)
            if started:
                until=time.monotonic()+90
                while proc.poll() is None and time.monotonic()<until:
                    video_done=video_done or read_remote(folder+"/video.finished",100)==b"finished\n"
                    interaction_ready=interaction_ready or read_remote(folder+"/interaction.ready",100)==b"ready\n"
                    interaction_done=interaction_done or read_remote(folder+"/interaction.finished",100)==b"finished\n"
                    if interaction_done:break
                    time.sleep(.08)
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
            # Bounded synthetic recording only, no media source/audio tracks.
            p=adb("exec-out","cat",record,ok=False,timeout=60)
            if p.returncode==0 and 1000<len(p.stdout)<=80_000_000 and p.stdout[4:8]==b"ftyp":
                video=target/"actual-moving-media-and-press.mp4";video.write_bytes(p.stdout);r["video"]=row(video)
        shell("rm","-f",record,ok=False)
    raw=read_remote(folder+"/proof.json",400_000); e={}
    if raw:
        e=json.loads(raw);(target/"proof.json").write_bytes(raw);r["structured_proof"]=e
    files=[f"photo-{source}-{state}.png" for source in ("contrast","bright","dark") for state in ("off","auto")]
    files += [f"video-{state}-{i}.png" for state in ("off","auto") for i in range(8)]
    files += ["video-matched-auto.png","video-matched-off.png","interaction-before.png","interaction-pressed.png","interaction-after.png","interaction-native-held.png","interaction-cancelled.png"] + [f"interaction-step-{t}.png" for t in (32,80,144,208)]
    found=collect_images(folder,target,files)
    r.update({"case":label,"video_ready":started,"video_finished":video_done,"interaction_ready":interaction_ready,
      "interaction_finished":interaction_done,"pngs":found})
    photos=e.get("photos",[]);match=e.get("video_match",{});interaction=e.get("interaction",{})
    photos_ok=len(photos)==3 and all(a.get("outside_delta",1e9)<4 and a.get("panel_delta",0)>1 and a.get("decoded_ready_before")==a.get("decoded_ready_after") and all(v.get("passes") is True for v in a.get("off_text_contrast",[])+a.get("on_text_contrast",[])) for a in photos)
    r["passed"]=bool(r.get("passed") and e.get("complete") is True and e.get("policy_eligible") is True and e.get("synthetic_only") is True
        and e.get("audio_tracks")==0 and set(files).issubset(found) and started and video_done and interaction_ready and interaction_done and r.get("video") and photos_ok
        and match.get("unchanged_region_delta",1e9)<5.0 and interaction.get("synthetic_mute_applied") is True and interaction.get("press_pixel_delta",0)>.15
        and interaction.get("native_held_pixel_delta",0)>.15 and interaction.get("cancel_return_pixel_delta",1e9)<.15
        and interaction.get("pre_release_action_count")==0 and interaction.get("release_action_count")==1 and interaction.get("cancel_action_count")==0
        and any(v.get("pixel_delta",0)>.05 and v.get("pixel_delta",0)<interaction.get("press_pixel_delta",0)-.05 for v in interaction.get("frames",[]) if v.get("controlled_compose_ms") in (32,80,144,208)))
    results.append(r)
    if not r["passed"]:failures.append(label)
    print("PRISM_EXTENDED_OPTICAL",json.dumps(r,ensure_ascii=False),flush=True)
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
def motion_capture(mode,native=False,input_kind="pointer",expected=None,label=None):
    if expected is None:expected=(mode=="auto")
    folder="cache/prism-scene-motion"+("-native" if native else "")
    label=label or ("motion-native" if native else "motion-controlled-"+mode+"-"+input_kind)
    cls=PFX+("debug.PrismNativeTimerAndroidTest" if native else "telecom.PrismCallMotionAndroidTest")
    method="nativePrismElevenStateMotionWithConference" if native else "nativeActionsRevealEverySceneWithoutMovingControls"
    target=out/label;target.mkdir()
    force_stop();shell("run-as",PKG,"rm","-rf",folder,ok=False)
    record="/data/local/tmp/prism-motion-record.mp4"
    shell("rm","-f",record,ok=False)
    proc=rec=None;started=done=False
    r={"passed":False,"class":cls,"method":method}
    def marker(name):
        raw=read_remote(folder+"/"+name,400)
        if native:
            try:return json.loads(raw).get("synthetic_only") is True
            except Exception:return False
        return raw==(b"synthetic stepped compositor evidence\n" if name=="video.ready" else b"finished\n")
    try:
        with tempfile.TemporaryFile() as raw:
            proc=subprocess.Popen(["adb","-s",serial,"shell","am","instrument","-w","-r","-e","class",cls+"#"+method,
              "-e","prism_motion_mode",mode,"-e","prism_motion_expect_enabled",str(expected).lower(),"-e","prism_motion_input",input_kind,RUNNER],stdout=raw,stderr=subprocess.STDOUT)
            until=time.monotonic()+90
            while proc.poll() is None and time.monotonic()<until:
                if marker("video.ready"):
                    started=True;rec=subprocess.Popen(["adb","-s",serial,"shell","screenrecord","--time-limit","180",record],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL);break
                time.sleep(.1)
            if started:
                until=time.monotonic()+180
                while proc.poll() is None and time.monotonic()<until:
                    if marker("video.finished"):done=True;break
                    time.sleep(.1)
                done=done or marker("video.finished")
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
            p=adb("exec-out","cat",record,ok=False,timeout=60)
            if p.returncode==0 and 1000<len(p.stdout)<=100_000_000 and p.stdout[4:8]==b"ftyp":
                video=target/"actual-sequence.mp4";video.write_bytes(p.stdout);r["video"]=row(video)
        shell("rm","-f",record,ok=False)
    raw=read_remote(folder+"/proof.json",400_000);e={}
    if raw:
        e=json.loads(raw);(target/"proof.json").write_bytes(raw);r["structured_proof"]=e
    transitions=["incoming-active","hold","resume","audio-open","audio-close","dtmf-open","dtmf-close","second-incoming","second-active","merge-conference","conference-end"]
    suffixes=["before","0ms","70ms","150ms","300ms"] if native else ["before","32","80","144","224","settled"]
    files=[f"{x}-{y}.png" for x in transitions for y in suffixes]
    found=collect_images(folder,target,files)
    if native and e.get("synthetic_failure_screenshot") is True:found+=collect_images(folder,target,["synthetic-failure-current.png"])
    r.update({"case":label,"video_ready":started,"video_finished":done,"pngs":found})
    rows=e.get("transitions",[])
    r["passed"]=bool(r.get("passed") and e.get("passed") is True and e.get("synthetic_only") is True
      and set(files).issubset(found) and started and done and r.get("video")
      and len(rows)==11 and (native or all(v.get("passed") is True for v in rows))
      and ((native and e.get("virtual_compose_clock") is False and e.get("pinned_start_initially_visible") is True and e.get("pinned_start_no_form_scroll") is True and e.get("resume_actionable_nodes")==1 and e.get("resume_visible_title_nodes")==1 and e.get("resume_accessibility_action_accepted") is True and (e.get("resume_exact_label_text")=="Возобновить" or e.get("resume_exact_label_content_description")=="Возобновить") and e.get("resume_action_path") in ("exact_direct_action","exact_label_only_ancestor") and any(x.get("event")=="first_resumed" for x in e.get("events",[])) and e.get("schema")=="darkline-prism-native-motion-eleven-state-v1" and e.get("continuous_marker_interval_ms",0)>=64000 and e.get("confirmed_participants")==2 and e.get("ended_expected_min",1e9)<=e.get("ended_seconds",-1)<=e.get("ended_expected_max",-1) and e.get("second_anchor_lower_elapsed_ms",0)>e.get("first_anchor_upper_elapsed_ms",1e9) and all(len(v.get("frames",[]))==5 for v in rows) and set(v.get("name") for v in rows)==set(transitions)) or
           (not native and e.get("controlled_animation_clock") is True and e.get("motion_expected")==expected and e.get("input")==input_kind and all(v.get("new_state_present_at_32ms") is True for v in rows) and (label!="motion-system-reduced" or (e.get("system_animator_duration_scale")==0 and e.get("effective_system_motion_allowed") is False)))))
    results.append(r)
    if not r["passed"]:failures.append(label)
    print("PRISM_MOTION",json.dumps(r,ensure_ascii=False),flush=True)
    shell("run-as",PKG,"rm","-rf",folder,ok=False)
if api=="37.2":
    set_geometry(393,886,1.0,"ru-RU")
    setup=instrument(PFX+"ui.PrismP1FixtureSetupAndroidTest","freshVisualFixture");results.append(setup)
    if not setup["passed"]:failures.append("motion-fixture-setup")
    else:
        run_method(PFX+"debug.DebugLabAndroidTest","exactCodeOpensLabAndNeverCalls")
        run_method(PFX+"ui.PrismHomeEntryAndroidTest","externalPrefillAndSuffixCannotUnlockOrDialReservedCode")
        for m in ("ordinarySettingsDoNotExposeDebugInformation","searchCapabilityAndOpenUpdaterWithoutNetwork","singleHeaderAndDirectSingletonDestinations"):
            run_method(PFX+"ui.SettingsCenterAndroidTest",m)
        run_method(PFX+"diagnostics.DiagnosticsAndroidTest","productionActivityOpensAndProtectsPreview")
        motion_capture("auto",native=True)
    for width,height,font in ((393,886,1.0),(320,568,2.0),(393,886,2.0)):
        set_geometry(width,height,font,"ru-RU")
        capture_method(PFX+"debug.DebugLabAndroidTest","compactConfigurationKeepsStartReachable",
           f"pinned-start-{width}x{height}-{font}","cache/prism-pinned-start-proof",
           ["initial.png","contact-scroll.png","timer-scroll.png","restored.png"])
        last=results[-1];p=last.get("structured_proof",{});bounds=p.get("start_bounds_dp",[])
        ok=p.get("passed") is True and p.get("restored_start_enabled") is True and p.get("synthetic_only") is True and len(bounds)==4 and bounds==p.get("after_contact_dp")==p.get("after_timer_dp") and bounds[3]-bounds[1]>=48 and p.get("width_dp")==width and p.get("height_dp")==height and abs(p.get("font_scale",-1)-font)<.05
        if not ok:
            last["passed"]=False
            if last["case"] not in failures:failures.append(last["case"])
        print("PRISM_PINNED_CHECK",json.dumps({"case":last["case"],"passed":last["passed"],"proof":p}),flush=True)
proof={"schema":"darkline-prism-post-runtime-v1","source":SOURCE,"control":command("git","rev-parse","HEAD").stdout.decode().strip(),
       "version":version.get("versionName"),"version_code":version.get("versionCode"),"api":api,"debug_apk":ar,"test_apk":tr,
       "cases":matrix_results,"tests":results,"captures":screens,"failures":failures,"physical_verified":False,
       "carrier_calls_verified":False,"release_uploaded":False,"owner_signer_used":False,"apk_bytes_unchanged":ar==row(apk) and tr==row(test),
       "scope_note":"Hidden manual-only entry + negatives, public settings privacy/navigation, report consent, independent native full lifecycle, pinned Start three dimensions; no broad repeats"}
(out/"proof.json").write_text(json.dumps(proof,ensure_ascii=False,indent=2)+"\n")
print("PRISM_POST_SUMMARY",json.dumps({"api":api,"cases":len(matrix_results),"methods":len(results),"failures":failures},ensure_ascii=False),flush=True)
need(not failures and proof["apk_bytes_unchanged"],"actual targeted post-change acceptance failed")
