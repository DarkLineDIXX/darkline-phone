#!/usr/bin/env python3
"""Current universal APK payload/manifest/native proof; no SIP SDK or split output."""
import argparse, hashlib, json, re, struct, subprocess, zipfile, stat
from pathlib import Path, PurePosixPath
import sdk_reuse as history
from verify_abi_apks import load_toolchain, safe_name, elf_identity, PACKAGE, MAX_APK
from release_profile import VERSION, VERSION_CODE
ABIS=history.ABIS
GRAPHICS="libandroidx.graphics.path.so"
FORBIDDEN=(b"Lorg/linphone/", b"Lcom/darkline/phone/sip/")
def need(ok,message):
    if not ok:raise ValueError(message)

def metadata(path):
    d=history.strict_json(path.read_bytes())
    need(d.get("applicationId")==PACKAGE and d.get("variantName")=="release" and d.get("artifactType",{}).get("type")=="APK","exact AGP universal release metadata")
    e=d.get("elements")
    need(type(e) is list and len(e)==1,"exact single universal APK")
    r=e[0]
    need(r.get("versionCode")==VERSION_CODE and r.get("versionName")==VERSION and r.get("filters")==[] and
         re.fullmatch(r"[A-Za-z0-9._-]+\.apk",r.get("outputFile","")),"standalone non-split version metadata")
    p=path.parent/r["outputFile"]
    need(p.is_file() and not p.is_symlink() and set(path.parent.glob("*.apk"))=={p},"exact one actual output")
    return p

def badging(text):
    fields={};lines=text.splitlines();pkg=[x for x in lines if x.startswith("package:")]
    need(len(pkg)==1,"exact package badging")
    for k,v in re.findall(r"([A-Za-z][A-Za-z0-9]*)='([^']*)'",pkg[0]):
        need(k not in fields,"duplicate manifest field");fields[k]=v
    need({k:fields.get(k) for k in ("name","versionCode","versionName")}==
         {"name":PACKAGE,"versionCode":str(VERSION_CODE),"versionName":VERSION},"exact package/version")
    need(not fields.get("split") and not any(l.startswith("uses-split:") for l in lines),"universal standalone APK required")
    mins=[l for l in lines if re.match(r"^(?:minSdkVersion|sdkVersion)\s*:",l)]
    need(len(mins)==1 and re.fullmatch(r"(?:minSdkVersion|sdkVersion):'29'",mins[0]),"actual minSDK29")
    native=[l for l in lines if l.startswith("native-code:")]
    need(len(native)==1 and set(re.findall(r"'([^']*)'",native[0]))==ABIS and len(re.findall(r"'([^']*)'",native[0]))==4,"four ABI support in one APK")
    result={"application_id":PACKAGE,"version_code":VERSION_CODE,"version":VERSION,"min_sdk":29,"abis":sorted(ABIS)}
    if VERSION in ("1.1.2","1.2.0"):
        permissions={m[1] for l in lines if (m:=re.match(r"^\s*uses-permission(?:-sdk-\d+)?:\s+name=[\x27\x22]([^\x27\x22]+)[\x27\x22]",l))}
        need({"android.permission.NFC","android.permission.RECORD_AUDIO"}<=permissions and not permissions&{"android.permission.CAPTURE_AUDIO_OUTPUT","android.permission.FOREGROUND_SERVICE_MICROPHONE","android.permission.READ_SMS","android.permission.SEND_SMS"},"actual APK scoped NFC and local microphone permissions")
        optional={m[1] for l in lines if (m:=re.match(r"^\s*uses-feature-not-required:\s+name=[\x27\x22]([^\x27\x22]+)[\x27\x22]",l))}
        required={m[1] for l in lines if (m:=re.match(r"^\s*uses-feature:\s+name=[\x27\x22]([^\x27\x22]+)[\x27\x22]",l))}
        features={"android.hardware.nfc","android.hardware.nfc.hce"}
        if not (features<=optional and not features&required):
            print("Scoped NFC/HCE actual badging: optional",sorted(features&optional),"required",sorted(features&required),flush=True)
        need(features<=optional and not features&required,"actual APK optional NFC/HCE")
        result["actual_optional_nfc_hce_and_scoped_microphone_permissions_verified"]=True
    return result

def aligned_elf(raw,abi):
    elf_identity(raw,abi)
    cls=raw[4]
    off,ents,count=(struct.unpack_from("<I",raw,28)[0],*struct.unpack_from("<HH",raw,42)) if cls==1 else (struct.unpack_from("<Q",raw,32)[0],*struct.unpack_from("<HH",raw,54))
    need(0<count<=128 and ents>=(32 if cls==1 else 56) and off+ents*count<=len(raw),"bounded ELF program headers")
    loads=0
    for i in range(count):
        base=off+i*ents
        if struct.unpack_from("<I",raw,base)[0]!=1:continue
        loads+=1
        if cls==1:p_off,p_vaddr=struct.unpack_from("<II",raw,base+4);align=struct.unpack_from("<I",raw,base+28)[0]
        else:p_off,p_vaddr=struct.unpack_from("<QQ",raw,base+8);align=struct.unpack_from("<Q",raw,base+48)[0]
        if cls==2:need(align>=16384 and (p_off-p_vaddr)%16384==0,"64-bit PT_LOAD not 16KiB compatible")
    need(loads>0,"missing ELF load segments")

