#!/usr/bin/env python3
"""Actual patch-only legal/diagnostic checks on an isolated disposable emulator."""
import argparse,hashlib,json,pathlib,re,struct,subprocess,time
PKG="com.darkline.phone"; RUNNER=PKG+".test/androidx.test.runner.AndroidJUnitRunner"
LEGAL="com.darkline.phone.ui.DialerSurfaceAcceptanceTest"
DIAG="com.darkline.phone.diagnostics.DiagnosticsAndroidTest"
DEBUG="com.darkline.phone.debug.DebugLabAndroidTest"
CARD="com.darkline.phone.businesscard.BusinessCardScreenTest"
PROVIDER="com.darkline.phone.integrations.ProviderCallsAndroidTest"
VIDEO="com.darkline.phone.media.VideoBackdropAndroidTest"
LEGAL_KEYS={"legal_later_no_ack=true","legal_back_no_ack=true","legal_dial_intent_without_ack=true",
"legal_warm_dial_intent_without_ack=true","legal_ack_persisted=true","legal_settings_route=true",
"legal_fixed_https_links=true","no_call_session_or_log=true"}
def need(ok,label):
    if not ok:raise ValueError(label)
def sha(data):return hashlib.sha256(data).hexdigest()
def row(p):
    need(p.is_file() and not p.is_symlink(),"exact fixture APK")
    with p.open("rb") as f:return {"size":p.stat().st_size,"sha256":hashlib.file_digest(f,"sha256").hexdigest()}
def command(*args,timeout=180,ok=True):
    r=subprocess.run(list(map(str,args)),capture_output=True,timeout=timeout)
    if ok:need(r.returncode==0,"fixed disposable AVD command failed: "+str(args[0]).split("/")[-1])
    return r
def parse_one(raw,cls,method):
    text=raw.decode("utf-8","replace").replace("\r","")
    codes=re.findall(r"^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$",text,re.M)
    tests=re.findall(r"^INSTRUMENTATION_STATUS:\s*test=(\S+)\s*$",text,re.M)
    classes=re.findall(r"^INSTRUMENTATION_STATUS:\s*class=(\S+)\s*$",text,re.M)
    need(codes==["1","0"] and tests and set(tests)=={method} and classes and set(classes)=={cls}
        and re.search(r"\bOK \(1 test\)",text) and re.findall(r"^INSTRUMENTATION_CODE:\s*(-?\d+)\s*$",text,re.M)==["-1"]
        and not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED",text),
        "actual mandatory targeted instrumentation failed: "+cls+"#"+method)
    return {"class":cls,"method":method,"actual_passed":True,"instrumentation_sha256":sha(raw)}
def legal_evidence(raw,font=False):
    text=raw.decode("utf-8");lines=text.splitlines()
    if font:
        need(len(lines)==3 and {"legal_controls_reachable=true","legal_large_font_ack=true"}<=set(lines),"actual large font legal evidence")
        vals=[float(x.removeprefix("font_scale=")) for x in lines if re.fullmatch(r"font_scale=\d+(?:\.\d+)?",x)]
        need(len(vals)==1 and vals[0]>=1.25,"actual enlarged font")
    else:
        need(LEGAL_KEYS<=set(lines) and all(lines.count(k)==1 for k in LEGAL_KEYS),"all exact legal controls")
        need(len([l for l in lines if l.startswith("viewport_dp=")])==1 and len([l for l in lines if re.fullmatch(r"legal=\d+x\d+; luminance=\d+",l)])==1,"actual settings render evidence")
    return sha(raw)
UX_KEYS={"recents112_fixture=production_composable_synthetic_events","ux112_recents_day_groups=true","ux112_recents_expand_exact_time=true","ux112_recents_context_menu=true",
"ux112_keypad_low_layout=true","ux112_contacts_dense_index_jump=true","ux112_contacts_dense_index_swipe=true",
"ux112_updater_visible_version=true","ux112_updater_text_contrast=true","no_call_session_or_log=true"}
UX_IMAGES=("recents112","keypad112","contacts112","updater112")
def png_dimensions(data):
    need(len(data)>24 and data[:8]==b"\x89PNG\r\n\x1a\n","actual rendered screenshot")
    dims=struct.unpack(">II",data[16:24]);need(all(0<x<=4096 for x in dims),"bounded screenshot dimensions")
    return dims
