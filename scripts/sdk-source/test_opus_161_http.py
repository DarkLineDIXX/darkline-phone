import io
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from opus_161_http import request_bytes

class RetryTests(unittest.TestCase):
    def failure(self,code):
        return HTTPError("https://example.invalid/reviewed",code,"transient",{},io.BytesIO())
    @patch("opus_161_http.time.sleep")
    @patch("opus_161_http.urlopen")
    def test_transient_retry(self,open_url,sleep):
        for code in (429,502,503,504):
            open_url.reset_mock();sleep.reset_mock()
            open_url.side_effect=[self.failure(code),io.BytesIO(b"abc")]
            self.assertEqual(request_bytes("https://example.invalid/reviewed",4),b"abc")
            self.assertEqual(open_url.call_count,2)
            self.assertEqual(sleep.call_count,1)
    @patch("opus_161_http.time.sleep")
    @patch("opus_161_http.urlopen")
    def test_retry_limit(self,open_url,sleep):
        open_url.side_effect=[self.failure(503) for _ in range(7)]
        with self.assertRaises(HTTPError): request_bytes("https://example.invalid/reviewed",4)
        self.assertEqual(open_url.call_count,7)
        self.assertEqual(sleep.call_count,6)
        self.assertTrue(all(c.args[0]<=30 for c in sleep.call_args_list))
    @patch("opus_161_http.time.sleep")
    @patch("opus_161_http.urlopen")
    def test_nontransient_no_retry(self,open_url,sleep):
        open_url.side_effect=self.failure(404)
        with self.assertRaises(HTTPError): request_bytes("https://example.invalid/reviewed",4)
        self.assertEqual(open_url.call_count,1)
        sleep.assert_not_called()
    @patch("opus_161_http.urlopen")
    def test_bounded_read(self,open_url):
        open_url.return_value=io.BytesIO(b"abcdef")
        self.assertEqual(request_bytes("https://example.invalid/reviewed",4),b"abcd")

class AutoTransportTests(unittest.TestCase):
    def setUp(self):
        import hashlib,importlib.util,pathlib
        spec=importlib.util.spec_from_file_location("opus_acquire",pathlib.Path(__file__).with_name("opus-1.6.1-acquire.py"))
        self.module=importlib.util.module_from_spec(spec);spec.loader.exec_module(self.module)
        self.body=b"/* original synthetic text */\n"
        self.oid=hashlib.sha1(f"blob {len(self.body)}\0".encode()+self.body).hexdigest()
        self.row={"path":"src/example.c","size":len(self.body),"git_blob_sha":self.oid,"mode":"100644"}
    def run_case(self,case):
        import json,subprocess,tempfile,pathlib
        from types import SimpleNamespace
        m=self.module
        tag=(m.TAG+"\trefs/tags/v1.6.1\n"+m.COMMIT+"\trefs/tags/v1.6.1^{}\n").encode()
        def run(cmd,**kwargs):
            if "ls-remote" in cmd:
                return SimpleNamespace(stdout=b"bad" if case=="tag_mismatch" else tag,stderr=b"fetch=shallow filter\n")
            if "fetch" in cmd and case=="fallback":
                raise subprocess.CalledProcessError(1,cmd)
            if "--batch-all-objects" in cmd:
                s=f"blob {self.oid} {len(self.body)}\n"
                if case=="unexpected": s+="blob "+"1"*40+" 18\n"
                return SimpleNamespace(stdout=s.encode())
            if "cat-file" in cmd:return SimpleNamespace(stdout=self.body)
            return SimpleNamespace(stdout=b"")
        with tempfile.TemporaryDirectory() as directory:
            dest=pathlib.Path(directory)/"result"
            with patch.object(m,"plan",return_value={"files":[self.row]}),patch.object(m,"run",side_effect=run),patch.object(m,"verify"),patch.object(m,"request_bytes",return_value=self.body) as raw:
                if case in {"tag_mismatch","unexpected"}:
                    with self.assertRaises(ValueError): m.retrieve(dest,"auto")
                    raw.assert_not_called();self.assertFalse(dest.exists())
                else:
                    m.retrieve(dest,"auto")
                    self.assertEqual((dest/"source/src/example.c").read_bytes(),self.body)
                    meta=json.loads((dest/"provenance.json").read_text())
                    self.assertEqual(meta["transport"],"raw" if case=="fallback" else "git")
                    self.assertEqual(raw.call_count,1 if case=="fallback" else 0)
    def test_prefer_filtered_git(self):self.run_case("git")
    def test_unavailable_transport_uses_exact_raw(self):self.run_case("fallback")
    def test_tag_mismatch_fails_closed(self):self.run_case("tag_mismatch")
    def test_unexpected_blob_fails_closed(self):self.run_case("unexpected")
