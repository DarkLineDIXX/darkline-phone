#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Scoped real Android instrumentation for a private engineering candidate only.
No carrier calls/SMS, actual device installs, signing or publication. Every selected
method has to finish successfully; the synthetic emulator modem ingress is separate.
"""
import argparse,hashlib,json,os,re,subprocess,tempfile,time
from pathlib import Path
PKG='com.darkline.phone'; RUNNER=PKG+'.test/androidx.test.runner.AndroidJUnitRunner'
BRANCH='refs/heads/verify/1.2.10-diagnostics-matrix-recheck'; BASE='68fe6c6edd3382a782e4e58a00d5f3ae44b1651e'
APK=Path('app/build/outputs/apk/debug/app-debug.apk'); TEST=Path('app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
OUT=Path('verification-1210'); FILE=Path('scripts/release11/owner1210_diagnostics_cases.json')
def need(ok,msg):
    if not ok: raise RuntimeError(msg)
def run(*args,timeout=180,ok=True):
    r=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=timeout)
    if ok and r.returncode: raise RuntimeError(f'Failed: {args[0]} {args[1]}; exit {r.returncode}')
    return r
def sha(p): return {'size':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()}
def read_results(raw,expected):
    text=raw.decode('utf-8','replace');passed=[];failed=[]
    blocks=re.split(r'(?m)^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*\r?\n',text)
    for i in range(0,len(blocks)-1,2):
        part,code=blocks[i],int(blocks[i+1]);cl=re.findall(r'(?m)^INSTRUMENTATION_STATUS: class=(\S+)',part);m=re.findall(r'(?m)^INSTRUMENTATION_STATUS: test=(\S+)',part)
        if cl and m:
            key=f'{cl[-1]}#{m[-1]}'
            if code==0:passed.append(key)
            elif code!=1:failed.append((key,code))
    need(not failed and len(passed)==len(expected) and set(passed)==set(expected) and len(set(passed))==len(passed),f'Expected methods did not all pass: passed={passed}; failed={failed}; expected={expected}')
    need(re.search(rf'(?m)^OK \({len(expected)} tests?\)\s*$',text) is not None and not re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=',text),'Instrumentation did not confirm all selected tests')
    return {'methods':passed,'passed':len(passed)}
def main():
    a=argparse.ArgumentParser();a.add_argument('--api',type=int,required=True,choices=(29,36));a.add_argument('--source',required=True);args=a.parse_args()
    need(os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='DarkLineDIXX/darkline-phone' and os.environ.get('GITHUB_REF')==BRANCH,'exact disposable CI branch')
    need(os.environ.get('GITHUB_SHA')==args.source==run('git','rev-parse','HEAD').stdout.decode().strip(),'exact checked source');run('git','merge-base','--is-ancestor',BASE,args.source);need(run('git','rev-parse','HEAD^').stdout.decode().strip()=='e09b9db0d191241a1adfc06393b7acc0737ae77a','exact production candidate parent');need(not run('git','diff','--name-only','HEAD^','HEAD','--','app/src/main','app/build.gradle.kts').stdout,'production source unchanged')
    devices=[l.split()[0] for l in run('adb','devices').stdout.decode().splitlines() if len(l.split())==2 and l.split()[1]=='device']
    need(len(devices)==1 and re.fullmatch(r'emulator-\d+',devices[0]),'one disposable emulator');serial=devices[0]
    def adb(*a,timeout=120,ok=True):return run('adb','-s',serial,*a,timeout=timeout,ok=ok)
    def shell(*a,timeout=120,ok=True):return adb('shell',*a,timeout=timeout,ok=ok)
    def prop(n):return shell('getprop',n).stdout.decode().strip()
    def disposable():return (prop('ro.kernel.qemu')=='1' or prop('ro.boot.qemu')=='1') and prop('ro.hardware') in ('ranchu','goldfish') and prop('ro.product.cpu.abi')=='x86_64'
    need(disposable() and int(prop('ro.build.version.sdk'))==args.api,'actual synthetic API/hardware')
    need(not shell('pm','path',PKG,ok=False).stdout.strip(),'fresh fixture')
    need(b'Success' in adb('install','-g',str(APK),timeout=240).stdout.splitlines(),'debug app installed')
    need(b'Success' in adb('install','-g','-t',str(TEST),timeout=240).stdout.splitlines(),'test APK installed')
    role_help=shell('cmd','role','help',ok=False).stdout.decode('utf-8','replace')
    def held(role):
        if 'get-role-holders' in role_help:
            r=shell('cmd','role','get-role-holders','--user','0',role,ok=False)
            return r.returncode==0 and PKG in {v.strip() for v in re.split(r'[;\r\n]',r.stdout.decode('utf-8','replace'))}
        r=shell('dumpsys','role',ok=False);user=right=found=own=False
        for line in r.stdout.decode('utf-8','replace').splitlines():
            line=line.strip()
            if re.match(r'^user_id\s*[:=]',line):user=re.sub(r'^user_id\s*[:=]\s*','',line)=='0';right=False
            elif re.match(r'^name\s*[:=]',line):right=user and re.sub(r'^name\s*[:=]\s*','',line)==role;found|=right
            elif re.match(r'^holders\s*[:=]',line) and right:own|=re.sub(r'^holders\s*[:=]\s*','',line)==PKG
        return r.returncode==0 and found and own
    for role in ('android.app.role.DIALER','android.app.role.CALL_SCREENING'):
        for _ in range(3):
            if held(role):break
            try:shell('cmd','role','add-role-holder','--user','0',role,PKG,timeout=18,ok=False)
            except subprocess.TimeoutExpired:pass
            for _ in range(8):
                if held(role):break
                time.sleep(1)
        need(held(role),'actual disposable role ownership '+role)
    for p in ('READ_CONTACTS','WRITE_CONTACTS','READ_CALL_LOG','READ_PHONE_STATE') + (('POST_NOTIFICATIONS',) if args.api>=33 else ()):
        shell('pm','grant',PKG,'android.permission.'+p)
    OUT.mkdir(exist_ok=True);manifest=json.loads(FILE.read_bytes()); suites=manifest['common']+manifest.get('api'+str(args.api),[])
    expected_total=[]; results=[]
    for suite in suites:
        name=suite['name'];expected=suite['methods'];need(expected and len(set(expected))==len(expected) and all('#' in x for x in expected),'exact unique methods')
        shell('am','force-stop',PKG);extra=[]
        for k,v in suite.get('arguments',{}).items():extra+=['-e',k,str(v)]
        r=shell('am','instrument','-w','-r','-e','class',','.join(expected),*extra,RUNNER,timeout=360,ok=False)
        # Preserve bounded synthetic test output (no provider/broad logcat). Test data is
        # fixed fixture only. For failures retain only framework failure names and stack.
        (OUT/f'{args.api}-{name}.txt').write_bytes(r.stdout[:500000])
        try:
            need(r.returncode==0,'instrumentation shell failed'); parsed=read_results(r.stdout,expected)
        except Exception:
            print(r.stdout.decode('utf-8','replace')[-16000:],flush=True);raise
        if suite.get('screenshots'):
            image_dir=OUT/f'{args.api}-{name}-screenshots';image_dir.mkdir()
            for rel in suite['screenshots']:
                need(re.fullmatch(r'cache/[a-zA-Z0-9_-]+/[a-zA-Z0-9_.-]+\.png',rel) is not None,'only explicitly allowlisted synthetic PNG')
                pic=adb('exec-out','run-as',PKG,'cat',rel,ok=False)
                need(pic.returncode==0 and 24<len(pic.stdout)<=10_000_000 and pic.stdout.startswith(b'\x89PNG\r\n\x1a\n'),'actual synthetic renderer PNG')
                (image_dir/Path(rel).name).write_bytes(pic.stdout)
        results.append({'suite':name,**parsed});expected_total+=expected;print(f'{args.api} {name}: {parsed["passed"]}/{len(expected)} actual pass',flush=True)
    # Actual modem incoming+remote cancellation: no carrier or SMS ever involved.
    method='com.darkline.phone.telecom.CallRuntimeRealEmulatorTest#emulatorIncomingBindsAndRemoteCancelClearsNotification';number='2025550100'
    def emu(*xs):
        need(disposable(),'safe emulator modem fixture');r=adb('emu',*xs,timeout=15,ok=False);need(r.returncode==0 and b'OK' in r.stdout.splitlines() and not any(x.startswith(b'KO') for x in r.stdout.splitlines()),'actual emulator command');return r.stdout
    need(number.encode() not in emu('gsm','list'),'synthetic modem initially idle')
    shell('am','force-stop',PKG);shell('settings','get','global','zen_mode');shell('cmd','notification','set_dnd','all',ok=False)
    marker='cache/verify121-gsm-ringing.txt';shell('run-as',PKG,'rm','-f',marker,ok=False);seen=False;started=False;cancelled=False
    with tempfile.TemporaryFile() as out:
        process=subprocess.Popen(['adb','-s',serial,'shell','am','instrument','-w','-r','-e','class',method,RUNNER],stdout=out,stderr=subprocess.STDOUT)
        try:
            time.sleep(5);need(process.poll() is None,'real Telecom fixture waiting');emu('gsm','call',number);started=True
            until=time.monotonic()+35
            while time.monotonic()<until and process.poll() is None:
                m=adb('exec-out','run-as',PKG,'cat',marker,timeout=5,ok=False)
                if m.returncode==0 and m.stdout==b'ringing-and-notification-present\n':seen=True;break
                time.sleep(.5)
            emu('gsm','cancel',number);cancelled=True;rc=process.wait(timeout=65);out.seek(0);raw=out.read();(OUT/f'{args.api}-real-modem.txt').write_bytes(raw[:100000])
            need(rc==0 and seen,'actual framework observed owned ringing notice before cancel');proof=read_results(raw,[method]);need(number.encode() not in emu('gsm','list'),'modem cleanup');results.append({'suite':'real-modem',**proof,'emulator_gsm':True});expected_total.append(method)
        finally:
            if started and not cancelled:adb('emu','gsm','cancel',number,timeout=15,ok=False)
            if process.poll() is None:process.kill();process.wait(timeout=10)
            shell('run-as',PKG,'rm','-f',marker,ok=False)
    if args.api==36:
        active_method='com.darkline.phone.telecom.CallRuntimeActiveWakeEmulatorTest#syntheticIncomingAnswerSleepWakeAndEnd'
        caller='12025550199';need(disposable() and caller.encode() not in emu('gsm','list'),'fresh synthetic active-call fixture')
        # Set only the disposable emulator's insecure test lock screen. Never set,
        # remove or bypass a user credential. The actual test locks and wakes itself.
        shell('locksettings','set-disabled','false');shell('input','keyevent','KEYCODE_WAKEUP');shell('wm','dismiss-keyguard',ok=False)
        shell('input','keyevent','KEYCODE_HOME');shell('cmd','appops','set',PKG,'android:use_full_screen_intent','allow',ok=False)
        shell('am','force-stop',PKG);marker='cache/verify124-active-wake.txt';shell('run-as',PKG,'rm','-f',marker,ok=False)
        ok=False;started=False
        with tempfile.TemporaryFile() as out:
            proc=subprocess.Popen(['adb','-s',serial,'shell','am','instrument','-w','-r','-e','class',active_method,RUNNER],stdout=out,stderr=subprocess.STDOUT)
            try:
                time.sleep(5);need(proc.poll() is None,'active wake test is waiting for synthetic ingress');emu('gsm','call',caller);started=True
                rc=proc.wait(timeout=150);out.seek(0);raw=out.read();(OUT/'36-active-wake.txt').write_bytes(raw[:120000])
                try:
                    need(rc==0,'active wake instrumentation shell failed');proof=read_results(raw,[active_method]);need(caller.encode() not in emu('gsm','list'),'user-style End cleared the synthetic modem call')
                except Exception:
                    print(raw.decode('utf-8','replace')[-12000:],flush=True);raise
                ok=True;results.append({'suite':'real-active-lock-wake-end',**proof,'actual_emulator_modem':True});expected_total.append(active_method)
            finally:
                if started and not ok:adb('emu','gsm','cancel',caller,timeout=15,ok=False)
                if proc.poll() is None:proc.kill();proc.wait(timeout=10)
                shell('run-as',PKG,'rm','-f',marker,ok=False)
                shell('input','keyevent','KEYCODE_WAKEUP',ok=False)
    report={'schema':'darkline-1210-runtime-v1','source_commit':args.source,'api':args.api,'debug_apk':sha(APK),'test_apk':sha(TEST),'methods_passed':len(expected_total),'results':results,'actual_emulator_modem':True,'physical_device_verified':False,'public_release_approved':False}
    (OUT/f'api{args.api}.json').write_text(json.dumps(report,indent=2));print('Actual methods checked:',len(expected_total),'API',args.api,flush=True)
if __name__=='__main__':main()