def ux_evidence(raw,images,api):
    lines=raw.decode("utf-8").splitlines()
    need(UX_KEYS<=set(lines) and all(lines.count(k)==1 for k in UX_KEYS),"all exact changed UX gates")
    viewport=[re.fullmatch(r"viewport_dp=(\d+)x(\d+); system_night=(true|false); app_theme=(dark|amoled)",l) for l in lines if l.startswith("viewport_dp=")]
    need(len(viewport)==1 and viewport[0] is not None,"actual changed UX viewport and theme")
    v=viewport[0];need(v[4]==("dark" if api=="29" else "amoled"),"expected actual dark or AMOLED theme")
    if api=="37.2":need(300<=int(v[1])<=400,"AMOLED compact viewport")
    need(set(images)==set(UX_IMAGES),"exact four rendered changed UI surfaces")
    for n in UX_IMAGES:
        matches=[re.fullmatch(re.escape(n)+r"=(\d+)x(\d+); luminance=(\d+)",l) for l in lines if l.startswith(n+"=")]
        need(len(matches)==1 and matches[0] is not None,"exact observed screenshot evidence")
        m=matches[0];need(png_dimensions(images[n])==(int(m[1]),int(m[2])) and 0<=int(m[3])<=255,"actual screenshot dimensions/luminance evidence")
        if n=="updater112":need(int(m[3])<128,"updater actual dark surface")
    return {"ux112_evidence_sha256":sha(raw),"ux112_screenshot_sha256":{n:sha(images[n]) for n in UX_IMAGES}}

def failure_summary(raw):
    """Bounded app-owned source frames and exception type only; no extra data."""
    text=raw.decode("utf-8","replace").replace("\r","")
    kinds=[]
    for m in re.finditer(r"(?m)^(?:INSTRUMENTATION_STATUS: stack=)?\s*((?:java|kotlin|android|androidx|junit|org\.junit|com\.darkline\.phone)[A-Za-z0-9_.$]*(?:Exception|Error))\b",text):
        if m.group(1) not in kinds:kinds.append(m.group(1))
    frames=[]
    for m in re.finditer(r"(?m)^\s*at\s+((?:com\.darkline\.phone\.|androidx\.test\.core\.app\.ActivityScenario\b|androidx\.test\.runner\.lifecycle\.)[A-Za-z0-9_.$]*)\(([A-Za-z0-9_]+\.(?:kt|java):\d+)\)",text):
        v=m.group(1)+"("+m.group(2)+")"
        if v not in frames:frames.append(v)
    labels=[]
    for label in ("No private contacts in the synthetic fixture","No private call history in the synthetic fixture",
      "No active telephone session","Later does not record acknowledgement","Back does not record acknowledgement","Warm dial intent never records acknowledgement",
      "A dial intent never records acknowledgement","Acknowledgement persisted","Missing production accessibility node: expected visible string",
      "Unexpected production accessibility node: warm ACTION_DIAL dismisses informational modal","Unexpected production accessibility node: legal welcome must not cover ACTION_DIAL",
      "Unexpected production accessibility node: acknowledged user is not interrupted on later launch","Missing production accessibility node: Terms external link card",
      "Missing production accessibility node: Privacy external link card","Missing production accessibility node: Legal information inside Settings","Missing production accessibility node: Settings after legal information"):
        if label in text:labels.append(label)
    for label in ("Activity never becomes requested state","Activity never becomes requested state within","Activity never gets to requested state","Activity never becomes requested state RESUMED","Activity never becomes requested state DESTROYED","Activity lifecycle transition timeout"):
        if label in text:labels.append(label)
    return {"exception_types":kinds[:5],"app_frames":frames[:15],"fixed_assertion_labels":labels[:8]}

