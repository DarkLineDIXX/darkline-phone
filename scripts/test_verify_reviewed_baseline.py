"""Fail-closed tests for source-bound baseline workflow evidence."""
import io
import json
import pathlib
import runpy
import unittest
import zipfile

M = runpy.run_path(str(pathlib.Path(__file__).with_name("verify-reviewed-baseline.py")))
SOURCE = "a"*40
ROW = {"job_id": "2", "artifact_id": "3", "archive_sha256": "b"*64}
REPO = "DarkLineDIXX/darkline-phone"

def log():
    return ("\n".join([
        f"  ref: {SOURCE}",
        f"[command]/usr/bin/git checkout --progress --force {SOURCE}",
        "[command]/usr/bin/git log -1 --format=%H",
        SOURCE,
        "  system-image-api-level: 29",
        "Actual passing SIP loopback instrumentation result found.",
        f"SHA256 digest of uploaded artifact zip is {ROW['archive_sha256']}",
        "Artifact emulator-api-29.zip successfully finalized. Artifact ID 3",
        f"Artifact download URL: https://github.com/{REPO}/actions/runs/1/artifacts/3",
    ]) + "\n").encode()

def make_zip(status=b"ui=0\nbackup=0\nsip=0\n", skip=False):
    f = io.BytesIO()
    with zipfile.ZipFile(f, "w") as z:
        z.writestr("acceptance/status.txt", status)
        cases = {}
        pfx = "acceptance/baseline-privacy/"
        for key,(cls,method) in M["CASES"].items():
            extra = "<skipped/>" if skip else ""
            xml = f'<testsuites failures="0" errors="0"><testcase classname="{cls}" name="{method}">{extra}</testcase></testsuites>'.encode()
            z.writestr(pfx+key+".xml",xml)
            cases[key]={"classname":cls,"method":method,"xml":key+".xml","xml_sha256":M["sha"](xml),"passed":True}
        proof = {"schema":"darkline-baseline-privacy-tests-v1","cases":cases,"physical_device_runtime_verified":False,"signed_release_runtime_verified":False,"public_release_approved":False}
        z.writestr(pfx+"baseline-privacy-proof.json",json.dumps(proof))
        z.writestr("outputs/androidTest-results/connected/debug/TEST-foo.xml",'<testsuites failures="0" errors="0" tests="1" skipped="0"><testcase classname="com.darkline.phone.sip.SipLoopbackTest" name="digestRegistrationOutgoingAndIncomingCallsWithRemoteTone"/></testsuites>')
        for stage,method in (("seed","seedInterruptedRestore"),("recover","recoverAfterRealRestart")):
            z.writestr(f"backup-test/{stage}.txt", f"INSTRUMENTATION_STATUS: class=com.darkline.phone.data.BackupProcessRestartTest\nINSTRUMENTATION_STATUS: test={method}\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        z.writestr("backup-test/restart-evidence.txt","second stage asserts different PID")
        for variant in ("day","night","compact"):
            z.writestr(f"ui-test/{variant}/instrumentation.txt","OK (1 test)\nINSTRUMENTATION_CODE: -1\n")
            z.writestr(f"ui-test/{variant}/evidence.txt","no_call_session_or_log=true\n")
    return f.getvalue()

class ReviewedBaseline(unittest.TestCase):
    def verify_log(self, raw):
        M["check_log"](raw,SOURCE,"1","29",ROW)
    def verify_zip(self, raw):
        M["check_archive"](raw,{"archive_sha256":M["sha"](raw)})
    def test_exact_log(self):
        self.verify_log(log())
    def test_colored_log_is_parsed_without_rendering(self):
        colored=b"\n".join(b"\x1b[36;1m"+line+b"\x1b[0m" for line in log().split(b"\n"))
        self.verify_log(colored)
    def test_non_sgr_control_does_not_create_marker(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(b"  ref:",b"\x1b[2J  ref:"))
    def test_non_lf_control_does_not_create_marker(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(b"\n  system-image",b"\x0b  system-image"))
    def test_escape_flag_only_for_exact_job_log_endpoint(self):
        e="repos/DarkLineDIXX/darkline-phone/actions/jobs/3/logs"
        self.assertEqual(M["gh_command"](e),["gh","api","--allow-escape-sequences",e])
        for invalid in ("repos/Other/Repo/actions/jobs/3/logs",e+"?x=1","repos/DarkLineDIXX/darkline-phone/actions/runs/1","repos/DarkLineDIXX/darkline-phone/actions/artifacts/3/zip"):
            self.assertEqual(M["gh_command"](invalid),["gh","api",invalid])
    def test_wrong_checkout(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(SOURCE.encode(),b"c"*40))
    def test_wrong_api(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(b"system-image-api-level: 29",b"system-image-api-level: 37.2"))
    def test_wrong_upload_hash(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(b"b"*64,b"c"*64))
    def test_wrong_upload_id(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace(b"Artifact ID 3",b"Artifact ID 4"))
    def test_missing_head_echo(self):
        with self.assertRaises(ValueError):self.verify_log(log().replace((SOURCE+"\n  system-image").encode(),b"  system-image"))
    def test_exact_zip(self):
        self.verify_zip(make_zip())
    def test_failed_status(self):
        with self.assertRaises(ValueError):self.verify_zip(make_zip(b"ui=0\nbackup=1\nsip=0\n"))
    def test_skipped_privacy_case(self):
        with self.assertRaises(ValueError):self.verify_zip(make_zip(skip=True))
    def test_zip_digest_changed(self):
        with self.assertRaises(ValueError):M["check_archive"](make_zip(),ROW)

if __name__ == "__main__":
    unittest.main()
