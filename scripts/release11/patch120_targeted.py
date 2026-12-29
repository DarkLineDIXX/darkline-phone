#!/usr/bin/env python3
"""Exact reviewed changed-feature instrumentation, disposable emulators only.

A pass proves only a selected method against debug/test APKs of this source.
It is not a physical incoming-call or signed runtime claim. No APK artifacts.
"""
import argparse, hashlib, json, os, pathlib as P, re, time
from patch112_targeted import PKG, RUNNER, command, need, sha, row, parse_one, failure_summary, TargetedAttempts, legal_evidence, png_dimensions

APIS=("29","34","37.2")
CASE_PREFIX={
 "CALL_NOTIFICATION_POLICY":"com.darkline.phone.telecom.",
 "CALL_SURFACE":"com.darkline.phone.telecom.",
 "CALL_VISUAL":"com.darkline.phone.telecom.",
 "DYNAMIC_THEME":"com.darkline.phone.telecom.",
 "LAB_BACKGROUND":"com.darkline.phone.debug.",
 "LAB_ISOLATION":"com.darkline.phone.debug.",
 "LEGAL_NOTICE":"com.darkline.phone.ui.",
 "LEGAL_LARGE_FONT":"com.darkline.phone.ui.",
 "DIAGNOSTICS":"com.darkline.phone.diagnostics.",
 "DATA_SCREENING":"com.darkline.phone.screening.",
 "DATA_DIRECTORY":"com.darkline.phone.ui.",
 "SETTINGS":"com.darkline.phone.ui.",
 "VIDEO":"com.darkline.phone.media.",
 "AUDIO_REFERENCE":"com.darkline.phone.media.",
 "CARD":"com.darkline.phone.businesscard.",
 "PROVIDER":"com.darkline.phone.integrations.",
}
CORE={"CALL_NOTIFICATION_POLICY","CALL_SURFACE","LAB_BACKGROUND","LAB_ISOLATION"}
REQUIRED={
 "29":CORE|{"LEGAL_NOTICE","DIAGNOSTICS","DATA_SCREENING","DATA_DIRECTORY","SETTINGS"},
 "34":{"CALL_NOTIFICATION_POLICY","CALL_SURFACE","LAB_BACKGROUND","DYNAMIC_THEME"},
 "37.2":CORE|{"CALL_VISUAL","DYNAMIC_THEME","LEGAL_NOTICE","LEGAL_LARGE_FONT","DIAGNOSTICS","DATA_SCREENING","DATA_DIRECTORY","SETTINGS","VIDEO","AUDIO_REFERENCE","CARD","PROVIDER"}}
# Independent minimum method cardinalities: reviewers cannot collapse all gates
# into a single superficial test labelled with several cases.
PRISM_VISUAL={"incoming-393.png","incoming-320-enlarged.png","active-393.png","locked-amoled-393.png"}
MINIMUM={"CALL_NOTIFICATION_POLICY":3,"CALL_SURFACE":3,"LAB_BACKGROUND":2,"LAB_ISOLATION":1,"DIAGNOSTICS":2,"VIDEO":2}
def candidate_failure_summary(raw):
    """Fixed class/method/line metadata from synthetic emulator only, no messages/data."""
    summary=failure_summary(raw)
    body=raw.decode("utf-8","replace").replace("\r","")
    frames=[]
    # Compose/Android accessibility and ZXing may throw before app frame lines.
    # Only fixed package prefixes and JVM-shaped symbols; never raw exception text.
    pattern=r"(?m)^\s*at\s+((?:android\.(?:view|os|graphics|widget|accessibilityservice)\.|androidx\.(?:compose|test)\.|com\.google\.zxing\.|java\.(?:lang|util)\.|kotlin\.|com\.darkline\.phone\.)[A-Za-z0-9_.$-]{1,180})\(([A-Za-z0-9_]{1,96}\.(?:kt|java):[0-9]{1,6})\)"
    for hit in re.finditer(pattern,body):
        value=hit.group(1)+"("+hit.group(2)+")"
        if value not in frames:frames.append(value)
    summary["bounded_framework_frames"]=frames[:16]
    return summary

