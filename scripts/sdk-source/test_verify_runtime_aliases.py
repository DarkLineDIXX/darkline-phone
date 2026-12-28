#!/usr/bin/env python3
import hashlib, importlib.util, io, json, pathlib, tempfile, unittest, zipfile

P=pathlib.Path(__file__).with_name("verify-runtime-aliases.py")
spec=importlib.util.spec_from_file_location("aliases",P)
M=importlib.util.module_from_spec(spec);spec.loader.exec_module(M)

def jar(rows):
    b=io.BytesIO()
    with zipfile.ZipFile(b,"w") as z:
        for n,v in rows.items():z.writestr(n,v)
    return b.getvalue()
def sha(b):return hashlib.sha256(b).hexdigest()
class AliasProofTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.root=pathlib.Path(self.tmp.name).resolve()
    def tearDown(self):self.tmp.cleanup()
    def put(self,name,b):
        p=self.root/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b);return p
    def test_exact_empty_aar(self):
        p=self.put("a.aar",jar({
            "classes.jar":jar({"META-INF/MANIFEST.MF":b"Manifest-Version: 1.0\r\n\r\n"}),
            "AndroidManifest.xml":b'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="test.alias"><uses-sdk android:minSdkVersion="29"/></manifest>',
            "R.txt":b"\n","public.txt":b"", "proguard.txt":b"# no rules\n",
            "META-INF/com/android/build/gradle/aar-metadata.properties":b"aarFormatVersion=1.0\n",
            "META-INF/androidx.test_alias.version":b"1.0.0\n"}))
        r=M.inspect_artifact(p)
        self.assertTrue(r["own_runtime_payload_empty"])
        self.assertEqual(r["nested_jars"][0]["class_count"],0)
        self.assertEqual(len(r["metadata_entries"]),7)
    def test_outer_and_nested_classes_and_assets(self):
        fake=b"\xca\xfe\xba\xbe\0\0\0\x34"
        p=self.put("a.aar",jar({"outer/Some.class":fake,"classes.jar":jar({"a.class":fake}),
                              "libs/sub.jar":jar({"b.class":fake}),"res/values/x.xml":b"<resources/>",
                              "assets/anything":b"x","classes.dex":b"x","jni/x86/libx.so":b"x"}))
        r=M.inspect_artifact(p);self.assertFalse(r["own_runtime_payload_empty"])
        self.assertEqual((r["outer_classes"],r["nested_classes"],r["resource_entries"],r["asset_entries"],r["dex_entries"],r["native_entries"]),(1,2,1,1,1,1))
    def test_nonempty_rules_resource_symbols_unknown_metadata(self):
        p=self.put("a.aar",jar({"R.txt":b"int id foo 0x1","proguard.txt":b"-keep class Foo",
                              "classes.jar":jar({"META-INF/x.kotlin_module":b"unknown"})}))
        r=M.inspect_artifact(p);self.assertFalse(r["own_runtime_payload_empty"]);self.assertEqual(r["unclassified_entries"],3)
    def test_manifest_permission_not_alias(self):
        p=self.put("a.aar",jar({"AndroidManifest.xml":b'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="test"><uses-permission android:name="android.permission.INTERNET"/></manifest>'}))
        self.assertFalse(M.inspect_artifact(p)["own_runtime_payload_empty"])
    def test_unsafe_archive_and_bogus_class(self):
        for name,b in (("../escape",b"x"),("bogus.class",b"not class")):
            p=self.put("a.jar",jar({name:b}))
            with self.assertRaises(ValueError):M.inspect_artifact(p)
    def test_nontrivial_jar_manifest_not_alias(self):
        p=self.put("a.jar",jar({"META-INF/MANIFEST.MF":b"Manifest-Version: 1.0\nClass-Path: another.jar\n"}))
        self.assertFalse(M.inspect_artifact(p)["own_runtime_payload_empty"])
    def test_fresh_bytes_match_and_every_observation_verified(self):
        h=self.root/"home";h.mkdir();repo=self.root/"repo";repo.mkdir()
        p=self.put("home/a.jar",jar({"META-INF/MANIFEST.MF":b"Manifest-Version: 1.0\n"}))
        d={"coordinate":"androidx.test:a:1.0","filename":p.name,"size":p.stat().st_size,"sha256":M.digest(p),"path":str(p),"variant":"runtime","attributes":{"artifactType":"jar"}}
        aid=d["coordinate"]+"/"+d["filename"]+"/"+d["sha256"]
        prior={"artifacts":{aid:d|{"resolution_occurrence_count":2,"variant_observations":[{"variant":"runtime","attributes":{"artifactType":"jar"}}]*2}}};raw={"gradleHome":str(h),"localSdkRepo":str(repo),"artifacts":[d,d.copy()]}
        self.assertEqual(M.one_local(raw,prior,d["coordinate"])[0],aid)
        raw["artifacts"][1]["variant"]="unexpected"
        with self.assertRaises(ValueError):M.one_local(raw,prior,d["coordinate"])
        raw["artifacts"][1]=d.copy()
        raw["artifacts"][1]["sha256"]="0"*64
        with self.assertRaises(ValueError):M.one_local(raw,prior,d["coordinate"])
        raw["artifacts"][1]=d.copy();p.write_bytes(b"tampered")
        with self.assertRaises(ValueError):M.one_local(raw,prior,d["coordinate"])
    def test_chain_requires_nonconstraint_edges_and_no_intermediate_artifact(self):
        a,b,c="a","b","c";edges=[{"from":a,"to":b,"constraint":False},{"from":b,"to":c,"constraint":False}]
        prior={"resolved_dependency_edges":edges,"components":{b:{"metadata_only_no_selected_artifact":True}}}
        raw={"dependencies":[x.copy() for x in edges],"artifacts":[{"coordinate":a},{"coordinate":c}]}
        M.graph_chain(raw,prior,[a,b,c]);raw["dependencies"][0]["constraint"]=True
        with self.assertRaises(ValueError):M.graph_chain(raw,prior,[a,b,c])
        raw["dependencies"][0]["constraint"]=False;raw["artifacts"].append({"coordinate":b})
        with self.assertRaises(ValueError):M.graph_chain(raw,prior,[a,b,c])
    def test_counterpart_source_lock_requires_materialized_exact_code(self):
        c="androidx.test:source:1.0";aid=c+"/source-1.0.jar/"+"a"*64
        source=b"package androidx.test\nclass Synthetic"
        self.put("src/Synthetic.kt",source)
        row={"id":"x","kind":"zip","url":M.source_url(c),"transport_sha256":"b"*64,"transport_size":100,
             "members":[{"path":"Synthetic.kt","target":"src/Synthetic.kt","size":len(source),"sha256":sha(source)}]}
        lock={"inputs":[row],"artifact_bindings":{aid:{"coordinate":c,"binary_sha256":"a"*64,"source_ids":["x"]}}}
        v=M.source_receipt(lock,self.root,aid,c,"b"*64,100,1)
        self.assertEqual(v["source_code_member_count"],1)
        self.put("src/Synthetic.kt",b"wrong")
        with self.assertRaises(ValueError):M.source_receipt(lock,self.root,aid,c,"b"*64,100,1)

    def test_alias_source_exact_two_members_and_license_bytes(self):
        c="androidx.test:alias:1.0";aid=c+"/alias-1.0.jar/"+"a"*64
        manifest=b"Manifest-Version: 1.0\r\n\r\n";license=b"L"*10175
        self.assertEqual((len(manifest),sha(manifest)),(25,M.MANIFEST_SHA))
        old=M.LICENSE_SHA;M.LICENSE_SHA=sha(license)
        try:
            self.put("meta/license.txt",license)
            row={"id":"x","kind":"zip","url":M.source_url(c),"transport_sha256":"b"*64,"transport_size":101,
                 "members":[{"path":"META-INF/MANIFEST.MF","target":None,"size":25,"sha256":sha(manifest)},
                            {"path":"META-INF/androidx/test/alias/LICENSE.txt","target":"meta/license.txt","size":len(license),"sha256":sha(license)}]}
            lock={"inputs":[row],"artifact_bindings":{aid:{"coordinate":c,"binary_sha256":"a"*64,"source_ids":["x"]}}}
            self.assertEqual(M.source_receipt(lock,self.root,aid,c,"b"*64,101,0,"test/alias")["source_member_count"],2)
            row["members"].append({"path":"surprise.txt","target":None,"size":1,"sha256":"c"*64})
            with self.assertRaises(ValueError):M.source_receipt(lock,self.root,aid,c,"b"*64,101,0,"test/alias")
        finally:M.LICENSE_SHA=old


    def test_exact_reviewed_placeholder_bytes_only(self):
        empty=b'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>'
        rule=b'# Intentionally empty proguard rules to indicate this library is safe to shrink\n'
        cases=[("193a7f28bfb54b8b7b39c241452b136c6c3bdaf68f2953c1176de4a05a2d1783","res/values/values.xml",empty,"empty-resources"),
               ("939b4a8697640e77d83e4e8b4c4a9d18f8130198c5961194af8dd9db9dc7c353","META-INF/proguard/androidx-collection-collection-ktx.pro",rule,"comment-only-rules")]
        for alias,path,payload,kind in cases:
            with zipfile.ZipFile(io.BytesIO(jar({path:payload}))) as z:
                e=z.getinfo(path)
                self.assertEqual(M.reviewed_empty_alias_metadata(z,e,"",alias)["classification"],kind)
                self.assertIsNone(M.reviewed_empty_alias_metadata(z,e,"","b"*64))
                self.assertIsNone(M.reviewed_empty_alias_metadata(z,e,"classes.jar!/",alias))
            with zipfile.ZipFile(io.BytesIO(jar({path:payload[:-1]+b" "}))) as z:
                self.assertIsNone(M.reviewed_empty_alias_metadata(z,z.getinfo(path),"",alias))
    def test_same_name_empty_resource_not_allowed_for_other_artifact(self):
        p=self.put("unreviewed.aar",jar({"res/values/values.xml":b'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>'}))
        r=M.inspect_artifact(p,M.digest(p))
        self.assertEqual(r["resource_entries"],1)
        self.assertFalse(r["own_runtime_payload_empty"])
        with self.assertRaises(ValueError):
            M.inspect_artifact(p,"193a7f28bfb54b8b7b39c241452b136c6c3bdaf68f2953c1176de4a05a2d1783")
    def test_semantic_resource_and_rules_rejection_even_with_synthetic_pin(self):
        key="a"*64
        fixtures=[("res/values/values.xml",b"<resources><string name='x'>value</string></resources>","empty-resources"),
                  ("res/values/values.xml",b'<!DOCTYPE resources [<!ENTITY e "">]><resources>&e;</resources>',"empty-resources"),
                  ("META-INF/proguard/androidx-collection-collection-ktx.pro",b"-keep class Foo { *; }\n","comment-only-rules")]
        try:
            for path,payload,kind in fixtures:
                M.REVIEWED_EMPTY_ALIAS_ENTRIES[key]={path:(len(payload),sha(payload),kind)}
                with zipfile.ZipFile(io.BytesIO(jar({path:payload}))) as z:
                    self.assertIsNone(M.reviewed_empty_alias_metadata(z,z.getinfo(path),"",key))
        finally:M.REVIEWED_EMPTY_ALIAS_ENTRIES.pop(key,None)
    def test_pinned_placeholder_cannot_hide_other_payload(self):
        empty=b'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>'
        fake=b"\xca\xfe\xba\xbe\0\0\0\x34"
        p=self.put("synthetic.aar",jar({"res/values/values.xml":empty,"classes.jar":jar({"A.class":fake}),"res/values/other.xml":b"<resources/>"}))
        key=M.digest(p)
        try:
            M.REVIEWED_EMPTY_ALIAS_ENTRIES[key]={"res/values/values.xml":M.EMPTY_RESOURCE}
            r=M.inspect_artifact(p,key)
            self.assertEqual((r["nested_classes"],r["resource_entries"]),(1,1))
            self.assertFalse(r["own_runtime_payload_empty"])
        finally:M.REVIEWED_EMPTY_ALIAS_ENTRIES.pop(key,None)

if __name__=="__main__":unittest.main()
