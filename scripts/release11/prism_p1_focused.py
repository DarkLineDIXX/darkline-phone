#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""After-only P1 verification on disposable emulator: actual UI, exact comparable fixtures, strict assertions."""

import json, os, pathlib as P, re, subprocess, time
from patch112_targeted import PKG,RUNNER,command,need,parse_one,row,png_dimensions
from patch120_targeted import candidate_failure_summary

SOURCE=os.environ["PRISM_SOURCE_SHA"]
api=os.environ.get("PRISM_P1_API","37.2")
need(api in ("37.2","29"),"reviewed P1 API only")
need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")=="DarkLineDIXX/darkline-phone","CI only")
command("git","merge-base","--is-ancestor",SOURCE,"HEAD")
need(not command("git","diff","--name-only",SOURCE,"HEAD","--","app/src/main","app/build.gradle.kts").stdout.strip(),"exact integrated production source")
out=P.Path("prism-p1-focused")/api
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
for p in ("READ_CONTACTS","WRITE_CONTACTS","READ_CALL_LOG","WRITE_CALL_LOG","READ_PHONE_STATE"):
    shell("pm","grant",PKG,"android.permission."+p)
if api!="29":shell("pm","grant",PKG,"android.permission.POST_NOTIFICATIONS")
results=[]
matrix_results=[]
screens={}
failures=[]
def force_stop():shell("am","force-stop",PKG)
def set_geometry(w,h,f,locale):
    force_stop()
    rotation="1" if w>h else "0"
    shell("wm","user-rotation","free",ok=False)
    shell("settings","put","system","accelerometer_rotation","0")
    shell("settings","put","system","user_rotation",rotation)
    shell("wm","user-rotation","lock",rotation,ok=False)
    # API29's 320x640 physical display clamps oversized requests. Use
    # 1x / 160dpi there, and preserve actual verified dp/px instead of
    # assuming a modern 2x override succeeded.
    dpi=160 if api=="29" else 320
    px=dpi//160
    expected=sorted((px*w,px*h))
    sizes=[];density_ok=False
    for _ in range(4):
        shell("wm","density",str(dpi))
        shell("wm","size",f"{px*min(w,h)}x{px*max(w,h)}")
        time.sleep(2)
        size=shell("wm","size").stdout.decode()
        density=shell("wm","density").stdout.decode()
        sizes=re.findall(r"Override size:\s*(\d+)x(\d+)",size)
        if not sizes:sizes=re.findall(r"Physical size:\s*(\d+)x(\d+)",size)
        density_ok=(f"Override density: {dpi}" in density or ("Override density:" not in density and f"Physical density: {dpi}" in density))
        if sizes and sorted(map(int,sizes[-1]))==expected and density_ok:break
    need(bool(sizes) and sorted(map(int,sizes[-1]))==expected and density_ok,"wm requested override not confirmed")
    # Resolution changes can override or preserve the old orientation on large
    # devices. Reapply the actual intended orientation after the size update.
    shell("settings","put","system","user_rotation",rotation)
    shell("wm","user-rotation","lock",rotation,ok=False)
    shell("settings","put","system","font_scale",str(f))
    if api!="29":
        shell("cmd","locale","set-app-locales",PKG,"--user","0","--locales",locale)
    time.sleep(4)
    force_stop()
    time.sleep(1)
    matrix_results.append({"requested_dp":[w,h],"actual_px":list(map(int,sizes[-1])),"density":dpi,"font_scale":f,"locale":locale})

def geometry(label,w,h,f,locale):
    try:
        set_geometry(w,h,f,locale)
        return True
    except (ValueError,subprocess.TimeoutExpired):
        failures.append(label+":wm_geometry_unconfirmed")
        print("P1_AUDIT_GEOMETRY_FAILED",label,flush=True)
        return False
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

PFX="com.darkline.phone."
def run_setup(theme="dark",palette="prism",glass="auto"):
    r=instrument(PFX+"ui.PrismP1FixtureSetupAndroidTest","freshVisualFixture",
        ("-e","prism_fixture_theme",theme,"-e","prism_fixture_palette",palette,"-e","prism_fixture_glass",glass))
    results.append(r)
    if not r["passed"]:failures.append("clean_fixture_setup")
    return r["passed"]

