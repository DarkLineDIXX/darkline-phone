#!/usr/bin/env python3
import unittest
from emulator_failure11 import summarize

class FailureSummaryTests(unittest.TestCase):
    def test_deidentified_failure(self):
        r=summarize(b'<testsuite><testcase classname="com.darkline.phone.diagnostics.DiagnosticsAndroidTest" name="probe"><failure type="java.lang.AssertionError" message="secret fixture value">secret fixture value\n at com.darkline.phone.diagnostics.DiagnosticsAndroidTest.probe(DiagnosticsAndroidTest.kt:88)\n at external.private.Class.run(Private.kt:7)</failure></testcase></testsuite>')
        self.assertEqual(r["case_count"],1)
        self.assertEqual(r["failures"][0]["app_frames"],[{"method":"com.darkline.phone.diagnostics.DiagnosticsAndroidTest.probe","file":"DiagnosticsAndroidTest.kt","line":88}])
        self.assertNotIn("secret",str(r))
        self.assertNotIn("Private.kt",str(r))
    def test_safe_identifiers(self):
        r=summarize(b'<testsuite><testcase classname="invalid name" name="not/a/method"><error type="oops data"/></testcase></testsuite>')
        self.assertEqual(r["failures"][0]["class"],"unclassified")
        self.assertEqual(r["failures"][0]["test"],"unclassified")
        self.assertEqual(r["failures"][0]["exception"],"unclassified")
    def test_stack_exception_without_message(self):
        r=summarize(b'<testsuite><testcase classname="ok" name="fine"><failure>java.lang.ExceptionInInitializerError: one-time value\nCaused by: java.util.regex.PatternSyntaxException: sensitive expression\n at com.darkline.phone.X.run(X.kt:7)</failure></testcase></testsuite>')
        self.assertEqual(r["failures"][0]["stack_exception_classes"],["java.lang.ExceptionInInitializerError","java.util.regex.PatternSyntaxException"])
        self.assertNotIn("one-time",str(r))
        self.assertNotIn("sensitive",str(r))
    def test_xml_abuse(self):
        with self.assertRaises(ValueError):summarize(b'<!DOCTYPE x [<!ENTITY a SYSTEM "file:///etc/passwd">]><x>&a;</x>')
    def test_passed_not_failure(self):
        self.assertEqual(summarize(b'<testsuite><testcase classname="ok" name="fine"/></testsuite>')["failures"],[])

if __name__=="__main__":
    unittest.main()
