"""Synthetic exact text comparison; no SDK download."""
import importlib.util,pathlib,tempfile,unittest
p=pathlib.Path(__file__).with_name("verify-installed-ndk-notices.py")
s=importlib.util.spec_from_file_location("ndk",p);m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
class NoticeTests(unittest.TestCase):
    def setUp(self):
        d=tempfile.TemporaryDirectory();self.addCleanup(d.cleanup);self.p=pathlib.Path(d.name)
        self.ndk=self.p/"ndk";self.supp=self.p/"supp";self.lock=self.p/"lock.json";self.lock.write_text("{}")
        base=self.supp/"ndk-license-source-metadata/toolchain/prebuilts/ndk/r30"
        for rel in m.REQUIRED+m.OPTIONAL:
            b=b"Pkg.Revision = 30.0.16248370\n" if rel=="source.properties" else b"synthetic text notice"
            f=base/rel;f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(b)
            if rel in m.REQUIRED:
                f=self.ndk/rel;f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(b)
    def test_required_exact_optional_missing_explicit(self):
        r=m.verify(self.ndk,self.supp,self.lock,"1"*40)
        self.assertTrue(r["required_installed_notice_and_version_texts_exact_match"])
        self.assertFalse(r["notices_complete"])
        self.assertEqual(r["files"][m.OPTIONAL[0]]["status"],"optional_metadata_not_present_in_distribution")
    def test_mutated_required_and_present_optional_fail_closed(self):
        f=self.ndk/m.REQUIRED[0];f.write_text("changed")
        with self.assertRaises(ValueError):m.verify(self.ndk,self.supp,self.lock,"1"*40)
        f.write_bytes(b"synthetic text notice")
        p=self.ndk/m.OPTIONAL[0];p.parent.mkdir(parents=True,exist_ok=True);p.write_text("wrong")
        with self.assertRaises(ValueError):m.verify(self.ndk,self.supp,self.lock,"1"*40)
if __name__=="__main__":unittest.main()
