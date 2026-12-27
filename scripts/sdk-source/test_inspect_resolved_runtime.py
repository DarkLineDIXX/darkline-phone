"""Synthetic metadata/ZIP tests only; no binary library is executed."""
import importlib.util, json, pathlib, struct, tempfile, unittest, zipfile
spec=importlib.util.spec_from_file_location("inventory",pathlib.Path(__file__).with_name("inspect-resolved-runtime.py"));m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)

def header(abi):
    klass,machine=m.ABIS[abi]
    return b"\x7fELF"+bytes([klass,1])+b"\0"*12+struct.pack("<H",machine)+b"synthetic, not executable"

class Tests(unittest.TestCase):
    def test_pom_metadata_and_credential_rejection(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"pom.xml";p.write_text('<project><licenses><license><name>Example license</name><url>https://example.com/license</url></license></licenses><scm><url>https://example.com/source</url></scm></project>')
            self.assertEqual(m.pom_metadata(p)["licenses"][0]["name"],"Example license")
            self.assertFalse(m.pom_metadata(p)["license_source_verified"])
            p.write_text('<project><url>https://user:password@example.com</url></project>')
            with self.assertRaises(ValueError):m.pom_metadata(p)
    def test_legal_notice_only(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);archive=root/"synthetic.jar";out=root/"texts";out.mkdir()
            with zipfile.ZipFile(archive,"w") as z:
                z.writestr("META-INF/LICENSE","Synthetic notice")
                z.writestr("unknown.wav",b"") # never read; synthetic empty fixture
                z.writestr("unrelated.txt","not legal notice")
                z.writestr("META-INF/NOTICE.txt",b"\0")
            index=[]
            with zipfile.ZipFile(archive) as z:m.notice_entries(z,"","a"*64,out,index)
            self.assertEqual(len(list(out.iterdir())),1)
            self.assertEqual(index[0]["status"],"original_text_copied")
            self.assertEqual(index[1]["status"],"non_utf8_or_unreviewed_not_copied")
    def test_actual_apk_inventory_machine_and_hash_mapping(self):
        with tempfile.TemporaryDirectory() as d:
            apk=pathlib.Path(d)/"fake.apk";sdk={"aar_sha256":"a"*64,"native":{}};origin={};names=[]
            with zipfile.ZipFile(apk,"w") as z:
                for abi in m.ABIS:
                    b=header(abi);key=abi+"/liblinphone.so";name="lib/"+key;names.append(name);z.writestr(name,b)
                    sdk["native"][abi]={"liblinphone.so":{"sha256":m.sha(b)}}
                    origin[key]=[{"artifact_id":"exact local SDK","sha256":m.sha(b)}]
                z.writestr("classes.dex",b"synthetic dex not executable")
            app={"apk_sha256":m.digest(apk),"native_entries":names}
            r=m.apk_inventory(apk,app,sdk,origin)
            self.assertEqual(len(r["native_libraries"]),4)
            self.assertEqual(r["native_libraries_not_exact_origin_hash"],[])
            self.assertFalse(r["public_release_approved"])
            app["apk_sha256"]="0"*64
            with self.assertRaises(ValueError):m.apk_inventory(apk,app,sdk,origin)
    def test_selected_local_source_sdk_metadata_and_native_origin(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d);home=p/"gradle";home.mkdir();repo=p/"repo";repo.mkdir();notices=p/"notices";notices.mkdir()
            g,n,v="com.darkline.thirdparty","linphone-sdk-android","5.5.52-dlp.1";coord=":".join((g,n,v))
            base=repo/pathlib.PurePosixPath(g.replace(".","/"))/n/v;base.mkdir(parents=True)
            pom=base/(n+"-"+v+".pom");pom.write_text("<project><licenses><license><name>Synthetic</name></license></licenses></project>")
            a=base/(n+"-"+v+".aar")
            with zipfile.ZipFile(a,"w") as z:
                z.writestr("META-INF/LICENSE","Synthetic license notice")
                for abi in m.ABIS:z.writestr("jni/"+abi+"/liblinphone.so",header(abi))
            module={"type":"module","group":g,"name":n,"version":v,"coordinate":coord}
            raw={"configuration":"releaseRuntimeClasspath","gradleHome":str(home),"localSdkRepo":str(repo),
                 "components":[{"type":"project","coordinate":":app"},{**module,"selectionReasons":["requested"]}],
                 "dependencies":[{"from":":app","to":coord,"requested":coord,"constraint":False}],
                 "artifacts":[{**module,"filename":a.name,"path":str(a),"size":a.stat().st_size,"sha256":m.digest(a),"variant":"runtime","attributes":{}}]}
            comps,edges,arts,native,index,aar=m.artifacts(raw,notices)
            self.assertEqual(aar,m.digest(a))
            self.assertEqual(len(arts),1);self.assertEqual(len(native),4);self.assertEqual(len(list(notices.iterdir())),1)
            self.assertEqual(comps[coord]["pom_metadata"]["candidates"][0]["licenses"][0]["name"],"Synthetic")
            self.assertEqual(len(edges),1)
    def test_duplicate_selected_byte_artifacts_preserve_all_variant_observations(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d);home=p/"gradle";home.mkdir();repo=p/"repo";repo.mkdir();notices=p/"notices";notices.mkdir()
            g,n,v="com.darkline.thirdparty","linphone-sdk-android","5.5.52-dlp.1";coord=":".join((g,n,v))
            base=repo/pathlib.PurePosixPath(g.replace(".","/"))/n/v;base.mkdir(parents=True)
            a=base/(n+"-"+v+".aar")
            with zipfile.ZipFile(a,"w") as z:
                z.writestr("META-INF/LICENSE","Synthetic notice")
                for abi in m.ABIS:z.writestr("jni/"+abi+"/liblinphone.so",header(abi))
            duplicate=home/a.name;duplicate.write_bytes(a.read_bytes())
            module={"type":"module","group":g,"name":n,"version":v,"coordinate":coord}
            first={**module,"filename":a.name,"path":str(a),"size":a.stat().st_size,"sha256":m.digest(a),"variant":"runtime","attributes":{"usage":"java-runtime"}}
            second={**first,"path":str(duplicate),"variant":"androidRuntime","attributes":{"usage":"java-runtime","platform":"android"}}
            raw={"configuration":"releaseRuntimeClasspath","gradleHome":str(home),"localSdkRepo":str(repo),
                 "components":[{"type":"project","coordinate":":app"},{**module,"selectionReasons":["requested"]}],
                 "dependencies":[{"from":":app","to":coord,"requested":coord,"constraint":False}],
                 "artifacts":[first,second,second]}
            comps,edges,arts,native,index,aar=m.artifacts(raw,notices)
            self.assertEqual(len(arts),1)
            self.assertEqual(len(comps[coord]["artifact_ids"]),1)
            e=next(iter(arts.values()))
            self.assertEqual(e["resolution_occurrence_count"],3)
            self.assertEqual(e["variant_observations"],[
                {"variant":"runtime","attributes":{"usage":"java-runtime"}},
                {"variant":"androidRuntime","attributes":{"usage":"java-runtime","platform":"android"}},
                {"variant":"androidRuntime","attributes":{"usage":"java-runtime","platform":"android"}}])
            self.assertEqual(len(list(notices.iterdir())),1)
            self.assertTrue(all(len(v)==1 for v in native.values()))
            # Same GAV/name with different actual rehashed bytes is ambiguous,
            # never silently collapsed into the first variant or accepted as equal.
            with zipfile.ZipFile(duplicate,"w") as z:z.writestr("META-INF/LICENSE","Changed synthetic notice")
            other=p/"other-notices";other.mkdir()
            raw["artifacts"]=[first,{**second,"size":duplicate.stat().st_size,"sha256":m.digest(duplicate)}]
            with self.assertRaisesRegex(ValueError,"inconsistent selected artifact bytes"):
                m.artifacts(raw,other)
            bad=p/"bad-notices";bad.mkdir()
            raw["artifacts"]=[first,second]
            with self.assertRaisesRegex(ValueError,"resolved runtime bytes changed"):
                m.artifacts(raw,bad)
    def test_reject_vendor_runtime_coordinate(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)
            raw={"configuration":"releaseRuntimeClasspath","gradleHome":str(p),"localSdkRepo":str(p),
                 "components":[{"type":"module","coordinate":"org.linphone:x:1","group":"org.linphone","name":"x","version":"1"}]}
            with self.assertRaisesRegex(ValueError,"forbidden vendor"):m.artifacts(raw,p)
    def test_zip_traversal_and_wrong_elf_are_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"x.zip"
            with zipfile.ZipFile(p,"w") as z:z.writestr("../escape","test")
            with zipfile.ZipFile(p) as z:
                with self.assertRaises(ValueError):m.zip_inventory(z)
            with zipfile.ZipFile(p,"w") as z:z.writestr("jni/x86/libx.so",header("arm64-v8a"))
            with zipfile.ZipFile(p) as z:
                with self.assertRaises(ValueError):m.actual_elf(z,z.infolist()[0],"x86")

if __name__=="__main__":unittest.main()
