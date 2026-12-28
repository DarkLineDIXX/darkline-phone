import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

RUNNER=Path(__file__).with_name("emulator-acceptance.sh")
PRIVACY=Path(__file__).parent/"sdk-source/baseline-privacy-evidence.py"
LEAN=Path(__file__).parent/"release11/lean_baseline.py"
CASES=(("com.darkline.phone.media.ArchiveRetentionAndroidTest","workerExpiresOnlyAuthorizedEntriesWithoutArchiveScreenOrNewCommit"),("com.darkline.phone.telecom.CallNoticePrivacyAndroidTest","realNotificationNeverCarriesSyntheticCallerIdentifiers"))

CASES+=tuple(("com.darkline.phone.diagnostics.DiagnosticsAndroidTest",m) for m in ("productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip","crashMarkerRoundTripAndExplicitDiscard","collectorDoesNotExposeSensitiveIdentifiers"))
CASES+=(("com.darkline.phone.data.BackupRecoveryInstrumentationTest","legacyCallArchivesRemainReadableExportableAndExplicitlyRemovable"),("com.darkline.phone.data.BackupRecoveryInstrumentationTest","archivedMessageStatusPersistsAndOldBackupDefaultsUnread"))
class EmulatorAcceptanceTest(unittest.TestCase):
    def run_fixture(self, ui, backup, baseline=0, privacy='passed', legacy='passed', status_case='passed'):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            (root/"scripts").mkdir()
            shutil.copy(RUNNER,root/"scripts/emulator-acceptance.sh")
            (root/"scripts/sdk-source").mkdir()
            shutil.copy(PRIVACY,root/"scripts/sdk-source/baseline-privacy-evidence.py")
            (root/"scripts/release11").mkdir()
            shutil.copy(LEAN,root/"scripts/release11/lean_baseline.py")
            results=root/"app/build/outputs/androidTest-results";results.mkdir(parents=True)
            for index,(classname,method) in enumerate(CASES):
                if privacy=="missing" and index==0:continue
                if legacy=="missing" and method=="legacyCallArchivesRemainReadableExportableAndExplicitlyRemovable":continue
                if status_case=="missing" and method=="archivedMessageStatusPersistsAndOldBackupDefaultsUnread":continue
                suite=ET.Element("testsuite")
                case=ET.SubElement(suite,"testcase",classname=classname,name=method)
                if index==0 and privacy in ("skipped","failure"):ET.SubElement(case,privacy)
                if method=="legacyCallArchivesRemainReadableExportableAndExplicitlyRemovable" and legacy in ("skipped","failure"):ET.SubElement(case,legacy)
                if method=="archivedMessageStatusPersistsAndOldBackupDefaultsUnread" and status_case in ("skipped","failure"):ET.SubElement(case,status_case)
                ET.ElementTree(suite).write(results/(f"TEST-{index}-{classname}.xml"))
            gradle=root/"gradlew"
            gradle.write_text(f"#!/bin/bash\nexit {baseline}\n")
            gradle.chmod(0o755)
            (root/"scripts/emulator-smoke.sh").write_text("exit 0\n")
            for name,rc in (("ui",ui),("backup",backup)):
                folder=root/f"scripts/{name}-test"
                folder.mkdir()
                (folder/"run.sh").write_text(f"exit {rc}\n")
            result=subprocess.run(["bash","scripts/emulator-acceptance.sh"],cwd=root,
                                  capture_output=True,text=True,timeout=15)
            status=root/"app/build/acceptance/status.txt"
            return result.returncode,status.read_text() if status.exists() else None
    def test_all_pass(self):
        self.assertEqual(self.run_fixture(0,0),(0,"ui=0\nbackup=0\n"))
    def test_individual_failure_does_not_skip_following_suites(self):
        self.assertEqual(self.run_fixture(3,8),(1,"ui=3\nbackup=8\n"))
    def test_backup_failure_is_blocking(self):
        self.assertEqual(self.run_fixture(0,7),(1,"ui=0\nbackup=7\n"))
    def test_missing_skipped_or_failed_privacy_case_blocks_acceptance(self):
        for privacy in ("missing","skipped","failure"):
            with self.subTest(privacy=privacy):
                rc,status=self.run_fixture(0,0,privacy=privacy)
                self.assertNotEqual(rc,0)
                self.assertIsNone(status)
    def test_required_legacy_archive_migration_blocks_acceptance(self):
        for legacy in ("missing","skipped","failure"):
            with self.subTest(legacy=legacy):
                rc,status=self.run_fixture(0,0,legacy=legacy)
                self.assertNotEqual(rc,0)
                self.assertIsNone(status)
    def test_required_archive_status_migration_blocks_acceptance(self):
        for status_case in ("missing","skipped","failure"):
            with self.subTest(status_case=status_case):
                rc,status=self.run_fixture(0,0,status_case=status_case)
                self.assertNotEqual(rc,0)
                self.assertIsNone(status)
    def test_failed_baseline_does_not_claim_suite_success(self):
        rc, status=self.run_fixture(0,0,31)
        self.assertEqual(rc,31)
        self.assertIsNone(status)
if __name__=="__main__":
    unittest.main()