class TargetedAttempts:
    """Run each independent mandatory method once; no partial passing proof."""
    def __init__(self):
        self.tests=[];self.failures=[];self.blocked=False
    def run(self,label,call,reentry):
        if self.blocked:
            self.failures.append((label,"blocked"))
            print("TARGETED_METHOD_BLOCKED",label,"fixture cleanliness unverified",flush=True)
            return
        try:
            self.tests.append(call())
            print("TARGETED_METHOD_PASS",label,flush=True)
        except Exception as exc:
            self.failures.append((label,type(exc).__name__))
            print("TARGETED_METHOD_FAIL",label,type(exc).__name__,flush=True)
            try:
                need(reentry(),"fixture not ready for independent method")
            except Exception:
                self.blocked=True
                print("TARGETED_FIXTURE_BLOCKED",label,flush=True)
    def finish(self,expected_count):
        print("TARGETED_METHOD_COUNTS","passed",len(self.tests),"failed_or_blocked",len(self.failures),flush=True)
        need(not self.failures and not self.blocked and len(self.tests)==expected_count,"one or more actual mandatory targeted methods failed or blocked")

def run(api,source,out):
    need(re.fullmatch(r"[a-f0-9]{40}",source) and command("git","rev-parse","HEAD").stdout.decode().strip()==source,"exact source")
    need(not out.exists(),"fresh evidence")
    devs=[l.split()[0] for l in command("adb","devices").stdout.decode().splitlines() if len(l.split())==2 and l.split()[1]=="device"]
    need(len(devs)==1 and re.fullmatch(r"emulator-\d+",devs[0]),"one disposable AVD")
    def adb(*a,timeout=180,ok=True):return command("adb","-s",devs[0],*a,timeout=timeout,ok=ok)
    def shell(*a,timeout=180,ok=True):return adb("shell",*a,timeout=timeout,ok=ok)
    def prop(n):return shell("getprop",n).stdout.decode().strip()
    need((prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1") and prop("ro.hardware") in ("ranchu","goldfish") and prop("ro.product.cpu.abi")=="x86_64","disposable x86_64 emulator")
    major=prop("ro.build.version.sdk");full=prop("ro.build.version.sdk_full");minor=prop("ro.build.version.sdk_minor")
    need(api=="29" and major=="29" or api=="37.2" and major=="37" and (full=="37.2" or not full and minor=="2"),"exact API")
    apk=pathlib.Path("app/build/outputs/apk/debug/app-debug.apk");test=pathlib.Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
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
    for role in ("android.app.role.DIALER","android.app.role.CALL_SCREENING"):
        for attempt in range(1,4):
            if held(role):break
            try:
                r=shell("cmd","role","add-role-holder","--user","0",role,PKG,timeout=18,ok=False)
                category="command_completed" if r.returncode==0 else "command_nonzero"
            except subprocess.TimeoutExpired:
                category="command_timeout"
            print("Synthetic role setup",role,"attempt",attempt,category,flush=True)
            for _ in range(8):
                if held(role):break
                time.sleep(1)
        result=held(role)
        print("Synthetic role readback",role,"held",result,flush=True)
        need(result,"initial synthetic role assignment failed: "+role)
    for permission in ("android.permission.READ_CONTACTS","android.permission.READ_CALL_LOG"):
        shell("pm","grant",PKG,permission)
    # No real contacts, calls, external providers or diagnostic messages.
    policy=pathlib.Path("app/src/main/java/com/darkline/phone/diagnostics/DiagnosticConsent.kt").read_text()
    flags=re.findall(r"\bEXTERNAL_MAIL_AVAILABLE\s*(?::\s*Boolean)?\s*=\s*(true|false)\b",policy);need(len(flags)==1,"exact policy")
    active=flags[0]=="true"
    token=str(time.time_ns());attempts=TargetedAttempts();tests=attempts.tests
    def instrument(cls,method,*extras):
        started=time.monotonic()
        shell("am","force-stop",PKG)
        r=shell("am","instrument","-w","-r","-e","class",cls+"#"+method,*extras,RUNNER,timeout=240,ok=False)
        try:
            need(r.returncode==0,"instrumentation shell failed")
            return parse_one(r.stdout,cls,method)
        except ValueError:
            # Never render untrusted/raw test hierarchy or logcat.
            codes=re.findall(rb"(?m)^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$",r.stdout)
            print("Targeted instrumentation failed:",cls+"#"+method,"status_codes",[x.decode() for x in codes[:20]],"elapsed_ms",int((time.monotonic()-started)*1000),flush=True)
            print("SANITIZED_TARGET_FAILURE",json.dumps(failure_summary(r.stdout),sort_keys=True),flush=True)
            raise
    # Each function below has its own test-owned isolated setup and cleanup.
    # If a test fails, stop that app process before the next independent method.
    # The UX method alone mutates synthetic contacts; require its actual finally
    # cleanup marker before any other method can run after a UX failure.
    def reentry(ux_remote=None):
        shell("am","force-stop",PKG)
        need(prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1","still disposable emulator")
        need(shell("pm","path",PKG).stdout.strip().startswith(b"package:"),"fixture still installed")
        need(all(held(role) for role in ("android.app.role.DIALER","android.app.role.CALL_SCREENING")),"actual fixture roles retained")
        if ux_remote:
            cleanup=adb("exec-out","run-as",PKG,"cat",ux_remote+"/fixture-clean.txt",ok=False)
            need(cleanup.returncode==0 and cleanup.stdout==b"synthetic_contacts_removed=true\nreal_call_log_empty=true\nreal_session_empty=true\n","actual UX fixture cleanup not verified")
        return True
    def read_evidence(label,remote,name,limit=10_000_000):
        need(name in {"evidence.txt","legal.png","fixture-clean.txt",*[n+".png" for n in UX_IMAGES]},"fixed synthetic evidence name")
        result=adb("exec-out","run-as",PKG,"cat",remote+"/"+name,ok=False)
        if result.returncode!=0 or not 0<len(result.stdout)<=limit:
            print("TARGETED_EVIDENCE_MISSING_OR_INVALID",label,name,flush=True)
            raise ValueError("required actual targeted evidence missing or invalid")
        return result.stdout
    def run_legal(variant):
        legal=instrument(LEGAL,"legalSurfaceAcceptance","-e","darkline_legal_variant",variant,"-e","darkline_ui_token",token)
        remote=f"cache/darkline-legal-{variant}-{token}"
        legal["legal_evidence_sha256"]=legal_evidence(read_evidence("legalSurfaceAcceptance",remote,"evidence.txt",100_000))
        png=read_evidence("legalSurfaceAcceptance",remote,"legal.png")
        png_dimensions(png);legal["settings_screenshot_sha256"]=sha(png)
        shell("run-as",PKG,"rm","-r",remote)
        return legal
    def run_ux(variant,remote):
        ux=instrument(LEGAL,"ux112TargetedAcceptance","-e","darkline_ux112_variant",variant,"-e","darkline_ui_token",token)
        raw=read_evidence("ux112TargetedAcceptance",remote,"evidence.txt",100_000)
        images={n:read_evidence("ux112TargetedAcceptance",remote,n+".png") for n in UX_IMAGES}
        ux.update(ux_evidence(raw,images,api))
        # Success evidence itself also asserts cleanup; the finally marker
        # permits later independent tests even when the UI assertion failed.
        cleanup=read_evidence("ux112TargetedAcceptance",remote,"fixture-clean.txt",256)
        need(cleanup==b"synthetic_contacts_removed=true\nreal_call_log_empty=true\nreal_session_empty=true\n","actual UX cleanup proof")
        shell("run-as",PKG,"rm","-r",remote)
        return ux
    def run_font():
        shell("settings","put","system","font_scale","1.30");time.sleep(2)
        font=instrument(LEGAL,"legalLargeFontAcceptance","-e","darkline_legal_font_scale","1","-e","darkline_ui_token",token)
        remote=f"cache/darkline-ui-legal-font-{token}"
        font["legal_evidence_sha256"]=legal_evidence(read_evidence("legalLargeFontAcceptance",remote,"evidence.txt",100_000),True)
        shell("run-as",PKG,"rm","-r",remote)
        return font
    orig_font=shell("settings","get","system","font_scale").stdout.decode().strip()
    orig_size=re.findall(r"Override size:\s*(\d+x\d+)",shell("wm","size").stdout.decode())
    orig_density=re.findall(r"Override density:\s*(\d+)",shell("wm","density").stdout.decode())
    try:
        variant="day" if api=="29" else "compact"
        if api=="37.2":
            shell("wm","size","720x1280");shell("wm","density","320")
        attempts.run("legalSurfaceAcceptance",lambda:run_legal(variant),reentry)
        ux_variant="night" if api=="29" else "amoled"
        ux_remote=f"cache/darkline-ux112-{ux_variant}-{token}"
        attempts.run("ux112TargetedAcceptance",lambda:run_ux(ux_variant,ux_remote),lambda:reentry(ux_remote))
        if api=="37.2":
            attempts.run("legalLargeFontAcceptance",run_font,reentry)
    finally:
        # If restoration itself fails, no later test or proof is admissible.
        if api=="37.2":
            shell("wm","size",orig_size[-1] if orig_size else "reset")
            shell("wm","density",orig_density[-1] if orig_density else "reset")
            if orig_font in ("","null"):shell("settings","delete","system","font_scale")
            else:shell("settings","put","system","font_scale",orig_font)
    methods=[(DIAG,"productionActivityOpensAndProtectsPreview"),(DIAG,"actualPrivateProviderCarriesOnlyReviewedZip"),
             (DEBUG,"exactCodeOpensLabAndNeverCalls"),(DEBUG,"countdownCanCancelAndSyntheticCallActionsStayLocal"),
             (CARD,"previewContainsSelectedFieldsOnly"),(PROVIDER,"missingOrInvalidContactNeverCreatesNativeCallPlan"),
             (VIDEO,"syntheticDocumentValidationAndPlaybackPreview"),(VIDEO,"missingDocumentShowsSafeFallback")]
    for cls,method in methods:
        attempts.run(method,lambda cls=cls,method=method:instrument(cls,method),reentry)
    attempts.finish(11 if api=="37.2" else 10)
    need(row(apk)==ar and row(test)==tr,"exact debug fixture bytes unchanged")
    proof={"schema":"darkline-patch112-targeted-runtime-v1","source_commit":source,"api":api,"debug_apk":ar,"test_apk":tr,"actual_test_results":tests,
           "diagnostics_external_handoff_enabled":active,"actual_diagnostics_per_report_consent_controls_passed":active,
           "actual_diagnostics_external_disabled_guard_passed":not active,"actual_legal_acknowledgement_ui_passed":True,
           "actual_legal_large_font_passed":api=="37.2","actual_changed_feature_ui_passed":True,"actual_debug_lab_local_only_passed":True,"actual_business_card_selection_passed":True,"actual_missing_provider_safe_plan_passed":True,"actual_video_preview_and_fallback_passed":True,"diagnostic_report_sent_in_probe":False,"real_calls_performed":False,
           "physical_device_verified":False,"full_previous_release_regression_repeated":False,"public_release_approved":False}
    out.parent.mkdir(parents=True,exist_ok=True);out.write_text(json.dumps(proof,sort_keys=True,indent=2)+"\n")
    print("Actual patch targeted changed-feature checks passed:",api,len(tests),flush=True)
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("--api",choices=("29","37.2"),required=True);p.add_argument("--source",required=True);p.add_argument("--output",type=pathlib.Path,required=True)
    a=p.parse_args();run(a.api,a.source,a.output)
