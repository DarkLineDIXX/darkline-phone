"""Synthetic exact-hash transport tests; no network or binary execution."""
import hashlib
import pathlib
import runpy
import tempfile
import unittest
from contextlib import redirect_stdout
import io

M=runpy.run_path(str(pathlib.Path(__file__).with_name("download-pinned-doxygen.py")))
DATA=b"synthetic expected tool archive"
EXPECTED=hashlib.sha256(DATA).hexdigest()
class PinnedDownload(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root=pathlib.Path(self.tmp.name)
        self.dst=self.root/"doxygen.tar.gz"
        self.names=[]
        self.backoffs=[]
    def run_transfers(self,rows):
        it=iter(rows)
        def transport(p):
            self.assertTrue(p.is_file())
            self.assertEqual(p.stat().st_size,0)
            self.assertNotIn(p.name,self.names)
            self.names.append(p.name)
            data,rc,status=next(it)
            p.write_bytes(data)
            self.assertFalse(self.dst.exists())
            return rc,status
        with redirect_stdout(io.StringIO()):
            M["acquire"](self.dst,EXPECTED,transport=transport,sleep=self.backoffs.append)
    def test_wrong_then_exact(self):
        self.run_transfers([(b"HTML error",0,200),(DATA,0,200)])
        self.assertEqual(self.dst.read_bytes(),DATA)
        self.assertEqual(list(self.root.iterdir()),[self.dst])
        self.assertEqual(self.backoffs,[1])
    def test_mismatch_exhausts_and_removes_all(self):
        with self.assertRaises(ValueError):
            self.run_transfers([(b"wrong",0,200)]*4)
        self.assertEqual(len(self.names),4)
        self.assertFalse(self.dst.exists())
        self.assertEqual(list(self.root.iterdir()),[])
    def test_transient_503_then_exact(self):
        self.run_transfers([(b"",22,503),(DATA,0,200)])
        self.assertEqual(self.dst.read_bytes(),DATA)
    def test_permanent_404_not_retried(self):
        with self.assertRaises(ValueError):
            self.run_transfers([(b"",22,404)])
        self.assertEqual(len(self.names),1)
        self.assertEqual(list(self.root.iterdir()),[])
    def test_tls_cert_failure_not_retried(self):
        with self.assertRaises(ValueError):
            self.run_transfers([(b"",60,0)])
        self.assertEqual(len(self.names),1)
    def test_existing_file_not_replaced(self):
        self.dst.write_bytes(b"old")
        with self.assertRaises(ValueError):
            self.run_transfers([])
        self.assertEqual(self.dst.read_bytes(),b"old")

if __name__=="__main__":
    unittest.main()