def validate_matrix(matrix):
    need(type(matrix) is dict and set(matrix)==set(APIS),"exact review API matrix")
    for api,tests in matrix.items():
        need(type(tests) is list and 1<=len(tests)<=40,"bounded reviewed tests")
        seen=set();counts={}
        for t in tests:
            need(type(t) is dict and set(t)=={"case","class","method","variant"},"exact runtime test fields")
            c,cls,method,v=t["case"],t["class"],t["method"],t["variant"]
            need(c in CASE_PREFIX and type(cls) is str and cls.startswith(CASE_PREFIX[c]) and re.fullmatch(r"com\.darkline\.phone(?:\.[A-Za-z_][A-Za-z0-9_]*){2,8}",cls),"reviewed app-owned test class")
            need(type(method) is str and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{1,127}",method),"reviewed test method")
            need(type(v) is str and v in {"default","legal-day","legal-compact","legal-large-font","prism-visual"},"reviewed fixture variant")
            if c=="CALL_VISUAL" or v=="prism-visual":
                need(api=="37.2" and c=="CALL_VISUAL" and v=="prism-visual" and cls=="com.darkline.phone.telecom.PrismCallUiAndroidTest" and method=="syntheticRendererVisualEvidence","exact synthetic visual fixture")
            elif v!="default":
                expected="legalLargeFontAcceptance" if v=="legal-large-font" else "legalSurfaceAcceptance"
                need(cls=="com.darkline.phone.ui.DialerSurfaceAcceptanceTest" and method==expected and c==("LEGAL_LARGE_FONT" if v=="legal-large-font" else "LEGAL_NOTICE"),"only existing exact legal fixture uses variant")
                need(v!="legal-compact" or api=="37.2","compact fixture selected only on API37.2")
            elif cls=="com.darkline.phone.ui.DialerSurfaceAcceptanceTest" and method in ("legalSurfaceAcceptance","legalLargeFontAcceptance"):
                raise ValueError("existing legal test requires reviewed fixture variant")
            key=(cls,method,v);need(key not in seen,"no repeated mandatory runtime method");seen.add(key)
            counts[c]=counts.get(c,0)+1
        need(REQUIRED[api]<=set(counts),"missing mandatory case coverage "+api)
        for case,n in MINIMUM.items():
            if case in REQUIRED[api]:
                # Mid API only exercises the narrower platform-specific smoke.
                want=1 if api=="34" else n
                need(counts.get(case,0)>=want,"missing mandatory runtime methods "+api+" "+case)
    return matrix

def validate_runtime(req,r,api):
    matrix=validate_matrix(req["runtime_matrix"]);want=matrix[api]
    need(r["schema"]=="darkline-candidate120-targeted-runtime-v1" and r["source_commit"]==req["source_commit"] and r["api"]==api,"actual reviewed runtime identity")
    got=r["actual_test_results"];need(type(got) is list and len(got)==len(want),"exact actual runtime count")
    for x,t in zip(got,want):
        need(all(x.get(k)==t[k] for k in t) and x.get("actual_passed") is True and re.fullmatch(r"[a-f0-9]{64}",x.get("instrumentation_sha256","")) is not None,"actual reviewed runtime method")
        if t["variant"].startswith("legal-"):
            need(re.fullmatch(r"[a-f0-9]{64}",x.get("legal_evidence_sha256","")) is not None,"actual legal UI fixture evidence")
            if t["variant"]!="legal-large-font":
                need(re.fullmatch(r"[a-f0-9]{64}",x.get("settings_screenshot_sha256","")) is not None,"actual legal settings visual proof")
        if t["variant"]=="prism-visual":
            imgs=x.get("prism_synthetic_pngs",{})
            need(set(imgs)==PRISM_VISUAL,"exact synthetic visual evidence members")
            for image in imgs.values():
                need(set(image)=={"size","sha256","width","height"} and type(image["size"]) is int and 24<image["size"]<=10_000_000 and
                     re.fullmatch(r"[a-f0-9]{64}",image["sha256"]) and all(type(image[k]) is int and 0<image[k]<=4096 for k in ("width","height")),"actual bounded synthetic PNG")
    if api=="37.2":
        proof=r.get("actual_backup_process_restart",{})
        need(set(proof)=={"seed_sha256","recover_sha256","restart_evidence_sha256","actual_restart_verified"} and proof["actual_restart_verified"] is True and all(re.fullmatch(r"[a-f0-9]{64}",proof[k]) for k in ("seed_sha256","recover_sha256","restart_evidence_sha256")),"actual backup durable process restart proof")
    else:need("actual_backup_process_restart" not in r,"exact backup restart API scope")
    for k in ("debug_apk","test_apk"):
        z=r[k];need(set(z)=={"size","sha256"} and type(z["size"]) is int and z["size"]>0 and re.fullmatch(r"[a-f0-9]{64}",z["sha256"]),"exact fixture bytes")
    need(r["all_reviewed_runtime_methods_passed"] is True and r["fixture_is_disposable_x86_64"] is True,"actual synthetic case gate")
    for k in ("diagnostic_report_sent_in_probe","physical_device_verified","real_carrier_calls_verified","full_previous_release_regression_repeated","public_release_approved"):
        need(r[k] is False,"runtime cannot assert "+k)

def run(api,request,out):
    req=json.loads(request.read_text());matrix=validate_matrix(req["runtime_matrix"]);source=req["source_commit"]
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")=="DarkLineDIXX/darkline-phone","reviewed CI only")
    need(re.fullmatch(r"[a-f0-9]{40}",source) and command("git","rev-parse","HEAD").stdout.decode().strip()==source,"exact source")
    need(not out.exists(),"fresh evidence")
    devs=[l.split()[0] for l in command("adb","devices").stdout.decode().splitlines() if len(l.split())==2 and l.split()[1]=="device"]
    need(len(devs)==1 and re.fullmatch(r"emulator-\d+",devs[0]),"one disposable AVD")
    def adb(*a,timeout=180,ok=True):return command("adb","-s",devs[0],*a,timeout=timeout,ok=ok)
    def shell(*a,timeout=180,ok=True):return adb("shell",*a,timeout=timeout,ok=ok)
    def prop(n):return shell("getprop",n).stdout.decode().strip()
    need((prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1") and prop("ro.hardware") in ("ranchu","goldfish") and prop("ro.product.cpu.abi")=="x86_64","disposable x86_64 emulator")
    major=prop("ro.build.version.sdk");full=prop("ro.build.version.sdk_full");minor=prop("ro.build.version.sdk_minor")
    need(api in ("29","34") and major==api or api=="37.2" and major=="37" and (full=="37.2" or not full and minor=="2"),"exact API")
    apk=P.Path("app/build/outputs/apk/debug/app-debug.apk");test=P.Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
    ar,tr=row(apk),row(test)
    need(not shell("pm","path",PKG,ok=False).stdout.strip(),"fresh emulator app not installed")
    for args in ((str(apk),),("-t",str(test))):
        need(b"Success" in adb("install",*args,timeout=240).stdout.splitlines(),"fixture APK installed")
    need(("instrumentation:"+RUNNER+" (target="+PKG+")") in shell("pm","list","instrumentation").stdout.decode().splitlines(),"exact instrumentation runner")
    role_help=shell("cmd","role","help",ok=False).stdout.decode("utf-8","replace")
    def held(role):
        if "get-role-holders" in role_help:
            r=shell("cmd","role","get-role-holders","--user","0",role,ok=False)
            return r.returncode==0 and PKG in {x.strip() for x in re.split(r"[;\r\n]",r.stdout.decode("utf-8","replace"))}
        r=shell("dumpsys","role",ok=False)
        if r.returncode!=0:return False
        user=right=found=False;own=False
        for line in r.stdout.decode("utf-8","replace").splitlines():
            line=line.strip()
            if re.match(r"^user_id\s*[:=]",line):
                user=re.sub(r"^user_id\s*[:=]\s*","",line)=="0";right=False
            elif re.match(r"^name\s*[:=]",line):
                right=user and re.sub(r"^name\s*[:=]\s*","",line)==role
                found |= right
            elif re.match(r"^holders\s*[:=]",line) and right:
                own |= re.sub(r"^holders\s*[:=]\s*","",line)==PKG
        return found and own
    roles=("android.app.role.DIALER","android.app.role.CALL_SCREENING")
    for role in roles:
        for attempt in range(1,4):
            if held(role):break
            try:shell("cmd","role","add-role-holder","--user","0",role,PKG,timeout=18,ok=False)
            except Exception:pass
            for _ in range(8):
                if held(role):break
                time.sleep(1)
        need(held(role),"actual initial synthetic role assignment failed: "+role)
    for permission in ("android.permission.READ_CONTACTS","android.permission.READ_CALL_LOG","android.permission.READ_PHONE_STATE"):
        shell("pm","grant",PKG,permission)
    if api!="29":
        shell("pm","grant",PKG,"android.permission.POST_NOTIFICATIONS")
    attempts=TargetedAttempts()
    orig_font=shell("settings","get","system","font_scale").stdout.decode().strip()
    orig_size=re.findall(r"Override size:\s*(\d+x\d+)",shell("wm","size").stdout.decode())
    orig_density=re.findall(r"Override density:\s*(\d+)",shell("wm","density").stdout.decode())
    def restore():
        shell("wm","size",orig_size[-1] if orig_size else "reset")
        shell("wm","density",orig_density[-1] if orig_density else "reset")
        if orig_font in ("","null"):shell("settings","delete","system","font_scale")
        else:shell("settings","put","system","font_scale",orig_font)
    def reentry():
        shell("am","force-stop",PKG)
        need(prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1","still disposable")
        need(shell("pm","path",PKG).stdout.strip().startswith(b"package:") and all(held(role) for role in roles),"actual fixture installed and roles retained")
        return True
    def read_evidence(remote,name,limit):
        need(name in {"evidence.txt","legal.png"},"exact synthetic evidence name")
        r=adb("exec-out","run-as",PKG,"cat",remote+"/"+name,ok=False)
        need(r.returncode==0 and 0<len(r.stdout)<=limit,"actual legal evidence")
        return r.stdout
    def instrument(t):
        cls,method,v=t["class"],t["method"],t["variant"]
        extras=[];remote=None;token=str(time.time_ns())
        try:
            if v=="legal-compact":
                shell("wm","size","720x1280");shell("wm","density","320")
            if v in ("legal-day","legal-compact"):
                variant="day" if v=="legal-day" else "compact"
                extras=["-e","darkline_legal_variant",variant,"-e","darkline_ui_token",token]
                remote=f"cache/darkline-legal-{variant}-{token}"
            if v=="legal-large-font":
                shell("settings","put","system","font_scale","1.30");time.sleep(2)
                extras=["-e","darkline_legal_font_scale","1","-e","darkline_ui_token",token]
                remote=f"cache/darkline-ui-legal-font-{token}"
            if v=="prism-visual":
                extras=["-e","darkline_prism_visual","1"]
                shell("run-as",PKG,"rm","-rf","cache/prism-ux-evidence",ok=False)
            shell("am","force-stop",PKG)
            r=shell("am","instrument","-w","-r","-e","class",cls+"#"+method,*extras,RUNNER,timeout=240,ok=False)
            try:
                need(r.returncode==0,"instrumentation shell failed")
                result=parse_one(r.stdout,cls,method)
            except ValueError:
                print("SANITIZED_TARGET_FAILURE",cls+"#"+method,json.dumps(candidate_failure_summary(r.stdout),sort_keys=True),flush=True)
                raise
            result.update(t)
            if remote:
                result["legal_evidence_sha256"]=legal_evidence(read_evidence(remote,"evidence.txt",100_000),v=="legal-large-font")
                if v!="legal-large-font":
                    png=read_evidence(remote,"legal.png",10_000_000)
                    png_dimensions(png);result["settings_screenshot_sha256"]=sha(png)
                shell("run-as",PKG,"rm","-r",remote)
            if v=="prism-visual":
                directory=out.parent/"synthetic-prism";directory.mkdir(exist_ok=False)
                images={}
                for name in sorted(PRISM_VISUAL):
                    img=adb("exec-out","run-as",PKG,"cat","cache/prism-ux-evidence/"+name,ok=False)
                    need(img.returncode==0 and 24<len(img.stdout)<=10_000_000,"actual synthetic renderer PNG missing")
                    width,height=png_dimensions(img.stdout)
                    path=directory/name
                    with path.open("xb") as f:f.write(img.stdout)
                    images[name]={**row(path),"width":width,"height":height}
                result["prism_synthetic_pngs"]=images
                shell("run-as",PKG,"rm","-rf","cache/prism-ux-evidence")
            return result
        finally:
            if v!="default":restore()
    for t in matrix[api]:
        attempts.run(t["class"]+"#"+t["method"],lambda t=t:instrument(t),reentry)
    attempts.finish(len(matrix[api]))
    need(row(apk)==ar and row(test)==tr,"exact debug fixture bytes unchanged")
    proof={"schema":"darkline-candidate120-targeted-runtime-v1","source_commit":source,"api":api,"debug_apk":ar,"test_apk":tr,
        "actual_test_results":attempts.tests,"all_reviewed_runtime_methods_passed":True,"fixture_is_disposable_x86_64":True,
        "diagnostic_report_sent_in_probe":False,"physical_device_verified":False,"real_carrier_calls_verified":False,
        "full_previous_release_regression_repeated":False,"public_release_approved":False}
    if api=="37.2":
        # The existing separately reviewed two-process acceptance exercises the
        # durable restore journal across actual adb force-stop; no app reset.
        import subprocess
        env=dict(os.environ,DARKLINE_SYNTHETIC_BACKUP_RESTART="1",ANDROID_SERIAL=devs[0])
        result=subprocess.run(["bash","scripts/backup-test/run.sh"],env=env,capture_output=True,timeout=600)
        if result.returncode!=0:
            print("SANITIZED_BACKUP_RESTART_FAILURE",json.dumps(candidate_failure_summary(result.stdout),sort_keys=True),flush=True)
        need(result.returncode==0,"actual backup process restart failed")
        folder=P.Path("app/build/backup-test")
        marker=(folder/"restart-evidence.txt").read_text()
        need(marker.splitlines()==["Verified durable journal and synthetic marker before force-stop.",
            "Executed adb force-stop; second stage asserts different PID and production Application recovery.",
            "Verified journal and marker removed by successful restart recovery."],"exact actual durable process restart evidence")
        proof["actual_backup_process_restart"]={"seed_sha256":row(folder/"seed.txt")["sha256"],
            "recover_sha256":row(folder/"recover.txt")["sha256"],
            "restart_evidence_sha256":row(folder/"restart-evidence.txt")["sha256"],"actual_restart_verified":True}
        need(row(apk)==ar and row(test)==tr,"exact fixture bytes after process restart")
    validate_runtime(req,proof,api)
    out.parent.mkdir(parents=True,exist_ok=True);out.write_text(json.dumps(proof,sort_keys=True,indent=2)+"\n")
    print("Actual reviewed candidate methods verified:",api,len(attempts.tests),flush=True)
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--api",choices=APIS,required=True);p.add_argument("--request",type=P.Path,required=True);p.add_argument("--output",type=P.Path,required=True)
    a=p.parse_args();run(a.api,a.request,a.output)
