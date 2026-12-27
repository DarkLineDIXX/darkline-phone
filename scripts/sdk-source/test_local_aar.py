"""Unit checks for fail-closed local AAR staging/ZIP validation."""
import importlib.util
import io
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
if __name__=="__main__":unittest.main()
