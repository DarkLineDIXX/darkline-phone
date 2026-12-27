"""Synthetic diagnostic extraction only; no actual Android calls."""
import pathlib
import runpy
import tempfile
import time
import unittest
import os
import xml.sax.saxutils as sx

M=runpy.run_path(str(pathlib.Path(__file__).with_name("collect-release-probe-failure.py")))
class FailureDiagnostic(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root=pathlib.Path(self.tmp.name)
        self.start=int(time.time())-1
    def make(self,cls=M["CASE_CLASS"],method=M["CASE_METHOD"],message="Locked live SIP redaction"):
        p=self.root/"result.xml"
        body="java.lang.AssertionError\n at com.darkline.phone.sip.SipLoopbackTest.probeActiveSipKeyguard(SipLoopbackTest.kt:217)\n at unrelated.Class.run(Secret.kt:1)"
        p.write_text(f'<testsuites><testcase classname="{cls}" name="{method}"><failure type="java.lang.AssertionError" message="{sx.escape(message)}">{sx.escape(body)}</failure></testcase></testsuites>')
        return p
    def collect(self):
        return M["collect"](self.root,self.start,"37.2",1)
    def test_exact_failure_message_and_frame(self):
        p=self.make()
        r=self.collect()
        self.assertFalse(r["actual_privacy_probe_passed"])
        row=r["fresh_matching_xml"][0]
        self.assertEqual(row["sha256"],M["hashlib"].sha256(p.read_bytes()).hexdigest())
        failure=row["reported_failure_nodes"][0]
        self.assertEqual(failure["message"],"Locked live SIP redaction")
        self.assertEqual(failure["test_frames"],["com.darkline.phone.sip.SipLoopbackTest.probeActiveSipKeyguard(SipLoopbackTest.kt:217)"])
    def test_other_method_not_retained(self):
        self.make(method="digestRegistrationOutgoingAndIncomingCallsWithRemoteTone")
        self.assertEqual(self.collect()["fresh_matching_xml"],[])
    def test_stale_not_retained(self):
        p=self.make();os.utime(p,(self.start-5,self.start-5))
        self.assertEqual(self.collect()["fresh_matching_xml"],[])
    def test_dtd_not_parsed(self):
        p=self.make();p.write_text('<!DOCTYPE test [<!ENTITY x "foo">]>'+p.read_text())
        self.assertEqual(self.collect()["fresh_matching_xml"],[])
    def test_secret_redaction(self):
        s=M["sanitize"]("synthetic PIN=7531 password=abcdef sip:user@10.0.2.2 /home/runner/private foo\x1b")
        for x in ("7531","abcdef","sip:user","10.0.2.2","/home/runner/private","\x1b"):
            self.assertNotIn(x,s)
    def test_missing_xml_remains_failure(self):
        r=self.collect()
        self.assertFalse(r["public_release_approved"])
        self.assertFalse(r["signed_release_runtime_verified"])
        self.assertFalse(r["actual_privacy_probe_passed"])
        self.assertEqual(r["exit_status"],1)
        self.assertEqual(r["fresh_matching_xml"],[])

if __name__=="__main__":
    unittest.main()