def run_fixture(label,cls,method,extra=(),files=(),optional=(),timeout=150,theme="dark",palette="prism",glass="auto",expected=None):
    if not run_setup(theme,palette,glass):
        failures.append(label+":fixture_not_clean")
        print("P1_AFTER_FIXTURE_BLOCKED",label,flush=True);return
    target=out/label;target.mkdir()
    for remote,name,kind in files:
        shell("run-as",PKG,"rm","-f",remote,ok=False)
    r=instrument(PFX+cls,method,extra,timeout=timeout)
    found=[];missing=[]
    for remote,name,kind in files:
        data=read_remote(remote,10_000_000 if kind=="png" else 200_000,png=kind=="png")
        if data:
            if kind=="png":
                try:save_png(name,data,target);found.append(name)
                except ValueError:missing.append(name)
            else:
                try:
                    if kind=="json":json.loads(data)
                    (target/name).write_bytes(data);found.append(name)
                except (ValueError,UnicodeError):missing.append(name)
        else:missing.append(name)
    required_missing=[n for n in missing if n not in optional]
    state_errors=[]
    if cls=="ui.PrismHomeReferenceAndroidTest" and "reference-U01-U02-U04-observations.txt" in found:
        note=(target/"reference-U01-U02-U04-observations.txt").read_text()
        expected_mode=f";theme={theme};palette={palette};glass={glass}"
        if expected_mode not in note:state_errors.append("actual_theme_palette_or_glass_mismatch")
        states=("journal_loaded","history_last","history_pad_return","contacts_last","contacts_return")
        state_errors += ["actual_state_not_reached:"+n for n in states if f"state.{n}=reached" not in note]
        if "fully_above_dock=true" not in note:state_errors.append("full_final_row_not_proven_above_dock")
        j1=re.search(r"history_last_before_pad_root=(.+)",note);j2=re.search(r"history_last_return_root=(.+)",note)
        if not j1 or not j2 or j1.group(1)!=j2.group(1):state_errors.append("actual_journal_scroll_bounds_not_preserved")
        a=re.search(r"contacts_last_before_root=(.+)",note);b=re.search(r"contacts_last_return_root=(.+)",note)
        if not a or not b or a.group(1)!=b.group(1):state_errors.append("actual_contact_scroll_bounds_not_preserved")

        for prefix in ("journal","contacts"):
            vals=[re.search(prefix+"_metrics_"+phase+r"=(.+)",note) for phase in ("before","during","after")]
            if any(v is None for v in vals) or len({v.group(1) for v in vals if v})!=1:
                state_errors.append("actual_browse_metrics_not_preserved:"+prefix)
            expected_face=extra[extra.index("prism_expected_sheet_material")+1]
            if prefix+"_sheet_material="+expected_face not in note:state_errors.append("actual_sheet_material_mismatch:"+prefix)
        keys=re.search(r"actual_key_count=(\d+);min_width_dp=([\d.]+);min_height_dp=([\d.]+)",note)
        if not keys or int(keys.group(1))!=12 or min(float(keys.group(2)),float(keys.group(3)))<48:
            state_errors.append("actual_key_geometry_missing")
        if expected:
            w,h,f=expected
            m=re.search(r"viewport_dp=(\d+)x(\d+);fontScale=([\d.]+)",note)
            metrics=re.search(r"window_px=(\d+)x(\d+);window_dp=(\d+)x(\d+);density=([\d.]+);system_bars_dp=(\d+),(\d+),(\d+),(\d+)",note)
            if not m or not metrics:
                state_errors.append("actual_window_configuration_or_insets_missing")
            else:
                pw,ph,ww,wh=map(int,metrics.groups()[:4]);density=float(metrics.group(5))
                left,top,right,bottom=map(int,metrics.groups()[5:])
                cfgw,cfgh=int(m.group(1)),int(m.group(2))
                actual_png=png_dimensions((target/"reference-U01-history.png").read_bytes()) if "reference-U01-history.png" in found else (0,0)
                # Window dp and physical frame must exactly match requested dimensions.
                # API29 Configuration excludes visible bars (e.g. 24dp top); record
                # and validate its difference against measured bar sums, not tolerance.
                if (ww,wh)!=(w,h) or (pw,ph)!=(round(w*density),round(h*density)) or actual_png!=(pw,ph) or abs(float(m.group(3))-f)>.01:
                    state_errors.append("actual_window_or_font_mismatch")
                if ww-cfgw not in {0,left,right,left+right} or wh-cfgh not in {0,top,bottom,top+bottom}:
                    state_errors.append("actual_configuration_insets_mismatch")
    if cls=="ui.PrismAdaptiveViewportAndroidTest" and "V01-adaptive-geometry.txt" in found and expected:
        note=(target/"V01-adaptive-geometry.txt").read_text()
        w,h,f=expected
        m=re.search(r"viewport_dp=(\d+)x(\d+);fontScale=([\d.]+)",note)
        if not m or int(m.group(1))!=w or int(m.group(2))!=h or abs(float(m.group(3))-f)>.01:
            state_errors.append("actual_viewport_or_font_mismatch")
    if cls=="contactdetail.ContactEditorThemeAndroidTest" and "proof.json" in found:
        try:
            nproof=json.loads((target/"proof.json").read_text())
            themes=nproof.get("themes",[])
            if (nproof.get("sampled_actual_pixels") is not True or nproof.get("minimum_text_contrast")!=4.5
                or nproof.get("failures") or {t.get("theme") for t in themes}!={"light","dark","amoled"}
                or any(len(t.get("elements",[]))!=6 or any(not e.get("passes") for e in t["elements"]) for t in themes)):
                state_errors.append("actual_editor_contrast_not_proven_6x3")
        except (ValueError,KeyError,TypeError):state_errors.append("invalid_editor_contrast_proof")

    if cls=="ui.PrismAdaptiveViewportAndroidTest" and "V01-adaptive-geometry.txt" in found:
        vals=[re.search("browse_metrics_"+phase+r"=(.+)",note) for phase in ("before","during","after")]
        if any(v is None for v in vals) or len({v.group(1) for v in vals if v})!=1 or "full_sheet_opaque=true" not in note:
            state_errors.append("actual_adaptive_browse_or_sheet_not_preserved")
    if cls=="ui.PrismDockMaterialAndroidTest":
        try:
            if method in ("nativeWakeAfterActualLockRestoresOnlyWhenAllowed","nativeArchiveGateNeverSamples"):
                p=json.loads((target/"proof.json").read_text())
                if p.get("synthetic_only") is not True or p.get("passed") is not True or any(p.get(key) is not False for key in ("archive_captured","background_captured","locked_captured")):
                    state_errors.append("actual_safe_fixture_incomplete")
                if method=="nativeArchiveGateNeverSamples":
                    if p.get("archive_full_sheet_opaque_no_local_recording") is not True or p.get("archive_records_before",0)<=0 or p.get("archive_draws_before",0)<=0 or p.get("archive_records_before")!=p.get("archive_records_after") or p.get("archive_draws_before")!=p.get("archive_draws_after"):
                        state_errors.append("actual_archive_no_sampling_not_proven")
                else:
                    asleep=p.get("sleep_last",{});awake=p.get("wake_permit_last",{})
                    if asleep.get("allowed") is not False or asleep.get("interactive") is not False or asleep.get("locked") is not True or p.get("resumed_optical") is not True or awake.get("allowed") is not True or awake.get("interactive") is not True or awake.get("resumed") is not True or awake.get("locked") is not False:
                        state_errors.append("actual_wake_after_lock_not_proven")
            elif method=="nativePausedLockedAndArchiveGateNeverSamples":
                p=json.loads((target/"proof.json").read_text())
                if not all(p.get(k) is True for k in ("synthetic_only","background_opaque_no_local_recording","screen_off_no_local_recording","resumed_optical","archive_full_sheet_opaque_no_local_recording","passed")) or any(p.get(k) is not False for k in ("archive_captured","background_captured","locked_captured")) or p.get("foreground_records",0)<=0 or p.get("foreground_draws",0)<=0:
                    state_errors.append("actual_background_archive_gate_not_proven")
                for phase in ("paused","screen_off"):
                    o=p.get(phase,{})
                    if o.get("allowed") is not False or o.get("records_before") is None or o.get("records_before")!=o.get("records_after") or o.get("draws_before") is None or o.get("draws_before")!=o.get("draws_after"):
                        state_errors.append("actual_local_record_draw_not_idle:"+phase)
                if p.get("screen_off",{}).get("interactive") is not False or p.get("paused",{}).get("resumed") is not False or p.get("archive_records_before") is None or p.get("archive_records_before")!=p.get("archive_records_after") or p.get("archive_draws_before") is None or p.get("archive_draws_before")!=p.get("archive_draws_after"):
                    state_errors.append("actual_power_lifecycle_archive_state_not_proven")
            elif method=="nativePartialKeypadRefractsSafeBrowseAndOpaqueControlsStayFixed":
                p=json.loads((target/"proof.json").read_text())
                if not all(p.get(k) is True for k in ("synthetic_only","background_opaque_no_local_recording","archive_full_sheet_opaque_no_local_recording")) or p.get("archive_captured") is not False or p.get("background_captured") is not False:
                    state_errors.append("unsafe_or_missing_local_source_proof")
                ts=p.get("themes",[])
                dark=next((t for t in ts if t.get("theme")=="dark"),{})
                refresh=dark.get("metrics_auto_b",{})
                if refresh.get("provider_revision_after",0)<=refresh.get("provider_revision_before",0) or refresh.get("after_provider_refresh")!=refresh.get("before") or not refresh.get("before"):state_errors.append("actual_same_value_provider_refresh_not_proven")
                if p.get("return_failures")!=[] or any(any(t.get(f"metrics_{g}_{v}",{}).get("before")!=t.get(f"metrics_{g}_{v}",{}).get("after") or t.get(f"metrics_{g}_{v}",{}).get("before")!=t.get(f"metrics_{g}_{v}",{}).get("during") or not t.get(f"metrics_{g}_{v}",{}).get("before") for g in ("auto","off") for v in ("a","b")) for t in ts):
                    state_errors.append("arbitrary_browse_return_not_exact")
                if {t.get("theme") for t in ts}!={"light","dark","amoled"} or any(t.get("same_geometry") is not True or t.get("auto_changed_pixels",0)<20 or t.get("off_difference_mean",1)>.20 or t.get("auto_difference_mean",0)<=t.get("off_difference_mean",1)+.12 or any(t.get(f"{g}_{v}_title_ink_4_5",0)<64 for g in ("auto","off") for v in ("a","b")) for t in ts):
                    state_errors.append("actual_sheet_optics_or_contrast_not_proven")
            elif method=="nativeDockSamplesOnlyLocalBrowseLayerAndOpaqueOffIsStable":
                p=json.loads((target/"proof.json").read_text())
                if (p.get("synthetic_only") is not True or p.get("same_geometry") is not True or p.get("archive_opaque_no_optical_recording") is not True or p.get("archive_captured") is not False or p.get("auto_changed_pixels",0)<20 or p.get("off_difference_mean",1)>.20 or p.get("auto_difference_mean",0)<=p.get("off_difference_mean",1)+.12):
                    state_errors.append("actual_local_dock_or_opaque_archive_not_proven")
            else:
                p=json.loads((target/"api29-proof.json").read_text())
                if (p.get("platform_api")!=29 or p.get("opaque_auto") is not True or p.get("opaque_off") is not True or p.get("same_geometry") is not True or p.get("local_optical_backing") is not False or p.get("sheet_opaque") is not True):
                    state_errors.append("actual_api29_opaque_fallback_not_proven")
        except (ValueError,KeyError,TypeError,FileNotFoundError):state_errors.append("invalid_material_proof")

    if cls=="ui.PrismHomeReferenceAndroidTest" and method=="middleActiveFilterRetainsExactViewport":
        try:
            p=json.loads((target/"middle-active-filter-proof.json").read_text())
            q=p.get("states",[])
            if p.get("synthetic_only") is not True or p.get("real_calls") is not False or {x.get("surface") for x in q}!={"journal","contacts"}:
                state_errors.append("middle_synthetic_fixture_incomplete")
            for x in q:
                parts=[int(v) for v in x.get("before","").split(",")]
                if (len(parts)!=5 or parts[0]<5 or parts[0]>=parts[2]-6 or parts[1]<=0 or not 42<=parts[2]<=55 or
                    x.get("active_filter")!=("missed" if x.get("surface")=="journal" else "favorites+local_account") or
                    x.get("passed") is not True or x.get("before")!=x.get("during") or x.get("before")!=x.get("after") or
                    not x.get("row_before") or x.get("row_before")!=x.get("row_after") or
                    not re.fullmatch(r"Prism Middle [0-9]{2}",x.get("fixture_row",""))):
                    state_errors.append("middle_filtered_viewport_or_row_not_exact:"+str(x.get("surface")))
        except (ValueError,TypeError,KeyError,FileNotFoundError):state_errors.append("invalid_middle_filter_proof")
    r.update({"fixture":label,"captured":found,"missing_or_not_reached":missing,"required_missing":required_missing,"state_errors":state_errors})
    results.append(r)
    if not r["passed"] or required_missing or state_errors:failures.append(label)
    print("P1_AFTER_FIXTURE",json.dumps({"fixture":label,"test_completed":r["passed"],"captured":found,"missing":missing,"required_missing":required_missing,"state_errors":state_errors,"failure":r.get("failure")}),flush=True)

