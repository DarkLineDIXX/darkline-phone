"""Unit checks for fail-closed local AAR staging/ZIP validation."""
import importlib.util
import io
import hashlib
import json
import tempfile
from unittest import mock
import pathlib
import unittest
import warnings
import zipfile

HERE=pathlib.Path(__file__).resolve().parent
def load(name):
    spec=importlib.util.spec_from_file_location(name,HERE/(name+".py"))
    mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod);return mod
stage=load("prepare-local-aar")
verify=load("verify-local-aar")
class LocalAarTests(unittest.TestCase):
    def test_stage_rejects_path_escape(self):
        for p in ("/absolute","../escape","a/../escape","a\\\\b","","./x"):
            with self.subTest(p=p),self.assertRaises(ValueError):stage.safe(p)
    def test_scope_rejects_duplicate_abi(self):
        with self.assertRaises(ValueError):
            stage.splitmap(["arm64-v8a=a","arm64-v8a=b"])
    def test_scope_rejects_unknown_abi(self):
        with self.assertRaises(ValueError):stage.splitmap(["mips64=x"])
    def test_wrapper_missing_types(self):
        with self.assertRaises(ValueError):stage.javacheck({})
    def test_zip_rejects_media_extension_without_reading_payload(self):
        b=io.BytesIO()
        with zipfile.ZipFile(b,"w") as z:z.writestr("assets/forbidden.wav",b"")
        with zipfile.ZipFile(b) as z:
            with self.assertRaises(ValueError):verify.entries(z)
    def test_zip_rejects_path_escape(self):
        b=io.BytesIO()
        with zipfile.ZipFile(b,"w") as z:z.writestr("../bad",b"x")
        with zipfile.ZipFile(b) as z:
            with self.assertRaises(ValueError):verify.entries(z)
    def test_zip_rejects_duplicate(self):
        b=io.BytesIO()
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            with zipfile.ZipFile(b,"w") as z:z.writestr("classes.jar",b"");z.writestr("classes.jar",b"")
        with zipfile.ZipFile(b) as z:
            with self.assertRaises(ValueError):verify.entries(z)
    def test_zip_rejects_symlink(self):
        b=io.BytesIO(); t=zipfile.ZipInfo("assets/link");t.create_system=3;t.external_attr=(0o120777<<16)
        with zipfile.ZipFile(b,"w") as z:z.writestr(t,b"x")
        with zipfile.ZipFile(b) as z:
            with self.assertRaises(ValueError):verify.entries(z)
    def test_incomplete_sdk_cannot_take_full_maven_coordinate(self):
        with self.assertRaises(ValueError):
            verify.local_maven(pathlib.Path("missing"),pathlib.Path("missing"),{"complete_abi_set":False})
    def test_native_cache_prefix_and_source_binding(self):
        prefix=HERE/"fixture-install"; source=HERE/"fixture-source"
        flags={"CMAKE_BUILD_TYPE":"Release","ENABLE_VIDEO":"OFF","ENABLE_ASSETS":"OFF","ENABLE_JAVA_WRAPPER":"ON","ENABLE_UNIT_TESTS":"OFF","ENABLE_TESTS_COMPONENT":"OFF","LINPHONESDK_VERSION":"5.5.52","CMAKE_INSTALL_PREFIX":str(prefix),"CMAKE_HOME_DIRECTORY":str(source)}
        fake=mock.Mock()
        fake.read_text.return_value="\n".join(k+":STRING="+v for k,v in flags.items())
        self.assertEqual(stage.flags(fake,prefix,source)["CMAKE_BUILD_TYPE"],"Release")
        with self.assertRaisesRegex(ValueError,"install prefix mismatch"):
            stage.flags(fake,HERE/"wrong",source)
        with self.assertRaisesRegex(ValueError,"source checkout mismatch"):
            stage.flags(fake,prefix,HERE/"wrong")
    def test_runtime_dependencies_match_gradle(self):
        text=(HERE/"local-aar-build.gradle").read_text()
        for coords in verify.RUNTIME:
            self.assertIn("implementation '"+":".join(coords)+"'",text)
        for coords in verify.OPTIONAL_COMPILE_ONLY:
            self.assertIn("compileOnly '"+coords+"'",text)
            self.assertNotIn("implementation '"+coords+"'",text)
            self.assertNotIn(coords,[":".join(x) for x in verify.RUNTIME])
        self.assertNotIn("commons-compress:1.16.1",text)
        self.assertIn("version '9.5.3'",text)
    def synthetic_aar(self, root, *, mutate=None):
        # No executable Java or ELF: fixtures exercise only the packaging receipt and
        # ZIP contract. Never use these as build artifacts or runtime evidence.
        assets={name:("synthetic:"+name).encode() for name in verify.REQUIRED_ASSETS}
        native={"arm64-v8a/liblinphone.so":b"synthetic non-ELF payload"}
        def row(b):return {"sha256":hashlib.sha256(b).hexdigest(),"size":len(b)}
        files={"src/main/"+name:row(b) for name,b in assets.items()}
        files.update({"src/main/jniLibs/"+name:row(b) for name,b in native.items()})
        proof={"schema":1,"origin":"locally built native SDK install outputs","upstream_version":"5.5.52","abis":["arm64-v8a"],"complete_abi_set":False,"files":files,"native":{"arm64-v8a":{"liblinphone.so":row(native["arm64-v8a/liblinphone.so"])}},"native_build_flags":{}}
        jar=io.BytesIO()
        with zipfile.ZipFile(jar,"w") as z:
            for name in verify.REQUIRED_CLASSES:z.writestr(name,b"synthetic class placeholder")
        rows={"classes.jar":jar.getvalue(),"AndroidManifest.xml":b'<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-permission android:name="android.permission.RECORD_AUDIO"/><uses-permission android:name="android.permission.INTERNET"/></manifest>',"proguard.txt":b"# synthetic"}
        rows.update(assets);rows.update({"jni/"+name:b for name,b in native.items()})
        if mutate:mutate(proof,rows)
        aar=root/"synthetic.aar";receipt=root/"stage.json"
        with zipfile.ZipFile(aar,"w") as z:
            for name,b in rows.items():z.writestr(name,b)
        receipt.write_text(json.dumps(proof))
        return aar,receipt
    def test_synthetic_zip_contract_and_tampering(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d)
            aar,receipt=self.synthetic_aar(root)
            result=verify.verify(aar,receipt)
            self.assertFalse(result["complete_abi_set"])
            self.assertFalse(result["android_runtime_verified"])
            self.assertFalse(result["public_release_approved"])
            def damage(_proof,rows):rows["jni/arm64-v8a/liblinphone.so"]=b"changed"
            aar,receipt=self.synthetic_aar(root,mutate=damage)
            with self.assertRaisesRegex(ValueError,"entry changed"):verify.verify(aar,receipt)
            def omit(proof,rows):
                name=next(iter(verify.REQUIRED_ASSETS))
                del rows[name];del proof["files"]["src/main/"+name]
            aar,receipt=self.synthetic_aar(root,mutate=omit)
            with self.assertRaisesRegex(ValueError,"runtime asset inventory"):verify.verify(aar,receipt)
    def test_synthetic_native_receipt_cannot_lie(self):
        with tempfile.TemporaryDirectory() as d:
            def wrong(proof,_rows):proof["native"]["arm64-v8a"]["liblinphone.so"]["sha256"]="0"*64
            aar,receipt=self.synthetic_aar(pathlib.Path(d),mutate=wrong)
            with self.assertRaisesRegex(ValueError,"native receipt and stage hash differ"):verify.verify(aar,receipt)
    def test_optional_audio_receipt_requires_exact_jni_plugins(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d)
            def marker(proof,_rows):
                proof.update({"optional_audio_profile":"all","optional_audio_stage_sha256":"a"*64,
                              "plugins":["libmsaaudio.so","libmswebrtc.so"]})
            aar,receipt=self.synthetic_aar(root,mutate=marker)
            with self.assertRaisesRegex(ValueError,"Optional audio JNI closure absent"):
                verify.verify(aar,receipt)
            def complete(proof,rows):
                marker(proof,rows)
                for name in ("libmediastreamer2.so","libmsaaudio.so","libmswebrtc.so"):
                    payload=("synthetic:"+name).encode()
                    entry={"sha256":hashlib.sha256(payload).hexdigest(),"size":len(payload)}
                    proof["native"]["arm64-v8a"][name]=entry
                    proof["files"]["src/main/jniLibs/arm64-v8a/"+name]=entry
                    rows["jni/arm64-v8a/"+name]=payload
            aar,receipt=self.synthetic_aar(root,mutate=complete)
            result=verify.verify(aar,receipt)
            self.assertEqual(result["optional_audio_profile"],"all")
            self.assertEqual(result["optional_audio_stage_sha256"],"a"*64)
            self.assertFalse(result["android_runtime_verified"])
            self.assertFalse(result["public_release_approved"])
    def test_compile_only_push_implementation_not_bundled(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d)
            for cls in ("com/google/firebase/FirebaseApp.class","com/google/android/gms/common/GoogleApiAvailability.class"):
                def injected(_proof,rows):
                    jar=io.BytesIO(rows["classes.jar"])
                    with zipfile.ZipFile(jar,"a") as z:z.writestr(cls,b"synthetic class placeholder")
                    rows["classes.jar"]=jar.getvalue()
                aar,receipt=self.synthetic_aar(root,mutate=injected)
                with self.assertRaisesRegex(ValueError,"compile-only Google/Firebase"):verify.verify(aar,receipt)
    def test_local_maven_pom_excludes_compile_only_push_dependencies(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);aar=root/"fixture.aar";b=b"synthetic POM contract fixture";aar.write_bytes(b)
            proof={"complete_abi_set":True,"aar_sha256":hashlib.sha256(b).hexdigest(),"aar_size":len(b)}
            repo=root/"maven";verify.local_maven(aar,repo,proof)
            pom=next(repo.rglob("*.pom")).read_text()
            self.assertNotIn("com.google.firebase",pom)
            self.assertNotIn("com.google.android.gms",pom)
            self.assertIn("commons-compress",pom)
    def test_local_maven_rehashes_copy(self):
        with tempfile.TemporaryDirectory() as d:
            root=pathlib.Path(d);aar=root/"fake";aar.write_bytes(b"changed")
            out=root/"repo"
            with self.assertRaisesRegex(ValueError,"changed after verification"):
                verify.local_maven(aar,out,{"complete_abi_set":True,"aar_sha256":"0"*64,"aar_size":7})
            self.assertFalse(out.exists())
if __name__=="__main__":unittest.main()
