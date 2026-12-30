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
out=P.Path("prism-p1-after")/api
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
    shell("settings","put","system","accelerometer_rotation","0")
    shell("wm","user-rotation","lock","1" if w>h else "0",ok=False)
    shell("settings","put","system","user_rotation","1" if w>h else "0")
    # Android 10 may keep old display metrics when the process starts too soon.
    # Confirm both overrides, wait for display manager, then stop app again.
    shell("wm","size","reset")
    shell("wm","density","reset")
    shell("wm","density","320")
    expected=sorted((2*w,2*h))
    for _ in range(3):
        shell("wm","size",f"{2*min(w,h)}x{2*max(w,h)}")
        time.sleep(2)
        size=shell("wm","size").stdout.decode()
        density=shell("wm","density").stdout.decode()
        sizes=re.findall(r"Override size:\s*(\d+)x(\d+)",size)
        if not sizes:sizes=re.findall(r"Physical size:\s*(\d+)x(\d+)",size)
        density_ok=("Override density: 320" in density or ("Override density:" not in density and "Physical density: 320" in density))
        if sizes and sorted(map(int,sizes[-1]))==expected and density_ok:break
        shell("wm","density","320")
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

PFX="com.darkline.phone."
def run_setup():
    r=instrument(PFX+"ui.PrismP1FixtureSetupAndroidTest","freshVisualFixture")
    results.append(r)
    if not r["passed"]:failures.append("clean_fixture_setup")
    return r["passed"]

def run_fixture(label,cls,method,extra=(),files=(),optional=(),timeout=150):
    if not run_setup():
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
    r.update({"fixture":label,"captured":found,"missing_or_not_reached":missing,"required_missing":required_missing})
    results.append(r)
    if not r["passed"] or required_missing:failures.append(label)
    print("P1_AFTER_FIXTURE",json.dumps({"fixture":label,"test_completed":r["passed"],"captured":found,"missing":missing,"required_missing":required_missing,"failure":r.get("failure")}),flush=True)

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

