import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

RUNNER=Path(__file__).with_name("emulator-acceptance.sh")

class EmulatorAcceptanceTest(unittest.TestCase):
    def run_fixture(self, ui, backup, sip, baseline=0):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            (root/"scripts").mkdir()
            shutil.copy(RUNNER,root/"scripts/emulator-acceptance.sh")
            (root/"app/build/outputs/androidTest-results").mkdir(parents=True)
            gradle=root/"gradlew"
            gradle.write_text(f"#!/bin/bash\nexit {baseline}\n")
            gradle.chmod(0o755)
            (root/"scripts/emulator-smoke.sh").write_text("exit 0\n")
            for name,rc in (("ui",ui),("backup",backup),("sip",sip)):
                folder=root/f"scripts/{name}-test"
                folder.mkdir()
                (folder/"run.sh").write_text(f"exit {rc}\n")
            result=subprocess.run(["bash","scripts/emulator-acceptance.sh"],cwd=root,
                                  capture_output=True,text=True,timeout=15)
            status=root/"app/build/acceptance/status.txt"
            return result.returncode,status.read_text() if status.exists() else None
    def test_all_pass(self):
        self.assertEqual(self.run_fixture(0,0,0),(0,"ui=0\nbackup=0\nsip=0\n"))
    def test_individual_failure_does_not_skip_following_suites(self):
        self.assertEqual(self.run_fixture(3,8,0),(1,"ui=3\nbackup=8\nsip=0\n"))
    def test_sip_failure_is_blocking(self):
        self.assertEqual(self.run_fixture(0,0,7),(1,"ui=0\nbackup=0\nsip=7\n"))
    def test_failed_baseline_does_not_claim_suite_success(self):
        rc, status=self.run_fixture(0,0,0,31)
        self.assertEqual(rc,31)
        self.assertIsNone(status)
if __name__=="__main__":
    unittest.main()