def payload(path,expected_native=None,require_universal=True):
    start=history.row(path);need(0<start["size"]<=MAX_APK,"lean APK exceeds updater bound")
    rows={};native={};seen=set();expanded=0
    with zipfile.ZipFile(path) as z:
        for e in z.infolist():
            n=e.filename;safe_name(n)
            need(n not in seen and not e.flag_bits&1 and not stat.S_ISLNK(e.external_attr>>16),"duplicate/encrypted/symlink APK entry")
            seen.add(n)
            if e.is_dir():continue
            expanded+=e.file_size;need(expanded<=500_000_000 and e.file_size<=220_000_000,"APK expansion bound")
            need(not n.startswith("assets/org.linphone") and "linphone" not in PurePosixPath(n).name.lower(),"forbidden SIP SDK asset")
            if n.startswith("lib/"):
                p=PurePosixPath(n);need(len(p.parts)==3 and p.parts[1] in ABIS and p.name==GRAPHICS and e.file_size<=2_000_000,"only reviewed graphics native library permitted")
                raw=z.read(e);aligned_elf(raw,p.parts[1]);native[n]={"size":len(raw),"sha256":history.sha(raw)}
                rows[n]=native[n]
            elif n.endswith(".so"):
                raise ValueError("unexpected native path")
            elif re.fullmatch(r"classes(?:[0-9]+)?\.dex",n):
                raw=z.read(e);need(not any(v in raw for v in FORBIDDEN),"SIP package/class references in DEX");rows[n]={"size":len(raw),"sha256":history.sha(raw)}
            else:
                h=hashlib.sha256();total=0
                with z.open(e) as f:
                    while b:=f.read(1024*1024):h.update(b);total+=len(b)
                need(total==e.file_size,"APK expanded byte count");rows[n]={"size":total,"sha256":h.hexdigest()}
    need({"AndroidManifest.xml","classes.dex","resources.arsc"}<=set(rows),"actual complete app")
    if require_universal:need(set(native)=={"lib/"+x+"/"+GRAPHICS for x in ABIS},"exact remaining four graphics ABI entries required")
    if expected_native is not None:need(native==expected_native,"current APK native origin bytes differ")
    need(history.row(path)==start,"APK changed during inspection")
    return start,rows,native

def require_no_generated_vcs(rows):
    need("META-INF/version-control-info.textproto" not in rows,
         "AGP optional VCS metadata must be absent from reproducible release payload")

def verify(meta,tools,checkout,commit,origin,signed=None):
    need(re.fullmatch(r"[0-9a-f]{40}",commit),"exact current app source")
    unsigned=metadata(meta)
    t=load_toolchain(checkout)
    m=badging(t.tool_output("actual universal APK badging",[tools/"aapt2","dump","badging",unsigned]))
    u,rows,native=payload(unsigned,origin)
    require_no_generated_vcs(rows)
    result={"schema":"darkline-1.1-universal-apk-verification-v1","source_commit":commit,**m,"unsigned":u,
            "native":native,"generated_vcs_metadata_absent":True,"no_sip_sdk_runtime":True,"exact_reviewed_native_origins":origin is not None,
            "payload_manifest_sha256":history.sha(json.dumps(rows,sort_keys=True,separators=(",",":")).encode()),
            "all_signed_static_verified":False,"physical_device_runtime_verified":False,"public_release_approved":False}
    if signed is not None:
        need(origin is not None,"signed proof requires actual source origin")
        need(badging(t.tool_output("signed universal APK badging",[tools/"aapt2","dump","badging",signed]))==m,"signed manifest changed")
        s,srows,snative=payload(signed,origin)
        require_no_generated_vcs(srows)
        need(srows==rows and snative==native,"signed ZIP payload differs")
        v3=t.parse_verification(t.tool_output("actual v3 signature",[tools/"apksigner","verify","--verbose","--print-certs",signed]),3)
        v2=t.parse_verification(t.tool_output("actual v2 block",[tools/"apksigner","verify","--min-sdk-version","24","--max-sdk-version","27","--verbose","--print-certs",signed]),2)
        need(v3==v2==history.CERTIFICATE,"exact owner signing cert")
        t.tool_output("16 KiB ZIP alignment",[tools/"zipalign","-c","-P","16","4",signed])
        result.update(signed=s,certificate_sha256=v3,v2=True,v3=True,zipalign_16k=True,equal_unsigned_zip_payload=True,all_signed_static_verified=True,api24_27_runtime_verified=False)
    return result

if __name__=="__main__":
    a=argparse.ArgumentParser(description=__doc__)
    for p in ("metadata","tools","checkout","output"):a.add_argument("--"+p,type=Path,required=True)
    a.add_argument("--source",required=True);a.add_argument("--native-origin",type=Path);a.add_argument("--signed",type=Path)
    x=a.parse_args();expected=history.strict_json(x.native_origin.read_bytes())["native_origins"] if x.native_origin else None
    result=verify(x.metadata,x.tools,x.checkout,x.source,expected,x.signed)
    with x.output.open("x",encoding="utf-8") as f:json.dump(result,f,sort_keys=True,indent=2);f.write("\n")
    print("Actual universal APK bytes and native architecture verified:",result["unsigned"]["size"],"signed:",result["all_signed_static_verified"])
