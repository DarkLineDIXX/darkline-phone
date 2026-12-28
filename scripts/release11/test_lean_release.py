#!/usr/bin/env python3
import unittest, hashlib, struct
from lean_apk import badging, aligned_elf, require_no_generated_vcs, VERSION, VERSION_CODE
from lean_source import source_subset, allowed, coverage_precheck
from lean_clean import payload_differences
BASIC=f"package: name='com.darkline.phone' versionCode='{VERSION_CODE}' versionName='{VERSION}'\nminSdkVersion:'29'\nnative-code: 'arm64-v8a' 'armeabi-v7a' 'x86' 'x86_64'\n"
class LeanTests(unittest.TestCase):
    def test_universal_package(self):
        self.assertEqual(badging(BASIC)["version_code"],VERSION_CODE)
        for bad in (BASIC.replace(f"versionCode='{VERSION_CODE}'","versionCode='1'"),BASIC.replace("'x86' ",""),BASIC+"sdkVersion:'29'\n",BASIC.replace("package:","package: split='x'")):
            with self.assertRaises(ValueError):badging(bad)
    def test_no_sdk(self):
        self.assertTrue(allowed("androidx.graphics:graphics-path:1.1.0"))
        self.assertFalse(allowed("org.linphone:linphone-sdk:1"))
        self.assertFalse(allowed("com.darkline.thirdparty:linphone:5"))
        self.assertFalse(allowed("com.google.android.gms:play-services:1"))
    def test_complete_bounded_unknown_coordinates(self):
        raw={"components":[{"type":"module","coordinate":"a:b:1","group":"a","name":"b","version":"1"},
                           {"type":"module","coordinate":"x:y:2","group":"x","name":"y","version":"2"}],
             "artifacts":[{"coordinate":"x:y:2","group":"x","name":"y","version":"2","filename":"y-2.jar","sha256":"a"*64,"path":"/private/cache/path"}]}
        old={"components":{"a:b:1":{"artifact_ids":["a:b:1/b-1.jar/"+"b"*64]}},"external_artifacts":{}}
        r=coverage_precheck(raw,old,"f"*40)
        self.assertFalse(r["actual_selected_byte_source_coverage_precheck_passed"])
        self.assertEqual(r["unknown_or_forbidden_selected_coordinates"],["x:y:2"])
        self.assertEqual(r["unknown_selected_artifact_ids"],["x:y:2/y-2.jar/"+"a"*64])
        self.assertEqual(len(r["changed_component_artifact_sets"]),1)
        self.assertNotIn("/private/",str(r))
    def test_vcs_metadata_not_ignored(self):
        require_no_generated_vcs({"classes.dex":{}})
        with self.assertRaises(ValueError):require_no_generated_vcs({"META-INF/version-control-info.textproto":{}})
    def test_exact_clean_payload_difference(self):
        a={"classes.dex":{"size":1,"sha256":"a"*64},"AndroidManifest.xml":{"size":2,"sha256":"b"*64}}
        z=dict(a);z["classes.dex"]={"size":1,"sha256":"c"*64};z["assets/new.bin"]={"size":3,"sha256":"d"*64}
        diff=payload_differences(a,z)
        self.assertEqual(diff["changed_entries_total"],2)
        self.assertFalse(diff["same_dex"]);self.assertFalse(diff["same_runtime_assets"]);self.assertTrue(diff["same_manifest"])
        self.assertEqual(payload_differences(a,a)["changed_entries_total"],0)
    def test_elf_alignment(self):
        r=bytearray(128);r[:7]=b"\x7fELF\x02\x01\x01";struct.pack_into("<H",r,18,183);struct.pack_into("<Q",r,32,64);struct.pack_into("<HH",r,54,56,1);struct.pack_into("<I",r,64,1);struct.pack_into("<Q",r,112,16384)
        aligned_elf(bytes(r),"arm64-v8a")
        struct.pack_into("<Q",r,112,4096)
        with self.assertRaises(ValueError):aligned_elf(bytes(r),"arm64-v8a")
    def test_source_selected_only(self):
        aid="g:a:1/a.jar/"+("a"*64);row={"sha256":"a"*64,"size":7}
        rec={"artifact_id":aid,"artifact_sha256":row["sha256"],"artifact_size":7,"source_family":"org/test","notice_sha256":["b"*64]}
        a={"id":"x","kind":"text","target":"m/a.kt","mode":420,"size":1,"sha256":"c"*64}
        b={"id":"family-y","kind":"text","target":"upstream-family-license-texts/org/test/LICENSE","mode":420,"size":2,"sha256":"d"*64}
        c=dict(b,id="family-other",target="upstream-family-license-texts/retired/sip/LICENSE")
        lock={"artifact_bindings":{aid:{"binary_sha256":row["sha256"],"binary_size":7,"source_ids":["x"]}},"inputs":[a,b,c]}
        bound,selected,expected,records,blocks=source_subset(lock,{"artifact_records":[rec]},{aid:row})
        self.assertEqual({x["id"] for x in selected},{"x","family-y"})
        self.assertEqual(set(expected),{"supplement/m/a.kt","supplement/upstream-family-license-texts/org/test/LICENSE"})
        self.assertEqual(blocks,{"b"*64})
        with self.assertRaises(ValueError):source_subset(lock,{"artifact_records":[rec]},{aid:dict(row,size=8)})
if __name__=="__main__":unittest.main()
