#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Synthetic process-death and Android fatal-crash test; no user device or production data."""
import argparse,json,os,re,subprocess,time
from pathlib import Path
from owner1210_verifier_runtime import read_results
PKG='com.darkline.phone'
BASE='e09b9db0d191241a1adfc06393b7acc0737ae77a'
CLASS=PKG+'.diagnostics.DiagnosticProcessRecoveryAndroidTest'
def require(condition, msg):
    if not condition: raise RuntimeError(msg)
def run(*a,timeout=100,ok=True):
    r=subprocess.run(a,capture_output=True,timeout=timeout)
    if ok: require(r.returncode==0,'synthetic command failed '+a[0])
    return r
def main():
    p=argparse.ArgumentParser();p.add_argument('--api',type=int,required=True,choices=[29,36]);a=p.parse_args()
    require(os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='DarkLineDIXX/darkline-phone' and os.environ.get('GITHUB_REF')=='refs/heads/verify/1.2.10-diagnostics-fatal-recheck','isolated CI only')
    require(run('git','rev-parse','HEAD^').stdout.decode().strip()==BASE,'exact candidate parent')
    require(run('git','diff','--name-only',BASE,'HEAD','--','app/src/main','app/build.gradle.kts').stdout==b'','production source unchanged')
    entries=[l.split() for l in run('adb','devices').stdout.decode().splitlines() if len(l.split())==2 and l.split()[1]=='device']
    require(len(entries)==1 and re.fullmatch(r'emulator-\d+',entries[0][0]),'one emulator')
    serial=entries[0][0]
    def adb(*a,**kw): return run('adb','-s',serial,*a,**kw)
    def shell(*a,**kw): return adb('shell',*a,**kw)
    def prop(key): return shell('getprop',key).stdout.decode().strip()
    require((prop('ro.kernel.qemu')=='1' or prop('ro.boot.qemu')=='1') and prop('ro.hardware') in ('ranchu','goldfish') and prop('ro.product.cpu.abi')=='x86_64' and int(prop('ro.build.version.sdk'))==a.api,'exact disposable API')
    require(not shell('pm','path',PKG,ok=False).stdout.strip(),'fresh fixture')
    require(b'Success' in adb('install','-g','app/build/outputs/apk/debug/app-debug.apk',timeout=180).stdout.splitlines(),'app installed')
    require(b'Success' in adb('install','-g','-t','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',timeout=180).stdout.splitlines(),'test app installed')
    passed=[]
    def instrument(name):
        method=CLASS+'#'+name
        result=shell('am','instrument','-w','-r','-e','class',method,PKG+'.test/androidx.test.runner.AndroidJUnitRunner',timeout=180,ok=False)
        require(result.returncode==0,'instrumentation shell failed')
        try: read_results(result.stdout,[method])
        except Exception:
            # Test app and fixtures contain only synthetic examples; capture a bounded
            # assertion stack, not raw OS logcat, account records or file contents.
            print(result.stdout.decode('utf-8','replace')[-6000:],flush=True)
            raise
        passed.append(name); print('Verified synthetic method '+name,flush=True)
    instrument('armJournalAndWaitForAtomicCheckpoint')
    # Confirm exact expected marker fields from the committed synthetic checkpoint,
    # not arbitrary preferences or content, before asking Android to terminate.
    prior=adb('exec-out','run-as',PKG,'cat','no_backup/diagnostic-journal-v1.json',ok=False).stdout
    data=json.loads(prior); expected=[e for e in data['events'] if e['event'] in ('UI_QUICK_FAILURE','CONTACT_SAVE')]
    print('Synthetic checkpoint: '+str([(e['event'],e.get('failure',{}).get('kind')) for e in expected]),flush=True)
    require(any(e['event']=='UI_QUICK_FAILURE' for e in expected) and any(e['event']=='CONTACT_SAVE' and e.get('failure',{}).get('kind')=='VerifyError' for e in expected),'exact checkpoint before process stop')
    shell('am','force-stop',PKG)
    for _ in range(20):
        if not shell('pidof',PKG,ok=False).stdout.strip():break
        time.sleep(.2)
    else:raise RuntimeError('previous disposable process did not stop')
    instrument('recoverPriorProcessAndDisable')
    instrument('armFatalCapture')
    shell('am','force-stop',PKG)
    start=shell('am','start','-W','-n',PKG+'/.ui.MainActivity')
    require(re.search(rb'(?m)^Status:\s*ok\s*$',start.stdout) is not None,'actual launcher start accepted')
    for _ in range(30):
        raw=shell('pidof',PKG,ok=False).stdout.strip()
        status=shell('dumpsys','activity','activities').stdout
        if re.fullmatch(rb'[0-9]+',raw) and re.search(rb'(?m)^[^\n]*(?:mResumedActivity|topResumedActivity|ResumedActivity)[^\n]*com\.darkline\.phone/\.ui\.MainActivity',status):
            pid=raw.decode(); break
        time.sleep(.5)
    else:raise RuntimeError('actual resumed launcher process missing')
    # Ensure both capture opt-in and the current production startup checkpoint are
    # present on disk in the exact disposable target before asking Android to crash.
    pref=adb('exec-out','run-as',PKG,'cat','shared_prefs/darkline_diagnostics.xml',ok=False).stdout
    import xml.etree.ElementTree as ET
    require(ET.fromstring(pref).find("./boolean[@name='crash_prompt']").get('value')=='true','fatal capture opt-in persisted')
    for _ in range(30):
        prior=adb('exec-out','run-as',PKG,'cat','no_backup/diagnostic-journal-v1.json',ok=False).stdout
        try:
            checkpoint=json.loads(prior)
            if any(x['event']=='MAIN_STARTUP' and x.get('stage')=='CONTENT' and x.get('outcome')=='OK' for x in checkpoint['events']):
                break
        except (ValueError, KeyError, TypeError): pass
        time.sleep(.5)
    else:raise RuntimeError('current production startup checkpoint unavailable')
    print('Confirmed opt-in and current launcher checkpoint before actual framework crash.',flush=True)
    # am crash accepts an explicit PID only after proving this PID is the target
    # disposable app, avoiding package-name lookup ambiguity on older Android.
    require(shell('pidof',PKG).stdout.strip().decode()==pid,'target process changed')
    crashed=shell('am','crash',pid,ok=False)
    require(crashed.returncode==0 and not re.search(rb'(?i)error:|exception:|no process|unknown command',crashed.stdout+crashed.stderr),'framework crash command rejected')
    markerdata=None; terminated=False
    for _ in range(40):
        active=shell('pidof',PKG,ok=False).stdout.strip()
        terminated|=active!=pid.encode()
        marker=adb('exec-out','run-as',PKG,'cat','files/diagnostic-crash-v1.json',ok=False)
        if marker.returncode==0 and 0<len(marker.stdout)<=98304 and marker.stdout.lstrip().startswith(b'{'):
            try: data=json.loads(marker.stdout)
            except json.JSONDecodeError:
                time.sleep(.5); continue
            require('failures' in data and data['failures'] and any(e['event']=='CRASH' for e in data['events']),'actual fatal marker')
            markerdata=data
        if terminated and markerdata is not None: break
        time.sleep(.5)
    else:
        # Own fixture crash buffer only; emit category and death confirmation,
        # never the exception messages, thread names, full logcat or PID.
        buffer=adb('logcat','-b','crash','-d','-t','150',ok=False).stdout.decode('utf-8','replace')
        observed='none'
        for line in buffer.splitlines():
            match=re.search(r'Process: com\.darkline\.phone, PID: ([0-9]+)',line)
            if match and match[1]==pid:
                observed='own framework fatal recorded';break
        print('Disposable fatal observation: terminated='+str(terminated)+'; crash_buffer='+observed,flush=True)
        raise RuntimeError('actual fatal marker unavailable or target process survived')
    print('Verified framework-induced app process death and sanitized crash marker.',flush=True)
    shell('am','force-stop',PKG)
    instrument('recoverFatalMarkerAndInspectExport')
    out=Path('verification-1210-process');out.mkdir(exist_ok=True)
    (out/f'api{a.api}.json').write_text(json.dumps({'schema':'darkline-1210-process-v1','candidate':BASE,'control':os.environ['GITHUB_SHA'],'api':a.api,'methods':passed,'actual_process_restart':True,'actual_framework_fatal':True,'exact_reviewed_export':True,'physical_device_verified':False},indent=2))
    print('All 4 actual Android process recovery methods passed, including framework-induced crash.')
if __name__=='__main__': main()
