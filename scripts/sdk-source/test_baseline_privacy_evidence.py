"""Synthetic baseline privacy XML gate tests. No emulator or APK."""
import importlib.util,pathlib,tempfile,unittest,xml.etree.ElementTree as ET
P=pathlib.Path(__file__).with_name("baseline-privacy-evidence.py")
S=importlib.util.spec_from_file_location("p",P);m=importlib.util.module_from_spec(S);S.loader.exec_module(m)
class TestPrivacy(unittest.TestCase):
    def setUp(self):
        self.t=tempfile.TemporaryDirectory();self.addCleanup(self.t.cleanup)
        self.root=pathlib.Path(self.t.name);self.base=self.root/"baseline";self.base.mkdir()
    def write(self,name,extra=None,repeat=1):
        cls,method=m.CASES[name];root=ET.Element("testsuite")
        for _ in range(repeat):
            c=ET.SubElement(root,"testcase",classname=cls,name=method)
            if extra:ET.SubElement(c,extra)
        ET.ElementTree(root).write(self.base/(name+".xml"))
    def good(self):
        for n in m.CASES:self.write(n)
    def test_pass_and_tamper(self):
        self.good();out=self.root/"proof";h=m.collect(self.base,out);self.assertEqual(m.verify(out),h)
        (out/"archive-retention.xml").write_text("<x/>")
        with self.assertRaises(ValueError):m.verify(out)
    def test_skipped_and_missing_fail(self):
        self.good();self.write("archive-retention",extra="skipped")
        with self.assertRaises(ValueError):m.collect(self.base,self.root/"skipped")
        (self.base/"archive-retention.xml").unlink()
        with self.assertRaises(ValueError):m.collect(self.base,self.root/"missing")
    def test_duplicate_fails(self):
        self.good();self.write("carrier-notification",repeat=2)
        with self.assertRaises(ValueError):m.collect(self.base,self.root/"duplicate")
if __name__=="__main__":unittest.main()
