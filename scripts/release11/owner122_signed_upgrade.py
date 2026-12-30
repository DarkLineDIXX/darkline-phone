#!/usr/bin/env python3
"""Actual private owner-signed 1.2.1 -> 1.2.2 replacement on a fresh disposable x86_64 AVD.

The test seeds fictional UI data through the production 1.2.1 interface and reads
the same markers through the production 1.2.2 interface. No app-private file read,
debug instrumentation, real call, external lookup, credential, uninstall or data
clear. A debug APK of the same package/version is a wrong-signer negative
control only; it must be rejected by Android and is never launched.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "com.darkline.phone"
VERSION="1.2.2"
VERSION_CODE=7
OLD_VERSION="1.2.1"
OLD_VERSION_CODE=6
OLD_SIZE=31308685
OLD_SOURCE="a6f02e409c5cd229323b537fe8dc75105496a39e"
CERT = "4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415"
ROLES = ("android.app.role.DIALER", "android.app.role.CALL_SCREENING")
SHA = re.compile(r"[a-f0-9]{64}")
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
LABELS = {
    "settings": ("Settings", "Настройки"),
    "legal_welcome": ("Legal information", "Правовая информация"),
    "legal_reviewed": ("Reviewed / Continue", "Ознакомлен / Продолжить"),
    "legal_later": ("Later / Open phone", "Позже / Открыть телефон"),
    "phone": ("Phone preferences", "Параметры телефона"),
    "sound": ("Sound, vibration and appearance", "Звук, вибрация и оформление", "Sound and vibration", "Звук и вибрация"),
    "sound_group": ("Sound and appearance", "Звук и оформление"),
    "screening_group": ("Anti-spam and rules", "Антиспам и правила"),
    "calls_group": ("Calls and SIM", "Звонки и SIM"),
    "vibrate": ("Vibrate on connection", "Вибрация при соединении"),
    "screening": ("Caller ID and blocking", "АОН и блокировка"),
    "screening_title": ("Caller ID and screening", "АОН и фильтрация"),
    "rules": ("Rules", "Правила"),
    "no_rules": ("No rules yet. Calls are allowed.", "Правил пока нет. Вызовы разрешены."),
    "add": ("Add", "Добавить"),
    "name": ("Name", "Название", "Имя"),
    "number": ("Number or pattern", "Номер или шаблон"),
    "rule_editor": ("Screening rule", "Правило фильтрации"),
    "save": ("Save", "Сохранить"),
    "reject": ("Reject", "Отклонить"),
    "exact": ("Exact number", "Точный номер"),
    "local_labels": ("My caller labels", "Мои метки", "Мои метки звонящих", "Мои метки номеров"),
    "show": ("Show", "Показать"),
    "hide": ("Hide", "Скрыть"),
    "filter_history": ("Filter history", "История фильтра"),
    "speed": ("Assign speed dial", "Назначить быстрый набор"),
    "slot": ("Speed dial 2", "Быстрый набор 2"),
    "number_hint": ("Enter a number", "Введите номер"),
}

class ProbeError(ValueError):
    pass

class Absent(ProbeError):
    pass

def require(condition, label):
    if not condition:
        raise ProbeError(label)

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def command(args, timeout=45, ok=True, cwd=None):
    result = subprocess.run([str(x) for x in args], capture_output=True,
                            text=True, encoding="utf-8", errors="replace",
                            timeout=timeout, cwd=cwd)
    if ok:
        require(result.returncode == 0, "command failed: " + str(args[0]).split("/")[-1])
    return result

def parse_badging(text, version, code, standalone=False):
    rows = [x for x in text.splitlines() if x.startswith("package:")]
    require(len(rows) == 1, "APK package record missing/duplicate")
    pairs = re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'", rows[0])
    fields = dict(pairs)
    require(len(fields) == len(pairs), "duplicate APK metadata")
    require(fields.get("name") == PKG and fields.get("versionName") == version and
            fields.get("versionCode") == str(code), "APK identity mismatch")
    minimum = [x for x in text.splitlines() if re.match(r"^(?:minSdkVersion|sdkVersion):", x)]
    require(len(minimum) == 1 and re.fullmatch(r"(?:minSdkVersion|sdkVersion):'29'", minimum[0]),
            "APK minimum API mismatch")
    if standalone:
        native = [x for x in text.splitlines() if x.startswith("native-code:")]
        architectures = re.findall(r"'([^']*)'", native[0]) if native else []
        require(len(native) <= 1 and (not architectures or
                (len(architectures) == 4 and set(architectures) == {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"})) and
                not fields.get("split") and not any(x.startswith("uses-split:") for x in text.splitlines()),
                "new APK not standalone universal")

def signer(text, require_v3):
    require(text.splitlines().count("Verifies") == 1 and
            re.findall(r"^Number of signers: (.+)$", text, re.M) == ["1"],
            "APK signature verification missing or ambiguous")
    rows = re.findall(r"^Signer #([0-9]+) certificate SHA-256 digest: (.+)$", text, re.M)
    require(len(rows) == 1 and rows[0][0] == "1" and SHA.fullmatch(rows[0][1].lower()), "APK signer digest invalid")
    if require_v3:
        require(re.findall(r"^Verified using v3 scheme \(APK Signature Scheme v3\): (.+)$", text, re.M) == ["true"],
                "APK v3 scheme not verified")
    return rows[0][1].lower()

def inspect_apk(tools, path, version, code, standalone=False, expected_signer=None):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size > 0,
            "expected local APK file absent")
    row = {"size": path.stat().st_size, "sha256": sha(path)}
    parse_badging(command([tools/"aapt2", "dump", "badging", path]).stdout,
                  version, code, standalone)
    cert = signer(command([tools/"apksigner", "verify", "--verbose", "--print-certs", path],
                          timeout=120).stdout, expected_signer is not None)
    if expected_signer:
        require(cert == expected_signer, "APK not signed by reviewed owner")
    require(row == {"size": path.stat().st_size, "sha256": sha(path)}, "APK changed during inspection")
    return row, cert

def app_nodes(root):
    return [n for n in root.iter("node") if n.get("package") == PKG and n.get("enabled") == "true"]

def values(n):
    return {s.strip() for key in ("text", "content-desc") for s in n.get(key, "").splitlines() if s.strip()}

def box(n):
    m = BOUNDS.fullmatch(n.get("bounds", ""))
    if not m:
        raise ProbeError("invalid UI bounds")
    x1,y1,x2,y2 = map(int,m.groups())
    require(x1 < x2 and y1 < y2, "empty UI bounds")
    return x1,y1,x2,y2

def center(n):
    x,y,r,b = box(n)
    return (x+r)//2,(y+b)//2

def label_nodes(root, expected):
    return [n for n in app_nodes(root) if values(n) & set(expected)]

def select_one(rows, label):
    if not rows:
        raise Absent(label + " absent")
    require(len(rows) == 1, label + " ambiguous")
    return rows[0]

def find(root, expected):
    return select_one(label_nodes(root, expected), "exact app label")

def ancestor_clickable(root,n):
    parents = {child:parent for parent in root.iter() for child in parent}
    while n.get("clickable") != "true":
        require(n in parents and parents[n].tag == "node", "label not actionable")
        n = parents[n]
        require(n.get("package") == PKG and n.get("enabled") == "true", "non-app target")
    return n

def click(root,expected):
    actions=[]
    for n in label_nodes(root,expected):
        try:
            a=ancestor_clickable(root,n)
        except ProbeError:
            continue
        if a not in actions:
            actions.append(a)
    return center(select_one(actions,"exact actionable app label"))

def same_row(a,b):
    ax,ay,ar,ab=box(a); bx,by,br,bb=box(b)
    return ay <= (by+bb)//2 <= ab or by <= (ay+ab)//2 <= bb

def row_action(root, anchor, target):
    h=find(root,anchor)
    candidates=[]
    for n in label_nodes(root,target):
        action=ancestor_clickable(root,n)
        if same_row(h,action) and action not in candidates:
            candidates.append(action)
    return center(select_one(candidates,"action in labelled row"))

def label_add(root):
    # Labels and filter history each have a Show button. Scope Add to the
    # expanded local-label section, never the separate rule-list button.
    h=find(root,LABELS["local_labels"])
    bottom=box(h)[3]
    next_rows=label_nodes(root,LABELS["filter_history"])
    top=min((box(n)[1] for n in next_rows if box(n)[1]>bottom),default=10**8)
    actions=[]
    for n in label_nodes(root,LABELS["add"]):
        a=ancestor_clickable(root,n); y=center(a)[1]
        if bottom < y < top and a not in actions:
            actions.append(a)
    return center(select_one(actions,"local-label add button"))

def text_field(root,expected):
    edits=[n for n in app_nodes(root) if n.get("class") == "android.widget.EditText" or n.get("editable") == "true"]
    direct=[n for n in edits if any(values(child)&set(expected) for child in n.iter("node"))]
    if direct:
        return select_one(direct,"named editable field")
    label=find(root,expected)
    x,y,r,b=box(label)
    inside=[n for n in edits if (lambda q:q[0]<=x and q[1]-8<=y and q[2]>=r and q[3]>=b)(box(n))]
    return select_one(inside,"editable field containing its visible label")

def switch(root,expected):
    label=find(root,expected)
    candidates=[n for n in app_nodes(root) if n.get("checkable")=="true" and n.get("checked") in ("true","false")]
    direct=[n for n in candidates if n is label or values(n)&set(expected)]
    if direct:
        chosen=select_one(direct,"named switch")
    else:
        chosen=select_one([n for n in candidates if same_row(label,n) and box(n)[0]>=box(label)[0]],"switch in labelled row")
    return center(chosen),chosen.get("checked")=="true"

def exact_related(root,anchor,value):
    # Compose may merge list-item semantics into a single node. Otherwise
    # require the matching supporting text to be immediately below the anchor.
    merged=[n for n in app_nodes(root) if any(
        f"{label}, {value}" in values(n) or f"{label}\n{value}" in values(n) for label in anchor)]
    if merged:
        select_one(merged,"merged exact related marker")
        return True
    n=find(root,anchor)
    if value in values(n):
        return True
    nx,ny,nr,nb=box(n)
    matches=[m for m in app_nodes(root) if value in values(m) and
             (lambda q:q[1]>=ny and q[1]<=nb+max(80,2*(nb-ny)) and q[0]>=nx-8 and q[0]<nr+24)(box(m))]
    select_one(matches,"related marker")
    return True

def rule_visible(root,marker,number,expected_enabled=True):
    n=find(root,(marker,))
    x,y,r,b=box(n)
    details=[]
    for m in app_nodes(root):
        if not any(number in v and any(a in v for a in LABELS["reject"]) and any(a in v for a in LABELS["exact"]) for v in values(m)):
            continue
        q=box(m)
        if m is n or (q[1]>=y and q[1]<=b+max(100,2*(b-y)) and q[0]>=x-8 and q[0]<r+24):
            details.append(m)
    d=select_one(details,"specific saved rejection rule details")
    # The enabled switch sits vertically within the label + supporting text.
    low=min(y,box(d)[1]); high=max(b,box(d)[3])
    candidates=[m for m in app_nodes(root) if m.get("checkable")=="true" and m.get("checked") in ("true","false") and
                low<=center(m)[1]<=high and box(m)[0]>=x]
    s=select_one(candidates,"saved rule switch")
    require((s.get("checked")=="true")==expected_enabled,"stored rule enabled state changed")
    return True

class Device:
    def __init__(self,api,serial):
        require(os.environ.get("DARKLINE_OWNER122_DISPOSABLE_AVD")=="1","explicit disposable AVD authorization required")
        require(re.fullmatch(r"emulator-[0-9]+",serial),"explicit emulator serial required")
        result=command(["adb","devices"]).stdout.splitlines()
        devices=[line.split() for line in result if line.strip() and line.strip()!="List of devices attached"]
        require(len(devices)==1 and len(devices[0])==2 and devices[0][1]=="device" and re.fullmatch(r"emulator-[0-9]+",devices[0][0]),
                "exactly one disposable emulator required")
        self.serial=devices[0][0]
        require(self.serial==serial,"selected disposable emulator serial mismatch")
        self.api=api
        require(self.prop("ro.kernel.qemu")=="1" or self.prop("ro.boot.qemu")=="1","non-emulator")
        require(self.prop("ro.product.cpu.abi")=="x86_64","wrong emulator ABI")
        require(self.prop("ro.hardware") in ("ranchu","goldfish"),"wrong emulator hardware")
        full=self.prop("ro.build.version.sdk_full")
        minor=self.prop("ro.build.version.sdk_minor")
        sdk=self.prop("ro.build.version.sdk")
        require((api=="29" and sdk=="29") or
                (api=="37.2" and sdk=="37" and (full=="37.2" or (not full and minor=="2"))),"wrong Android API")
        require(self.shell("am","get-current-user").stdout.strip()=="0","not disposable emulator owner user")
        self.role_help=self.shell("cmd","role","help",ok=False).stdout
        self.remote="/sdcard/dlp-owner122-upgrade-synthetic.xml"
        size=re.findall(r"size:\s*(\d+)x(\d+)",self.shell("wm","size").stdout)
        require(bool(size),"emulator size missing"); self.width,self.height=map(int,size[-1])
    def adb(self,*args,timeout=45,ok=True):
        return command(["adb","-s",self.serial,*args],timeout=timeout,ok=ok)
    def shell(self,*args,timeout=45,ok=True):
        return self.adb("shell",*args,timeout=timeout,ok=ok)
    def prop(self,key):
        return self.shell("getprop",key).stdout.strip()
    def path(self):
        p=self.shell("pm","path",PKG,ok=False)
        lines=[s.strip() for s in p.stdout.splitlines() if s.strip()]
        if p.returncode in (0,1) and not lines:
            return None
        require(p.returncode==0 and len(lines)==1 and re.fullmatch(r"package:/[^\s]+/base\.apk",lines[0]),
                "app package path ambiguous")
        return lines[0].removeprefix("package:")
    def installed(self,expected):
        p=self.path()
        require(p is not None,"app not installed")
        line=self.shell("sha256sum",p,timeout=120).stdout.strip()
        m=re.fullmatch(r"([a-f0-9]{64})\s+(.+)",line)
        require(m and m.group(1)==expected and m.group(2)==p,"installed APK hash mismatch")
        return m.group(1)
    def uid(self):
        result=self.shell("pm","list","packages","-U",PKG).stdout.strip()
        m=re.fullmatch(r"package:com\.darkline\.phone\s+uid:(\d+)",result)
        require(m is not None,"app UID missing or ambiguous")
        return m.group(1)
    def install(self,apk,replace):
        r=self.adb("install",*(["-r"] if replace else []),str(apk),timeout=240)
        require("Success" in r.stdout.splitlines(),"APK install not successful")
    def role_held(self,role,allow_missing=False):
        if "get-role-holders" in self.role_help:
            r=self.shell("cmd","role","get-role-holders","--user","0",role)
            return PKG in {x.strip() for x in re.split(r"[;\r\n]",r.stdout)}
        # API 29 exposes exact user/role/holders in dumpsys.
        r=self.shell("dumpsys","role")
        user=right=found=False
        held=False
        for line in r.stdout.splitlines():
            line=line.strip()
            if re.match(r"^user_id\s*[:=]",line):
                user=re.sub(r"^user_id\s*[:=]\s*","",line)=="0";right=False
            elif re.match(r"^name\s*[:=]",line):
                right=user and re.sub(r"^name\s*[:=]\s*","",line)==role
                found |= right
            elif re.match(r"^holders\s*[:=]",line) and right:
                held |= re.sub(r"^holders\s*[:=]\s*","",line)==PKG
        require(found or allow_missing,"role record missing")
        return held
    def assert_roles(self):
        for role in ROLES:
            for _ in range(10):
                if self.role_held(role):
                    break
                time.sleep(1)
            require(self.role_held(role),"expected role not retained: "+role)
    def grant_initial_roles(self):
        for role in ROLES:
            for _ in range(3):
                if self.role_held(role,allow_missing=True):
                    break
                # Only initial synthetic role assignment. Never grant again
                # after upgrading: later checks must prove actual retention.
                try:
                    self.shell("cmd","role","add-role-holder","--user","0",role,PKG,timeout=18,ok=False)
                except subprocess.TimeoutExpired:
                    pass
                for _ in range(8):
                    if self.role_held(role,allow_missing=True):
                        break
                    time.sleep(1)
            require(self.role_held(role),"initial synthetic role assignment failed: "+role)
        self.assert_roles()
    def launch(self):
        self.shell("am","force-stop",PKG)
        self.shell("am","start","-W","-f","0x10008000","-n",PKG+"/.ui.MainActivity")
        state=self.shell("dumpsys","activity","activities").stdout
        require(re.search(r"(?:mResumedActivity|topResumedActivity).*com\.darkline\.phone/",state),
                "app did not resume")
    def dump(self):
        for _ in range(3):
            self.shell("rm","-f",self.remote)
            try:
                d=self.shell("uiautomator","dump",self.remote,timeout=20,ok=False)
                if d.returncode==0:
                    root=ET.fromstring(self.adb("exec-out","cat",self.remote,timeout=10).stdout)
                    if app_nodes(root):
                        return root
            except (ET.ParseError,subprocess.TimeoutExpired):
                pass
            time.sleep(1)
        raise ProbeError("app UI hierarchy unavailable")
    def swipe(self,direction=1):
        a,b=(3*self.height//4,self.height//4) if direction>0 else (self.height//4,3*self.height//4)
        self.shell("input","swipe",str(self.width//2),str(a),str(self.width//2),str(b),"500")
        time.sleep(.4)
    def query(self,func,scroll=False):
        # Retry asynchronous composition before scrolling. Absence may be
        # retried; ambiguity is an error, never resolved by guessing.
        for step in range(9 if scroll else 1):
            for _ in range(3):
                try:
                    return func(self.dump())
                except Absent:
                    time.sleep(.5)
            if scroll and step<8:
                self.swipe()
        raise ProbeError("expected UI target unavailable")
    def tap(self,xy):
        self.shell("input","tap",str(xy[0]),str(xy[1]))
        time.sleep(.4)
    def press(self,key,scroll=False):
        try:
            self.tap(self.query(lambda r:click(r,LABELS[key]),scroll))
        except ProbeError as e:
            raise ProbeError("press "+key+": "+str(e)) from e
    def visible(self,key,scroll=False):
        try:
            self.query(lambda r:find(r,LABELS[key]),scroll)
        except ProbeError as e:
            raise ProbeError("visible "+key+": "+str(e)) from e
    def fill(self,key,value,scroll=False):
        require(re.fullmatch(r"[+A-Za-z0-9]+",value),"refusing non-fixture text")
        n=self.query(lambda r:text_field(r,LABELS[key]),scroll)
        self.tap(center(n))
        self.shell("input","text",value)
        # Do not blindly issue Back: if Android's IME is not showing it could
        # exit the actual screen and silently discard the fixture.
        ime=self.shell("dumpsys","input_method").stdout
        if re.search(r"(?:mInputShown|mIsInputViewShown)=true\b",ime):
            self.shell("input","keyevent","4")
        time.sleep(.4)
        self.query(lambda r:find(r,(value,)),False)
    def require_no_legal_prompt(self):
        self.launch()
        self.visible("settings")
        root=self.dump()
        for key in ("legal_reviewed","legal_later"):
            require(not label_nodes(root,LABELS[key]),"legal acknowledgement unexpectedly repeated")

    def acknowledge_new_legal_revision(self):
        # Actual post-upgrade ordinary launcher path; no app-private prefs
        # reads and no synthetic consent. Later keeps the notice pending.
        self.launch()
        self.visible("legal_welcome")
        self.visible("legal_reviewed")
        self.visible("legal_later")
        self.press("legal_later")
        self.visible("settings")
        self.launch()
        self.visible("legal_welcome")
        self.visible("legal_reviewed")
        self.press("legal_reviewed")
        self.visible("settings")
        self.require_no_legal_prompt()
        print("Upgrade: actual new legal notice Later remained pending, Reviewed persisted",flush=True)

    def goto(self,key):
        self.launch()
        self.press("settings")
        # Both exact a6f 1.2.1 and frozen 1.2.2 have category catalog
        # selection before the version-specific exact settings row.
        category={"sound":"sound_group","screening":"screening_group","speed":"calls_group"}.get(key)
        if category: self.press(category,True)
        self.press(key,True)
    def vibration(self,change=None):
        self.goto("sound")
        xy,checked=self.query(lambda r:switch(r,LABELS["vibrate"]),True)
        if change is not None and checked != change:
            self.tap(xy)
            _,checked=self.query(lambda r:switch(r,LABELS["vibrate"]))
        if change is not None:
            require(checked==change,"vibration setting marker mismatch")
        return checked
    def open_labels(self):
        self.goto("screening")
        self.visible("screening_title")
        self.tap(self.query(lambda r:row_action(r,LABELS["local_labels"],LABELS["show"]),True))
        self.query(lambda r:row_action(r,LABELS["local_labels"],LABELS["hide"]))
    def seed_rule(self,name,number):
        self.goto("screening")
        self.visible("screening_title")
        self.visible("no_rules",True)
        # Entry can be further above after finding the empty-rule message.
        self.swipe(-1)
        self.tap(self.query(lambda r:row_action(r,LABELS["rules"],LABELS["add"]),True))
        self.visible("rule_editor")
        self.fill("name",name,True)
        self.fill("number",number,True)
        self.press("save",True)
    def seed_label(self,name,number):
        self.open_labels()
        self.tap(self.query(label_add,True))
        self.fill("number",number)
        self.fill("name",name)
        self.press("save")
    def seed_speed(self,number):
        self.goto("speed")
        self.press("slot",True)
        self.fill("number_hint",number)
        self.press("speed")
    def verify_markers(self,markers,vibration):
        require(self.vibration()==vibration,"vibration marker not retained")
        self.goto("screening")
        self.query(lambda r:rule_visible(r,markers["rule"],markers["rule_number"]),True)
        self.open_labels()
        self.query(lambda r:exact_related(r,(markers["label"],),markers["label_number"]),True)
        self.goto("speed")
        self.query(lambda r:exact_related(r,LABELS["slot"],markers["speed_number"]),True)
        self.assert_roles()
        runtime=self.adb("logcat","-d","-s","AndroidRuntime:E").stdout
        require(not (re.search(r"FATAL EXCEPTION",runtime) and re.search(r"Process:\s*com\.darkline\.phone(?:,|\s)",runtime)),
                "app fatal exception observed")
    def wrong_install(self,path):
        r=self.adb("install","-r",str(path),timeout=240,ok=False)
        require(r.returncode!=0 and "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in r.stdout+r.stderr,
                "wrong signer not rejected with Android signature mismatch")
    def cleanup_dump(self):
        self.shell("rm","-f",self.remote,ok=False)

# Reviewed bounded launch observation, copied without importing public release controls.
MAIN_RESUMED=re.compile(r"(?:mResumedActivity|topResumedActivity)\s*[:=]\s*ActivityRecord\{[^\r\n]*\bcom\.darkline\.phone/(?:\.ui\.MainActivity|com\.darkline\.phone\.ui\.MainActivity)(?=[\s}])")
APP_CRASH_EVENT=re.compile(r"\b(?:am_crash|am_anr)\b.*(?:^|[,\s:\[])com\.darkline\.phone(?:[,\s:\]]|$)")
def crash_events(device,timeout=10):
    # Do not render raw logcat or app data. Only compare newly observed
    # exact package crash/ANR event lines from a bounded disposable AVD buffer.
    return {x for x in device.adb("logcat","-b","events","-d","-t","400",timeout=timeout).stdout.splitlines()
            if APP_CRASH_EVENT.search(x)}

def resume_main_activity(device,clock=time.monotonic,sleep=time.sleep):
    before=crash_events(device)
    device.shell("am","force-stop",PKG)
    start=device.shell("am","start","-W","-f","0x10008000","-n",PKG+"/.ui.MainActivity")
    statuses=re.findall(r"(?m)^Status:\s*([^\r\n]+)\s*$",start.stdout)
    ok=statuses==["ok"] and not re.search(r"(?mi)^\s*(?:Error|Exception)(?:\b|:)",start.stdout+start.stderr)
    print("Upgrade launch: am_start_ok="+str(ok).lower(),flush=True)
    require(ok,"signed upgrade MainActivity start failed")
    began=clock();deadline=began+30;observations=0
    while clock()<deadline:
        left=deadline-clock()
        if left<=0:break
        state=device.shell("dumpsys","activity","activities",timeout=min(5,left)).stdout
        left=deadline-clock()
        if left<=0:break
        crash=bool(crash_events(device,timeout=min(5,left))-before)
        observations+=1
        if crash:
            print("Upgrade launch: new_app_crash_or_anr=true observations="+str(observations),flush=True)
            raise ProbeError("signed upgrade observed app crash or ANR")
        if MAIN_RESUMED.search(state) and clock()<=deadline:
            print("Upgrade launch: exact_main_resumed=true observations="+str(observations)+" elapsed_ms="+str(int((clock()-began)*1000)),flush=True)
            return
        sleep(min(.5,max(0,deadline-clock())))
    print("Upgrade launch: exact_main_resumed=false observations="+str(observations),flush=True)
    raise ProbeError("signed upgrade MainActivity did not resume within 30 seconds")

Device.launch=resume_main_activity

def read_owner_receipt(path,version,code,source,actual=None):
    def unique_pairs(pairs):
        out={}
        for k,v in pairs:
            require(k not in out,"duplicate owner receipt key")
            out[k]=v
        return out
    require(path.is_file() and not path.is_symlink() and path.stat().st_size<=65536,"owner receipt absent or unsafe")
    with path.open(encoding="utf-8") as f:
        proof=json.load(f,object_pairs_hook=unique_pairs)
    require(proof.get("schema")=="darkline-private-owner-test-envelope-v1" and
            proof.get("version_name")==version and proof.get("version_code")==code and
            proof.get("source_commit")==source and proof.get("application_id")==PKG,
            "owner receipt identity mismatch")
    row=proof.get("signed_apk")
    require(isinstance(row,dict) and set(row)=={"size","sha256"} and type(row["size"]) is int and row["size"]>0 and SHA.fullmatch(row["sha256"]),"invalid signed APK receipt row")
    require((actual is None or row==actual) and proof.get("apk_signing_certificate_sha256")==CERT and
            proof.get("ordinary_owner_signature_verified") is True and proof.get("signed_payload_unchanged") is True and
            proof.get("plaintext_apk_uploaded") is False and proof.get("public_release_approved") is False,
            "owner receipt does not bind these exact signed bytes")
    if code==VERSION_CODE:
        require(all(proof.get(k) is True for k in ("v2_verified","v3_verified","zipalign_16k_verified")),
                "new private signed receipt lacks verified v2/v3/alignment")
    return proof

def verify_static_signed(tools,apk):
    v2=command([tools/"apksigner","verify","--min-sdk-version","24","--max-sdk-version","27","--verbose","--print-certs",apk],timeout=120).stdout
    require(signer(v2,False)==CERT and
            re.findall(r"^Verified using v2 scheme \(APK Signature Scheme v2\): (.+)$",v2,re.M)==["true"],
            "actual v2 signing block not verified")
    command([tools/"zipalign","-c","-P","16","4",apk],timeout=120)

def run(a):
    require(re.fullmatch(r"[a-f0-9]{40}",a.source_commit),"source commit missing")
    require(command(["git","rev-parse","HEAD"],cwd=a.checkout).stdout.strip()==a.source_commit,
            "actual checkout revision is not the accepted source commit")
    require(not a.output.exists(),"fresh proof output required")
    original=read_owner_receipt(a.old_receipt,OLD_VERSION,OLD_VERSION_CODE,OLD_SOURCE)
    require(original["signed_apk"]=={"size":OLD_SIZE,"sha256":"d511b20a23dca70efa1121a34e4fd7bed5f73f3b36cf7f6ee65eb0c65ae082d6"},"original delivered private 1.2.1 receipt mismatch")
    old,old_cert=inspect_apk(a.tools,a.old_apk,OLD_VERSION,OLD_VERSION_CODE,expected_signer=CERT)
    new,new_cert=inspect_apk(a.tools,a.new_apk,VERSION,VERSION_CODE,standalone=True,expected_signer=CERT)
    wrong,wrong_cert=inspect_apk(a.tools,a.wrong_apk,VERSION,VERSION_CODE)
    require(old_cert==new_cert==CERT and wrong_cert!=CERT and wrong["sha256"]!=new["sha256"],
            "wrong-signer control has wrong identity")
    require(a.new_apk.name in {"DarkLine-Phone.apk","DarkLine-Phone-1.2.2.apk"}, "unexpected universal release filename")
    old_exact=old==original["signed_apk"]
    if old_exact:
        read_owner_receipt(a.old_receipt,OLD_VERSION,OLD_VERSION_CODE,OLD_SOURCE,old)
    else:
        require(a.allow_rebuilt_old and a.rebuilt_receipt is not None,"delivered old exact bytes differ; rebuilt-only evidence not approved")
        rebuilt=read_owner_receipt(a.rebuilt_receipt,OLD_VERSION,OLD_VERSION_CODE,OLD_SOURCE,old)
        require(rebuilt.get("rebuilt_same_source") is True and rebuilt.get("original_old_exact_bytes_match") is False and
                all(rebuilt.get(k) is True for k in ("v2_verified","v3_verified","zipalign_16k_verified")),
                "same-source/signer rebuilt old receipt invalid")
    print("Upgrade old evidence scope: "+("exact delivered bytes" if old_exact else "rebuilt same source/owner signer; exact-byte upgrade UNVERIFIED"),flush=True)
    read_owner_receipt(a.new_receipt,VERSION,VERSION_CODE,a.source_commit,new)
    verify_static_signed(a.tools,a.old_apk)
    verify_static_signed(a.tools,a.new_apk)
    # Fresh AVD only: no uninstall, clear-data, or downgrade override path exists.
    d=Device(a.api,a.serial)
    require(d.path() is None,"not a fresh signed AVD")
    markers={"rule":"DLPUpgradeRule","rule_number":"+12025550101",
             "label":"DLPUpgradeLabel","label_number":"+12025550102",
             "speed_number":"+12025550103"}
    try:
        print("Upgrade: installing "+("exact delivered private 1.2.1" if old_exact else "rebuilt same-source/signer 1.2.1; not exact delivered bytes"),flush=True)
        d.install(a.old_apk,False)
        d.installed(old["sha256"])
        uid=d.uid()
        d.launch()
        d.grant_initial_roles()
        # Acknowledge the existing notice via ordinary UI before state seeding.
        # No new legal revision is asserted for this private patch.
        d.acknowledge_new_legal_revision()
        d.adb("logcat","-c")
        original=d.vibration()
        chosen=not original
        d.vibration(chosen)
        d.seed_rule(markers["rule"],markers["rule_number"])
        d.seed_label(markers["label"],markers["label_number"])
        d.seed_speed(markers["speed_number"])
        # Positive observation before replacement prevents a default-state
        # coincidence from passing as preservation.
        d.verify_markers(markers,chosen)
        require(d.uid()==uid,"1.2.1 UID changed during seeding")
        print("Upgrade: actual 1.2.1 local UI markers verified; replacing with exact signed 1.2.2",flush=True)
        d.shell("am","force-stop",PKG)
        d.install(a.new_apk,True)
        d.candidate_installed=True
        installed_upgrade=d.installed(new["sha256"])
        require(d.uid()==uid,"UID changed on higher-version replacement")
        d.assert_roles()
        d.require_no_legal_prompt()
        d.verify_markers(markers,chosen)
        print("Upgrade: real higher-version install, role and four UI data markers passed",flush=True)
        d.shell("am","force-stop",PKG)
        d.install(a.new_apk,True)
        installed_reinstall=d.installed(new["sha256"])
        require(d.uid()==uid,"UID changed on same-version replacement")
        d.require_no_legal_prompt()
        d.verify_markers(markers,chosen)
        print("Upgrade: actual same-version signed reinstall preserved markers",flush=True)
        d.shell("am","force-stop",PKG)
        d.wrong_install(a.wrong_apk)
        installed_rejection=d.installed(new["sha256"])
        require(d.uid()==uid,"UID changed after wrong-signature rejection")
        d.require_no_legal_prompt()
        d.verify_markers(markers,chosen)
        print("Upgrade: wrong signer rejected; exact installed APK and all markers retained",flush=True)
        d.shell("am","force-stop",PKG)
        down=d.adb("install","-r",str(a.old_apk),timeout=240,ok=False)
        require(down.returncode!=0 and "INSTALL_FAILED_VERSION_DOWNGRADE" in down.stdout+down.stderr,"old lower version must be rejected without downgrade override")
        installed_downgrade=d.installed(new["sha256"])
        require(d.uid()==uid,"UID after downgrade rejection")
        d.require_no_legal_prompt()
        d.verify_markers(markers,chosen)
        print("Upgrade: lower version rejected; exact candidate and markers retained",flush=True)
        for apk,row in ((a.old_apk,old),(a.new_apk,new),(a.wrong_apk,wrong)):
            require(row=={"size":apk.stat().st_size,"sha256":sha(apk)},"APK file changed during runtime")
        data={"schema":"darkline-owner122-private-signed-upgrade-v1","api":a.api,
              "source_commit":a.source_commit,"certificate_sha256":CERT,"application_id":PKG,
              "old_version":OLD_VERSION,"old_version_code":OLD_VERSION_CODE,"old_apk":old,"new_version":VERSION,
              "new_version_code":VERSION_CODE,"new_abi":"universal","new_apk":new,
              "old_private_receipt_exact_installed":old_exact,"old_rebuilt_same_source_signer_installed":not old_exact,
              "exact_byte_upgrade_verified":old_exact,"signed_higher_version_upgrade_verified":True,
              "upgrade_evidence_scope":"exact_delivered_1.2.1" if old_exact else "rebuilt_same_source_same_signer_only",
              "original_old_delivered_apk":original["signed_apk"],
              "uid_retained":True,"dialer_and_screening_role_retained":True,"uninstall_or_clear_used":False,
              "ui_markers_seeded_and_verified_before_upgrade":True,
              "ui_markers_preserved":["vibration preference","encrypted screening rule",
                                      "encrypted local caller label","encrypted speed dial"],
              "ui_markers_verified_after_upgrade_reinstall_wrong_signer":True,
              "same_version_signed_reinstall_verified":True,"wrong_signature_same_version_rejected":True,
              "actual_old_legal_revision_acknowledged_before_upgrade":True,"actual_existing_legal_acknowledgement_preserved_on_upgrade":True,"same_version_reinstall_legal_notice_not_repeated":True,
              "diagnostic_report_sent_or_consent_granted_in_signed_probe":False,
              "wrong_signature_certificate_sha256":wrong_cert,
              "installed_sha256_after_upgrade":installed_upgrade,
              "installed_sha256_after_same_version_reinstall":installed_reinstall,
              "installed_sha256_after_wrong_signer":installed_rejection,
              "version_downgrade_rejected":True,"installed_sha256_after_downgrade":installed_downgrade,
              "built_in_updater_installation_tested":False,"physical_device_runtime_verified":False,
              "real_calls_made":False,"private_credentials_accessed":False,
              "public_release_approved":False,"publication_authorized":False}
        with a.output.open("x",encoding="utf-8") as f:
            json.dump(data,f,indent=2);f.write("\n")
    finally:
        d.cleanup_dump()

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--api",choices=("29","37.2"),required=True)
    p.add_argument("--serial",required=True,help="exact single fresh disposable emulator serial")
    for name in ("old-apk","new-apk","wrong-apk","old-receipt","new-receipt","checkout","tools","output"):
        p.add_argument("--"+name,type=Path,required=True)
    p.add_argument("--rebuilt-receipt",type=Path)
    p.add_argument("--allow-rebuilt-old",action="store_true",help="allow separately labeled same-source/signer rebuilt-old evidence; NEVER claim exact delivered old bytes")
    p.add_argument("--source-commit",required=True)
    a=p.parse_args()
    try:
        run(a)
    except (ProbeError, OSError, subprocess.TimeoutExpired, ET.ParseError, KeyError, json.JSONDecodeError) as e:
        print("Higher-version upgrade failed closed:", str(e) if isinstance(e,ProbeError) else type(e).__name__)
        return 1
    return 0

if __name__=="__main__":
    raise SystemExit(main())
