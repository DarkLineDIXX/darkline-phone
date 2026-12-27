"""Synthetic tests for exact source SDK runtime proof contract; no actual ELF,
Android app, emulator, or external network."""
import hashlib, importlib.util, io, json, pathlib, tempfile, unittest, zipfile
from unittest import mock
HERE=pathlib.Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("runtime",HERE/"source-sdk-runtime-proof.py")
runtime=importlib.util.module_from_spec(spec);spec.loader.exec_module(runtime)
def put(p,j):
    p.parent.mkdir(parents=True,exist_ok=True);p.write_text(json.dumps(j))
def sha(b):return hashlib.sha256(b).hexdigest()
def zipwrite(p,entries):
    p.parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(p,"w") as z:
        for n,b in entries.items():z.writestr(n,b)
class RuntimeContractTest(unittest.TestCase):
    def test_debug_graph_no_vendor_or_optional_push(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"graph.txt"
            p.write_text("debugRuntimeClasspath\n--- "+runtime.COORD+"\n")
            self.assertTrue(runtime.check_graph(p,"debugRuntimeClasspath",True)["local_sdk_coordinate_seen"])
            for dep in ("org.linphone:linphone-sdk-android:5.5.52","com.google.firebase:firebase-messaging:26.0.1","com.google.android.gms:play-services-base:18.11.1"):
                p.write_text("debugRuntimeClasspath\n--- "+runtime.COORD+"\n--- "+dep)
                with self.assertRaisesRegex(ValueError,"runtime graph"):runtime.check_graph(p,"debugRuntimeClasspath",True)
            p.write_text("debugRuntimeClasspath\n--- another:lib:1")
            with self.assertRaisesRegex(ValueError,"local source SDK coordinate"):runtime.check_graph(p,"debugRuntimeClasspath",True)
    def fixture(self,root):
        aar=root/"sdk.aar";apk=root/"debug.apk";readelf=root/"readelf";readelf.write_text("synthetic")
        p={"native":{},"assets":{}}
        aj={};pj={}
        for abi in runtime.ABIS:
            b=("synthetic non-ELF:"+abi).encode()
            p["native"][abi]={"liblinphone.so":{"size":len(b),"sha256":sha(b),"class":"ELF64","machine":"fixture"}}
            aj["jni/"+abi+"/liblinphone.so"]=b;pj["lib/"+abi+"/liblinphone.so"]=b
        b=b"synthetic PEM fixture";n="assets/org.linphone.core/share/linphone/rootca.pem"
        p["assets"][n]={"sha256":sha(b),"size":len(b)}
        aj[n]=b;pj[n]=b;zipwrite(aar,aj);zipwrite(apk,pj)
        return aar,apk,readelf,p,aj,pj
    def test_source_apk_inventory_assets_native_and_tamper(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);aar,apk,readelf,proof,aj,pj=self.fixture(root)
            r=runtime.apk_inventory(aar,proof,apk,readelf)
            self.assertEqual(set(r["apk_abis"]),runtime.ABIS)
            self.assertTrue(all(x["liblinphone.so"]["same_bytes"] for x in r["native"].values()))
            mutated=dict(pj);mutated.pop("lib/x86/liblinphone.so");zipwrite(apk,mutated)
            with self.assertRaisesRegex(ValueError,"ABI set incomplete"):runtime.apk_inventory(aar,proof,apk,readelf)
            mutated=dict(pj);mutated[next(iter(proof["assets"]))]=b"changed";zipwrite(apk,mutated)
            with self.assertRaisesRegex(ValueError,"asset changed"):runtime.apk_inventory(aar,proof,apk,readelf)
            mutated=dict(pj);mutated["lib/x86_64/liblinphone.so"]=b"strip simulation";zipwrite(apk,mutated)
            vals=[{"build_id":"a","machine":"fixture","class":"ELF64","needed":[]},{"build_id":"b","machine":"fixture","class":"ELF64","needed":[]}]
            with mock.patch.object(runtime,"elf_id",side_effect=vals):
                with self.assertRaisesRegex(ValueError,"build identity differs"):runtime.apk_inventory(aar,proof,apk,readelf)
    def test_repo_exact_checksum_and_chain(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);repo=root/"local-maven";reports=root/"reports";reports.mkdir()
            aar=repo/(runtime.STEM+".aar");aar.parent.mkdir(parents=True);b=b"synthetic ordinary fixture";aar.write_bytes(b)
            (aar.parent/(aar.name+".sha256")).write_text(sha(b)+"\n")
            pom=repo/(runtime.STEM+".pom");pom.write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>com.darkline.thirdparty</groupId><artifactId>linphone-sdk-android</artifactId><version>5.5.52-dlp.1</version><dependencies><dependency><groupId>org.apache.commons</groupId><artifactId>commons-compress</artifactId><version>1.28.0</version></dependency></dependencies></project>')
            (pom.parent/(pom.name+".sha256")).write_text(runtime.digest(pom)+"\n")
            p={"coordinate":runtime.COORD,"complete_abi_set":True,"abis":sorted(runtime.ABIS),"source_package_complete":False,"public_release_approved":False,"aar_sha256":sha(b),"aar_size":len(b),"runtime_dependencies":["org.apache.commons:commons-compress:1.28.0"]}
            put(reports/"sdk-build-provenance.json",p);put(repo/"sdk-build-provenance.json",p)
            commit="a"*40
            put(reports/"sdk-derived-chain.json",{"app_commit":commit,"aar_sha256":sha(b),"abis":sorted(runtime.ABIS),"files":{"sdk-build-provenance.json":runtime.digest(reports/"sdk-build-provenance.json")}})
            put(reports/"app-source-sdk-proof.json",{"sdk_aar_sha256":sha(b),"firebase_gms_runtime_dependencies_absent":True,"public_release_approved":False})
            a,_,meta=runtime.repository(repo,reports,commit)
            self.assertEqual(meta["aar_sha256"],sha(b))
            with self.assertRaisesRegex(ValueError,"derived chain"):runtime.repository(repo,reports,"b"*40)
            aar.write_bytes(b"tamper")
            with self.assertRaisesRegex(ValueError,"checksum mismatch"):runtime.repository(repo,reports,commit)
if __name__=="__main__":unittest.main()