def members(folder,names):
    return [(folder+"/"+name,name,"png" if name.endswith(".png") else "json" if name.endswith(".json") else "text") for name in names]

home_comparable=members("cache/prism-ux-evidence",(
    "reference-U01-history.png","reference-U01-expanded.png","reference-U02-history-last.png","reference-U01-blocked.png",
    "reference-U02-contacts-before-pad.png","reference-U02-contacts-pad.png","reference-U02-contacts-return.png",
    "reference-U04-search.png","reference-U04-calls-facet.png","reference-U01-U02-U04-observations.txt"))
home_strict=members("cache/prism-ux-evidence",(
    "U01-native-history.png","U02-native-contacts-before-pad.png","U02-native-dialpad.png",
    "U02-native-contacts-after-pad.png","U04-native-search.png"))
dial_comparable=members("cache",("prism-u05-comparable-empty.png","prism-u05-comparable-pending.png",
    "prism-u05-comparable-resolved-ten.png","prism-u05-comparable-unavailable.png","prism-u05-comparable-bounds.json"))
dial_strict=members("cache",("prism-dialpad-empty.png","prism-dialpad-pending.png","prism-dialpad-resolved-ten.png","prism-dialpad-unavailable.png"))
settings=members("cache/prism-u06-evidence",("settings_catalog.png","settings_calls.png","settings_calls_lab.png","settings_updates_intermediate.png","settings_updates.png"))

