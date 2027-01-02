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
    require(os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='DarkLineDIXX/darkline-phone' and os.environ.get('GITHUB_REF')=='refs/heads/verify/1.2.10-diagnostics-process-recheck','isolated CI only')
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
    shell('am','start','-W','-n',PKG+'/.ui.MainActivity')
    for _ in range(15):
        if shell('pidof',PKG,ok=False).stdout.strip():break
        time.sleep(.5)
    else:raise RuntimeError('actual launcher process missing')
    # am crash is an Android framework command, targeting only our synthetic disposable app.
    shell('am','crash',PKG)
    for _ in range(30):
        marker=adb('exec-out','run-as',PKG,'cat','files/diagnostic-crash-v1.json',ok=False)
        # exec-out can return text such as "No such file" with status 0;
        # wait for a valid atomic JSON marker, never accept a transient result.
        if marker.returncode==0 and 0<len(marker.stdout)<=98304 and marker.stdout.lstrip().startswith(b'{'):
            try: data=json.loads(marker.stdout)
            except json.JSONDecodeError:
                time.sleep(.5); continue
            require('failures' in data and data['failures'] and any(e['event']=='CRASH' for e in data['events']),'actual fatal marker')
            break
        time.sleep(.5)
    else:raise RuntimeError('actual fatal marker unavailable')
    shell('am','force-stop',PKG)
    instrument('recoverFatalMarkerAndInspectExport')
    out=Path('verification-1210-process');out.mkdir(exist_ok=True)
    (out/f'api{a.api}.json').write_text(json.dumps({'schema':'darkline-1210-process-v1','candidate':BASE,'control':os.environ['GITHUB_SHA'],'api':a.api,'methods':passed,'actual_process_restart':True,'actual_framework_fatal':True,'exact_reviewed_export':True,'physical_device_verified':False},indent=2))
    print('All 4 actual Android process recovery methods passed, including framework-induced crash.')
if __name__=='__main__': main()
