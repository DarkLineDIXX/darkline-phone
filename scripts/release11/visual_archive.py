#!/usr/bin/env python3
# Actual synthetic audit on hosted CI's disposable emulator. No owner credentials.
import argparse,os,subprocess,time,json,re,hashlib,struct
from pathlib import Path
P='com.darkline.phone'; R=P+'.test/androidx.test.runner.AndroidJUnitRunner'
parser=argparse.ArgumentParser()
parser.add_argument('--theme',required=True,choices=['dark','light','amoled'])
parser.add_argument('--group',required=True,choices=['core','settings','lab','supplemental'])
a=parser.parse_args()
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='DarkLineDIXX/darkline-phone' and os.environ.get('GITHUB_REF','').startswith('refs/heads/verify/visual-archive-')
def cmd(*args,timeout=120,ok=True):
    r=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=timeout)
    if ok and r.returncode: raise RuntimeError(str(args[:3])+': '+r.stdout.decode(errors='replace')[-3000:])
    return r.stdout
devices=[l.split()[0] for l in cmd('adb','devices').decode().splitlines() if re.fullmatch(r'emulator-\d+\s+device',l)]
assert len(devices)==1
def adb(*x,**kw):return cmd('adb','-s',devices[0],*x,**kw)
def sh(*x,**kw):return adb('shell',*x,**kw)
assert sh('getprop','ro.hardware').strip() in (b'ranchu',b'goldfish')
assert sh('getprop','ro.build.version.sdk').strip()==b'36'
assert b'package:' not in sh('pm','path',P,ok=False)
# Explicit project expectation 393×886 dp; screenshot actual dimensions documented.
sh('wm','size','1080x2436');sh('wm','density','440')
sh('settings','put','system','font_scale','1.15')
sh('settings','put','system','screen_off_timeout','1800000')
sh('input','keyevent','KEYCODE_WAKEUP');sh('wm','dismiss-keyguard',ok=False)
assert b'Success' in adb('install','-g','app/build/outputs/apk/debug/app-debug.apk',timeout=240)
assert b'Success' in adb('install','-g','-t','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',timeout=240)
sh('cmd','locale','set-app-locales',P,'--user','0','--locales','ru-RU',ok=False)
for role in ('android.app.role.DIALER','android.app.role.CALL_SCREENING'):
    sh('cmd','role','add-role-holder','--user','0',role,P,ok=False)
for p in ('READ_CONTACTS','WRITE_CONTACTS','READ_CALL_LOG','WRITE_CALL_LOG','READ_PHONE_STATE','CALL_PHONE','POST_NOTIFICATIONS'):
    sh('pm','grant',P,'android.permission.'+p,ok=False)
sh('cmd','appops','set',P,'android:use_full_screen_intent','allow',ok=False)
time.sleep(3)
out=Path('visual-archive-output')/a.theme/a.group;out.mkdir(parents=True,exist_ok=True)
meta={'source':cmd('git','rev-parse','HEAD').decode().strip(),'group':a.group,'theme':a.theme,'api':36,'size':sh('wm','size').decode().strip(),'density':sh('wm','density').decode().strip(),'font_scale':sh('settings','get','system','font_scale').decode().strip(),'locale':sh('cmd','locale','get-app-locales',P,'--user','0',ok=False).decode().strip(),'fixtures':'fictional only; no real calls, messages, network lookups or share'}
(out/'environment.json').write_text(json.dumps(meta,ensure_ascii=False,indent=2))
def collect(relative,dest):
    # files only from app-private, explicitly allowlisted visual-test output folders;
    # no databases, shared prefs, real contacts, diagnostics payloads, or screenshots outside this run.
    listed=sh('run-as',P,'ls','-1',relative,ok=False).decode(errors='replace').splitlines()
    dest.mkdir(exist_ok=True)
    for f in listed:
        if not re.fullmatch(r'[a-zA-Z0-9_.-]+\.(png|tsv|txt|json)',f):continue
        body=adb('exec-out','run-as',P,'cat',relative+'/'+f,ok=False)
        if f.endswith('.png'):
            if not body.startswith(b'\x89PNG\r\n\x1a\n') or not 40<len(body)<15_000_000:continue
        elif len(body)>500_000:continue
        (dest/f).write_bytes(body)
def instrument(test,args,folders,label):
    sh('am','force-stop',P,ok=False)
    extra=[]
    for k,v in args.items():extra+=['-e',k,v]
    try: raw=sh('am','instrument','-w','-r','-e','class',test,*extra,R,timeout=1500,ok=False)
    except subprocess.TimeoutExpired: raw=b'Instrumentation timed out; partial observed screenshots collected'
    (out/(label+'-instrumentation.txt')).write_bytes(raw[:200000])
    for rel in folders:collect(rel,out/(label+'-'+Path(rel).name))
    print(label,raw.decode(errors='replace')[-700:],flush=True)
if a.group!='supplemental':
    instrument('com.darkline.phone.ui.VisualArchiveAndroidTest#captureActualScreens',{'auditTheme':a.theme,'auditGroup':a.group},['cache/visual-archive'],'actual')
else:
    cases=[
      ('com.darkline.phone.telecom.PrismCallUiAndroidTest#syntheticRendererVisualEvidence',{'darkline_prism_visual':'1'},['cache/prism-ux-evidence'],'renderer-call'),
      ('com.darkline.phone.telecom.PrismCallUiAndroidTest#quickReplySheetIsWideAndConfirmationPinnedAtReferenceAndLargeFont',{},['cache/prism-ux-evidence'],'renderer-sms'),
      ('com.darkline.phone.telecom.PrismCallTypographyAndroidTest#actualCallLabelsRemainReadableAcrossThemes',{},['cache/prism-call-type-proof'],'renderer-call-themes'),
      ('com.darkline.phone.contactdetail.ContactPortraitThemeAndroidTest#illustratedPhotoRetainsFaceAndReadableIdentityInThreeThemes',{},['cache/prism-contact-photo-proof-illustrated'],'contact-portrait-themes'),
      ('com.darkline.phone.contactdetail.ContactEditorThemeAndroidTest#editorLabelsAreReadableInLightDarkAndAmoled',{},['cache/prism-contact-theme-proof'],'contact-editor-themes'),
      ('com.darkline.phone.media.NoisePreviewThemeAndroidTest#noiseTextContrastThroughActualLabInAllThemes',{},['cache/prism-noise-theme-proof'],'noise-themes'),
      ('com.darkline.phone.ui.PrismDialpadNativeMatchTest#nativeTenMatchesStayInPlaceWithoutCalling',{},['cache/prism-ux-evidence'],'keypad-match'),
      ('com.darkline.phone.ui.PrismHomeReferenceAndroidTest#captureSameSyntheticHomeStates',{'prism_reference_theme':'dark'},['cache/prism-ux-evidence'],'history-directory-search'),
      ('com.darkline.phone.ui.SettingsCenterAndroidTest#prismSettingsCategoryBadgesAndContrast',{},['cache/prism-u06-evidence'],'settings-themes'),
      ('com.darkline.phone.contactdetail.PrismContactEntryAndroidTest#directoryPortraitPanelCancelAndExactWorkRoute',{},['files/prism-u03'],'contact-entry'),
    ]
    for test,args,folders,label in cases:
        for f in folders:sh('run-as',P,'rm','-rf',f,ok=False) # fixed synthetic screenshot folders only
        instrument(test,args,folders,label)
pngs=list(out.rglob('*.png'))
assert pngs, 'no real screenshot output'
print('Screenshot count:',len(pngs),flush=True)