native_dial=members("cache/prism-ux-evidence",("U05-native-empty.png","U05-native-one.png","U05-native-ten.png","U05-native-selected.png"))
adaptive=members("cache/prism-ux-evidence",("V01-adaptive-home.png","V01-adaptive-dialpad.png","V01-adaptive-geometry.txt"))
scroll_captures=members("cache/prism-ux-evidence",(
    "reference-U01-history.png","reference-U02-history-last.png","reference-U02-history-pad.png","reference-U02-history-after-pad.png",
    "reference-U02-contacts-before-pad.png","reference-U02-contacts-pad.png","reference-U02-contacts-return.png",
    "reference-U01-U02-U04-observations.txt"))
def scroll(label,theme="dark",expected=(393,886,1.0)):
    run_fixture(label,"ui.PrismHomeReferenceAndroidTest","captureSameSyntheticHomeStates",
        extra=("-e","prism_reference_theme",theme,"-e","prism_reference_palette","prism","-e","prism_reference_glass","auto",
               "-e","prism_scroll_only","true","-e","prism_expected_sheet_material","optical" if api=="37.2" and expected==(393,886,1.0) else "opaque"),
        files=scroll_captures,theme=theme,palette="prism",glass="auto",expected=expected,timeout=180)
need(api=="37.2","Modern narrow wake/archive only")
if geometry("modern393",393,886,1.0,"ru-RU"):
    run_fixture("V01-native-archive-gate","ui.PrismDockMaterialAndroidTest","nativeArchiveGateNeverSamples",
        files=members("cache/prism-safe-proof",("proof.json",)),timeout=150)
    run_fixture("V01-native-wake-gate","ui.PrismDockMaterialAndroidTest","nativeWakeAfterActualLockRestoresOnlyWhenAllowed",
        files=members("cache/prism-safe-proof",("proof.json",)),timeout=240)
