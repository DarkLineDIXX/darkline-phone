#!/usr/bin/env python3
# Actual synthetic audit on hosted CI's disposable emulator. No owner credentials.
import argparse,os,subprocess,time,json,re,hashlib,struct
from pathlib import Path
P='com.darkline.phone'; R=P+'.test/androidx.test.runner.AndroidJUnitRunner'
parser=argparse.ArgumentParser()
parser.add_argument('--theme',required=True,choices=['dark','light','amoled'])
parser.add_argument('--group',required=True,choices=['call-ui','telecom'])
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
# keep default native buffer for reliability; renderer uses exact logical 393×886 dp
sh('wm','size','480x960');sh('wm','density','160')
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
if a.group=='call-ui':
    instrument('com.darkline.phone.telecom.VisualArchiveCallVariantsAndroidTest#actualRendererInteractionArchive',{},['cache/visual-call-variants'],'renderer-interactions')
    instrument('com.darkline.phone.telecom.VisualArchiveCallVariantsAndroidTest#quickReplySheetIsWideAndConfirmationPinnedAtReferenceAndLargeFont',{'darkline_prism_visual':'1'},['cache/prism-ux-evidence'],'renderer-sms')

else:
    # Actual emulator modem, no carrier. No calls may exist before injection.
    sh('locksettings','set-disabled','false')
    sh('input','keyevent','KEYCODE_WAKEUP');sh('wm','dismiss-keyguard',ok=False)
    sh('input','keyevent','KEYCODE_HOME');sh('am','force-stop',P)
    caller='12025550199'
    assert caller.encode() not in adb('emu','gsm','list')
    with (out/'telecom-instrumentation.txt').open('wb') as result:
        proc=subprocess.Popen(['adb','-s',devices[0],'shell','am','instrument','-w','-r','-e','class',
            'com.darkline.phone.telecom.VisualArchiveRealCallAndroidTest#syntheticIncomingAnswerSleepWakeAndEnd',R],stdout=result,stderr=subprocess.STDOUT)
        try:
            time.sleep(5);assert proc.poll() is None
            assert b'OK' in adb('emu','gsm','call',caller)
            proc.wait(timeout=180)
        finally:
            adb('emu','gsm','cancel',caller,ok=False)
            if proc.poll() is None:proc.kill();proc.wait()
            sh('input','keyevent','KEYCODE_WAKEUP',ok=False)
    collect('cache/visual-telecom',out/'actual-telecom')

pngs=list(out.rglob('*.png'))
assert pngs, 'no real screenshot output'
print('Screenshot count:',len(pngs),flush=True)
