#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
import json,os,re,subprocess
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='DarkLineDIXX/darkline-phone' and os.environ.get('GITHUB_REF')=='refs/heads/verify/1.2.4-reply-baseline'
def run(*a,ok=True):return subprocess.run(a,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,check=ok,timeout=300)
s=[x.split()[0] for x in run('adb','devices').stdout.decode().splitlines() if len(x.split())==2 and x.split()[1]=='device'];assert len(s)==1 and re.fullmatch(r'emulator-[0-9]+',s[0])
def adb(*a,ok=True):return run('adb','-s',s[0],*a,ok=ok)
assert adb('shell','getprop','ro.build.version.sdk').stdout.strip()==b'36' and adb('shell','getprop','ro.hardware').stdout.strip() in (b'ranchu',b'goldfish')
assert b'Success' in adb('install','-g','app/build/outputs/apk/debug/app-debug.apk').stdout.splitlines()
assert b'Success' in adb('install','-g','-t','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk').stdout.splitlines()
out=Path('verification-124-before');out.mkdir();z=adb('shell','am','instrument','-w','-r','-e','class','com.darkline.phone.telecom.PrismQuickReplyBaselineCaptureAndroidTest','-e','darkline_prism_visual','1','com.darkline.phone.test/androidx.test.runner.AndroidJUnitRunner',ok=False)
(out/'instrumentation.txt').write_bytes(z.stdout[:200000]);got=[]
for mode in ('selector','preview'):
 for geometry in ('393x886-font1','320x640-font2'):
  name=f'reply-before-{mode}-{geometry}.png';p=adb('exec-out','run-as','com.darkline.phone','cat','cache/prism-ux-evidence/'+name,ok=False)
  if p.returncode==0 and 24<len(p.stdout)<10000000 and p.stdout.startswith(b'\x89PNG\r\n\x1a\n'):
   (out/name).write_bytes(p.stdout);got.append(name)
passed=z.returncode==0 and bool(re.search(rb'(?m)^OK \(2 tests\)\s*$',z.stdout))
(out/'baseline-proof.json').write_text(json.dumps({'production_source':'e9b396c41c039faed0aa1f4ebca5546877eb810f','control_commit':os.environ['GITHUB_SHA'],'synthetic_visual_only':True,'screenshots':got,'test_passed':passed},indent=2));print('Observed baseline images:',got,'capture methods passed:',passed);print(z.stdout.decode('utf-8','replace')[-4000:]);assert got, 'No real baseline screenshots captured'
