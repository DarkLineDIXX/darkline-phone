#!/usr/bin/env python3
import json
import pathlib
import struct
import tarfile
import tempfile
import unittest
import zipfile
import sdk_reuse as sdk
import verify_abi_apks as apk


class ReuseTests(unittest.TestCase):
    def test_exact_hash(self):
        with tempfile.TemporaryDirectory() as d:
            path=pathlib.Path(d)/"a"
            path.write_bytes(b"reviewed")
            exact={"size":8,"sha256":sdk.sha(b"reviewed")}
            sdk.check_file(path,exact,"fixture")
            path.write_bytes(b"modified")
            with self.assertRaises(ValueError):sdk.check_file(path,exact,"fixture")

    def test_paths(self):
        for n in ("../bad", "/bad", "a/../bad", "a//bad", "a/./bad", "a\\bad"):
            with self.subTest(n=n), self.assertRaises(ValueError):sdk.safe_path(n)

    def test_json_duplicate(self):
        with self.assertRaises(ValueError):sdk.strict_json(b'{"x":1,"x":2}')

    def test_tar_nonregular(self):
        for typ in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.DIRTYPE):
            m=tarfile.TarInfo("app/input");m.type=typ
            with self.assertRaises(ValueError):sdk.safe_tar_member(m)

    def test_manifest(self):
        doc={"schema":"darkline-corresponding-source-inventory-v1","app_commit":sdk.SOURCE,
             "files":[{"path":"app/a.kt","mode":420,"size":1,"sha256":sdk.sha(b"a")}]}
        raw=json.dumps(doc).encode()
        self.assertEqual(set(sdk.manifest_rows(raw,sdk.sha(raw),sdk.SOURCE,1)[0]),{"app/a.kt"})
        with self.assertRaises(ValueError):sdk.manifest_rows(raw,"0"*64,sdk.SOURCE,1)
        doc["files"].append(doc["files"][0])
        raw=json.dumps(doc).encode()
        with self.assertRaises(ValueError):sdk.manifest_rows(raw,sdk.sha(raw),sdk.SOURCE,2)


class SplitTests(unittest.TestCase):
    def meta(self,d):
        out=[]
        for abi in sorted(apk.ABIS):
            name=f"app-{abi}-release-unsigned.apk";(d/name).touch()
            out.append({"filters":[{"filterType":"ABI","value":abi}],"outputFile":name,
                        "versionCode":2,"versionName":"1.1.0"})
        m={"applicationId":apk.PACKAGE,"artifactType":{"type":"APK"},"variantName":"release","elements":out}
        p=d/"output-metadata.json";p.write_text(json.dumps(m))
        return p,m

    def test_metadata_exact_set(self):
        with tempfile.TemporaryDirectory() as raw:
            d=pathlib.Path(raw);p,m=self.meta(d)
            self.assertEqual(set(apk.parse_metadata(p)), apk.ABIS)
            (d/"universal.apk").touch()
            with self.assertRaises(ValueError):apk.parse_metadata(p)

    def test_metadata_duplicate_abi_or_version(self):
        with tempfile.TemporaryDirectory() as raw:
            d=pathlib.Path(raw);p,m=self.meta(d)
            m["elements"][1]["filters"]=m["elements"][0]["filters"];p.write_text(json.dumps(m))
            with self.assertRaises(ValueError):apk.parse_metadata(p)
        with tempfile.TemporaryDirectory() as raw:
            d=pathlib.Path(raw);p,m=self.meta(d)
            m["elements"][0]["versionCode"]=1;p.write_text(json.dumps(m))
            with self.assertRaises(ValueError):apk.parse_metadata(p)

    def test_badging(self):
        text="package: name='com.darkline.phone' versionCode='2' versionName='1.1.0'\nminSdkVersion:'29'\nnative-code: 'arm64-v8a'\n"
        self.assertEqual(apk.parse_badging(text,"arm64-v8a")["version_code"],2)
        for altered in (text.replace("versionCode='2'","versionCode='1'"),text.replace("native-code: 'arm64-v8a'","native-code: 'arm64-v8a' 'x86'"),text+"sdkVersion:'29'\n",text.replace("package: ","package: split='config.arm64' "),text+"uses-split: 'base'\n"):
            with self.assertRaises(ValueError):apk.parse_badging(altered,"arm64-v8a")

    @staticmethod
    def elf(abi):
        cls,machine=apk.MACHINES[abi]
        a=bytearray(64);a[:4]=b"\x7fELF";a[4:7]=bytes([cls,1,1])
        struct.pack_into("<H",a,18,machine)
        return bytes(a)

    def payload(self,path,abi,extra=None,wrong=False):
        expected={}
        with zipfile.ZipFile(path,"w") as z:
            for i in range(10):
                name=f"lib/{abi}/lib{i}.so";raw=self.elf("x86") if wrong else self.elf(abi)
                z.writestr(name,raw);expected[name]={"size":len(raw),"sha256":sdk.sha(raw)}
            for n in ("AndroidManifest.xml","classes.dex","resources.arsc","assets/org.linphone.core/share/belr/grammars/sip_grammar.belr"):
                z.writestr(n,b"synthetic fixture")
            if extra:z.writestr(extra,b"unexpected")
        return expected

    def test_exact_native_payload(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"a.apk";r=self.payload(p,"arm64-v8a")
            rows,native,common=apk.apk_payload(p,"arm64-v8a",r)
            self.assertEqual(r,native);self.assertIn("classes.dex",common)
            r[next(iter(r))]["sha256"]="0"*64
            with self.assertRaises(ValueError):apk.apk_payload(p,"arm64-v8a",r)

    def test_other_abi_and_wrong_elf(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"a.apk";r=self.payload(p,"arm64-v8a",extra="lib/x86/libextra.so")
            with self.assertRaises(ValueError):apk.apk_payload(p,"arm64-v8a",r)
            r=self.payload(p,"arm64-v8a",wrong=True)
            with self.assertRaises(ValueError):apk.apk_payload(p,"arm64-v8a",r)

    def test_media_and_traversal_rejected(self):
        for n in ("assets/unknown.mp3","../escape"):
            with tempfile.TemporaryDirectory() as d:
                p=pathlib.Path(d)/"a.apk";r=self.payload(p,"x86",extra=n)
                with self.assertRaises(ValueError):apk.apk_payload(p,"x86",r)


if __name__ == "__main__":
    unittest.main()