if api=="37.2":
    # The baseline's exact geometry, locale, theme, palette and fixture values.
    set_geometry(393,886,1.0,"ru-RU")
    run_fixture("U03-comparable-strict","contactdetail.PrismContactEntryAndroidTest","directoryPortraitPanelCancelAndExactWorkRoute",
        files=members("files/prism-u03",("01-directory.png","02-portrait.png","03-editor.png")))
    run_fixture("U01-U02-U04-comparable","ui.PrismHomeReferenceAndroidTest","captureSameSyntheticHomeStates",
        extra=("-e","prism_reference_theme","dark"),files=home_comparable)
    run_fixture("U05-comparable","ui.PrismDialpadBaselineCaptureTest","captureComparableSyntheticDialpadBody",files=dial_comparable)
    run_fixture("U06-comparable","ui.SettingsCenterAndroidTest","captureSharedSettingsStatesBeforeOrAfter",
        files=settings,optional=("settings_updates_intermediate.png",))
    run_fixture("U01-journal-strict","ui.PrismJournalSearchAcceptanceTest","noFalseCountersAndSeparateJournalActions")
    run_fixture("U04-search-strict","ui.PrismJournalSearchAcceptanceTest","searchSeparatesDeniedLoadingFailureAndCounts")
    run_fixture("U02-U04-native-strict","ui.PrismHomeFlowAndroidTest","nativeDockKeypadReturnAndSearchContext",files=home_strict)
    run_fixture("U03-second-number-strict","contactdetail.PrismSecondNumberAndroidTest","workRowCarriesExactNumberIntoCallSimAndEditor")
    run_fixture("U05-geometry-strict","ui.PrismDialpadGeometryTest","t9AndProviderAvailabilityNeverMoveTheDigitsOrSimActions",files=dial_strict)
    run_fixture("U05-actions-strict","ui.PrismDialpadGeometryTest","suggestionAndLongPressEditWithoutAnyCallAndExternalActionsAreExplicit")
    run_fixture("U06-search-strict","ui.SettingsCenterAndroidTest","searchCapabilityAndOpenUpdaterWithoutNetwork")
    run_fixture("U06-navigation-strict","ui.SettingsCenterAndroidTest","singleHeaderAndDirectSingletonDestinations")

    # Small targeted regressions around selected raw contact persistence and routing.
    run_fixture("U03-existing-editor","contactdetail.ContactEditorAndroidTest","nativeEditorCreatesLocalContact")
    for m in ("createsEditsSelectedRawAndPreservesUnknownRows","staleVersionRejectsWithoutPartialWrite","aggregateSourcesRemainSeparateAndSystemStarExplicit"):
        run_fixture("U03-provider-"+m,"contactdetail.ContactProviderAndroidTest",m)
    run_fixture("U03-preferences","ui.Directory12AndroidTest","simFavoritesAreScopedExactAndEncrypted")

    # Audio head progress/completion, local public-domain voice, private diagnostics.
    # No screenshot is requested on secure archive or diagnostic preview.
    for m in ("staticTrackNeedsDataBeforeInitialized","noiseReferenceThroughActualLabReachesOutputHead",
              "archiveActualMiniPlayerPausesResumesAndRepeatsKnownLengthFile"):
        run_fixture("U07-"+m,"media.LocalAudioPlaybackAndroidTest",m,timeout=210)
    run_fixture("U07-voice-decode","media.VoiceReferenceAndroidTest","exactPublicDomainVoiceResourceDecodesAndMeasuresRepeatably")
    for m in ("productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip",
              "crashMarkerRoundTripAndExplicitDiscard","collectorDoesNotExposeSensitiveIdentifiers"):
        run_fixture("diagnostics-"+m,"diagnostics.DiagnosticsAndroidTest",m)

    # Single additional actual visual state under an AMOLED theme. Same fixture,
    # no invented comparison when original evidence exists only in dark theme.
    run_fixture("V01-amoled","ui.PrismHomeReferenceAndroidTest","captureSameSyntheticHomeStates",
        extra=("-e","prism_reference_theme","amoled"),files=home_comparable)
else:
    # Min-supported API fallback evidence. Same source, independently fresh AVD;
    # no refraction claim on API29. Narrow screens and increased font are deliberate.
    set_geometry(320,720,1.25,"en-US")
    run_fixture("V01-API29-light-narrow","ui.PrismHomeReferenceAndroidTest","captureSameSyntheticHomeStates",
        extra=("-e","prism_reference_theme","light"),files=home_comparable)
    run_fixture("U01-API29-journal","ui.PrismJournalSearchAcceptanceTest","noFalseCountersAndSeparateJournalActions")
    run_fixture("U04-API29-search","ui.PrismJournalSearchAcceptanceTest","searchSeparatesDeniedLoadingFailureAndCounts")
    run_fixture("U05-API29-geometry","ui.PrismDialpadGeometryTest","t9AndProviderAvailabilityNeverMoveTheDigitsOrSimActions",files=dial_strict)
    run_fixture("U07-API29-static-track","media.LocalAudioPlaybackAndroidTest","staticTrackNeedsDataBeforeInitialized")

run_setup()
proof={"schema":"darkline-prism-p1-after-v1","source":SOURCE,"control":command("git","rev-parse","HEAD").stdout.decode().strip(),
       "version":version.get("versionName"),"version_code":version.get("versionCode"),"api":api,
       "debug_apk":ar,"test_apk":tr,"results":results,"captures":screens,"failures":failures,
       "visual_match_requires_inspection":True,"physical_verified":False,"synthetic_data_only":True,"release_uploaded":False}
(out/"proof.json").write_text(json.dumps(proof,ensure_ascii=False,indent=2)+"\n")
print("P1_AFTER_SUMMARY",json.dumps({"passed":not failures,"failures":failures,"actual_captures":len(screens)}),flush=True)
need(not failures and bool(screens),"P1 after test or required capture failed; inspect actual partial evidence")