run_setup()
proof={"schema":"darkline-prism-p1-wake-archive-v2","source":SOURCE,"control":command("git","rev-parse","HEAD").stdout.decode().strip(),
       "version":version.get("versionName"),"version_code":version.get("versionCode"),"api":api,
       "debug_apk":ar,"test_apk":tr,"results":results,"geometry":matrix_results,"captures":screens,"failures":failures,
       "visual_match_requires_inspection":True,"physical_verified":False,"synthetic_data_only":True,"release_uploaded":False,
       "previous_unimpacted_passes":[{"run":52708422617,"source":"6d9298658167d538462f77168a2f85d737486848","not_retested":["U07-noise-three-theme","U07-output-head-trace","U07-archive-return","U01-journal-strict","U04-search-strict"]},{"run":52702935079,"source":"d0ebc3ee51a0c1f23503f10120972929bdecccb3","not_retested":["U05-comparable","U05-native-ten","U05-geometry-strict","U05-actions-strict","V01-native-landscape","V01-native-tablet","U05-API29-geometry"]},{"run":52698063232,"source":"adc4aa610544ffe0b6eaecbe1d093f5acb745f50","not_retested":["U06-settings","U03-provider-rows","U03-photo","U07-voice-decode","diagnostics-secure-preview"]}]}
(out/"proof.json").write_text(json.dumps(proof,ensure_ascii=False,indent=2)+"\n")
print("P1_FOCUSED_SUMMARY",json.dumps({"passed":not failures,"failures":failures,"actual_captures":len(screens)}),flush=True)
need(not failures and bool(screens),"P1 focused test, actual fixture state or required capture failed; inspect actual partial evidence")
