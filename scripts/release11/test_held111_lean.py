#!/usr/bin/env python3
"""Only synthetic fixtures. No actual release approval or network calls."""
import copy
import datetime as dt
import json
import unittest
import hashlib
import held111_lean_binding as b
import held111_lean_evidence as e
import held111_lean_control as control
from types import SimpleNamespace
from pathlib import Path

NOW=dt.datetime(2030,1,1,12,0,tzinfo=dt.timezone.utc)
SRC="1"*40
TARGET="2"*40
STAMP=lambda x:x.strftime("%Y-%m-%dT%H:%M:%SZ")


class BindingTests(unittest.TestCase):
    def fixture(self):
        c={"schema":"darkline-held-lean-release111-challenge-v1","repo":b.REPO,"repository_id":e.RID,
           "source_commit":SRC,"control_commit":TARGET,"release_target_commit":TARGET,
           "run_id":"100","attempt":"1","job_id":"200","nonce":"a"*64,
           "opened_utc":STAMP(NOW-dt.timedelta(minutes=1)),"expires_utc":STAMP(NOW+dt.timedelta(minutes=44)),
           "signed_receipt_sha256":"b"*64,"certificate_sha256":e.CERT,"release_notes_sha256":"c"*64,
           "assets":{n:{"size":1,"sha256":"d"*64} for n in b.ASSETS},
           "publication_authorized":False,"public_release_approved":False}
        raw=json.dumps(c).encode()
        r={"schema":"darkline-post-verification-publication111-lean-authorization-v1","decision":"publish-exact-held-assets",
           "challenge_sha256":hashlib.sha256(raw).hexdigest(),"hold_artifact_id":"333","hold_artifact_sha256":"e"*64}
        for k in ("run_id","attempt","job_id","source_commit","control_commit","release_target_commit","nonce","certificate_sha256","assets","expires_utc","release_notes_sha256"):
            r[k]=c[k]
        a={"id":333,"name":b.HOLD_ARTIFACT,"expired":False,"digest":"sha256:"+"e"*64,"created_at":STAMP(NOW),
           "workflow_run":{"id":100,"repository_id":int(e.RID),"head_repository_id":int(e.RID),"head_branch":"main","head_sha":TARGET}}
        return c,raw,r,a

    def test_exact_fixture(self):
        c,raw,r,a=self.fixture()
        self.assertEqual(len(c["assets"]),6)
        b.validate_record(c,raw,r,a,NOW)
        self.assertEqual(b.branch(c),"release111-lean-authorization/100-1")

    def test_mismatch_one_abi(self):
        c,raw,r,a=self.fixture();r=copy.deepcopy(r)
        r["assets"]["DarkLine-Phone.apk"]["sha256"]="f"*64
        with self.assertRaises(b.Denied):b.validate_record(c,raw,r,a,NOW)

    def test_old_version_schema_replay_and_target(self):
        for change in ({"schema":"darkline-post-verification-publication-authorization-v1"},{"schema":"darkline-post-verification-publication11-lean-authorization-v1"},{"attempt":"2"},{"release_target_commit":SRC},{"nonce":"f"*64}):
            c,raw,r,a=self.fixture();r.update(change)
            with self.assertRaises(b.Denied):b.validate_record(c,raw,r,a,NOW)

    def test_expired(self):
        c,raw,r,a=self.fixture()
        with self.assertRaises(b.Denied):b.validate_record(c,raw,r,a,NOW+dt.timedelta(minutes=45))

    def test_extra_or_missing_asset_and_early_flags(self):
        c,raw,r,a=self.fixture();c["assets"]["unexpected.apk"]={"size":1,"sha256":"d"*64}
        with self.assertRaises(b.Denied):b.validate_challenge(c,NOW)
        c,raw,r,a=self.fixture();c["public_release_approved"]=True
        with self.assertRaises(b.Denied):b.validate_challenge(c,NOW)

    def test_wait_timeout_or_invalid(self):
        tick=[0]
        def sleep(x):tick[0]+=x
        with self.assertRaises(b.Denied):b.wait_bounded(lambda:None,lambda:tick[0],sleep,3,1)
        tick[0]=0
        def invalid():raise b.Denied("bad approval")
        with self.assertRaises(b.Denied):b.wait_bounded(invalid,lambda:tick[0],sleep,3,1)


class UpgradeProofTests(unittest.TestCase):
    def fixture(self):
        new={"size":1234,"sha256":"d"*64}
        p={"schema":"darkline-patch111-signed-higher-version-upgrade-v1","api":"29","source_commit":SRC,"certificate_sha256":e.CERT,
           "application_id":"com.darkline.phone","old_version":"1.1.0","old_version_code":2,"old_apk":e.OLD,
           "new_version":"1.1.1","new_version_code":3,"new_abi":"universal","new_apk":new,
           "old_published_exact_installed":True,"signed_higher_version_upgrade_verified":True,"uid_retained":True,
           "dialer_and_screening_role_retained":True,"ui_markers_seeded_and_verified_before_upgrade":True,
           "ui_markers_verified_after_upgrade_reinstall_wrong_signer":True,"same_version_signed_reinstall_verified":True,
           "wrong_signature_same_version_rejected":True,"actual_upgrade_legal_notice_later_pending_reviewed_persisted":True,"same_version_reinstall_legal_notice_not_repeated":True,"diagnostic_report_sent_or_consent_granted_in_signed_probe":False,"uninstall_or_clear_used":False,"built_in_updater_installation_tested":False,
           "physical_device_runtime_verified":False,"real_calls_made":False,"private_credentials_accessed":False,
           "public_release_approved":False,"publication_authorized":False,
           "ui_markers_preserved":["vibration preference","encrypted screening rule","encrypted local caller label","encrypted speed dial"],
           "wrong_signature_certificate_sha256":"e"*64}
        for k in ("installed_sha256_after_upgrade","installed_sha256_after_same_version_reinstall","installed_sha256_after_wrong_signer"):p[k]=new["sha256"]
        return p,new

    def test_exact_upgrade_fixture(self):
        p,new=self.fixture();e.validate_upgrade(p,"29",SRC,new)

    def test_failed_markers_or_role(self):
        for change in ({"uid_retained":False},{"ui_markers_preserved":["vibration preference"]},{"dialer_and_screening_role_retained":False},{"uninstall_or_clear_used":True},{"installed_sha256_after_wrong_signer":"9"*64}):
            p,new=self.fixture();p.update(change)
            with self.assertRaises(b.Denied):e.validate_upgrade(p,"29",SRC,new)

    def test_wrong_old_new_or_overclaim(self):
        for change in ({"old_apk":{"size":1,"sha256":"f"*64}},{"new_abi":"arm64-v8a"},{"physical_device_runtime_verified":True},{"built_in_updater_installation_tested":True},{"actual_upgrade_legal_notice_later_pending_reviewed_persisted":False},{"diagnostic_report_sent_or_consent_granted_in_signed_probe":True},{"wrong_signature_certificate_sha256":e.CERT}):
            p,new=self.fixture();p.update(change)
            with self.assertRaises(b.Denied):e.validate_upgrade(p,"29",SRC,new)


class LeanSourceTests(unittest.TestCase):
    def test_actual_source_and_no_publication_flags(self):
        a={"size":12,"sha256":"a"*64};meta={"RELEASE-SOURCE-INVENTORY.json":"b"*64}
        r={"schema":"darkline-1.1.1-lean-held-verification-request-v1","source_commit":SRC,"source_reviewed_after_actual_engineering":True,"verification_only":True,"verification_signing_authorized":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,"source_archive":a,"metadata_sha256":meta,"legal_document_sha256":{x:"c"*64 for x in e.LEGAL_PATHS},"legal_documents_release_reviewed":True,"diagnostics_policy_version":"DP-DIAG-6","diagnostics_external_handoff_enabled":False,"legal_notice_revision":1,"diagnostics_document_url":"https://github.com/DarkLineDIXX/darkline-phone/blob/"+SRC+"/docs/legal/diagnostics-consent-v6.md","legal_policy_manifest_sha256":"f"*64,"legal_publication_mode":"disabled-pending-policy-review"}
        p={"schema":"darkline-1.1-lean-source-preview-v1","release_version":"1.1.1","release_version_code":3,"app_commit":SRC,"source_archive":a,"metadata_sha256":meta,"deterministic_two_archives_verified":True,"independent_archive_reopened":True,"actual_native_count":4,"native_sdk_compiled_or_reused":False,"source_package_complete":False,"public_release_approved":False,"publication_authorized":False,"current_unsigned":a}
        c={"schema":"darkline-1.1-lean-clean-rebuild-proof-v1","release_version":"1.1.1","release_version_code":3,"app_commit":SRC,"source_archive":a,"actual_archive_only_offline_build":True,"exact_zip_entry_payload_reproduced":True,"generated_vcs_metadata_absent_in_both":True,"exact_runtime_graph_and_selected_bytes_reproduced":True,"native_sdk_compiled_or_reused":False,"public_release_approved":False,"primary_unsigned":a}
        e.validate_source(r,p,c)
        lm={"schema":"darkline-legal-release-policy-v1","version":"1.1.1","legal_notice_revision":1,"diagnostics_policy_version":"DP-DIAG-6","publication_status":"reviewed-versioned-release","external_mail_mode":r["legal_publication_mode"],"diagnostics_external_handoff_enabled":False,"diagnostics_document_url":r["diagnostics_document_url"],"legal_document_sha256":r["legal_document_sha256"],"legal_clearance_asserted":False}
        e.validate_legal_manifest(r,lm)
        for bad in (dict(lm,publication_status="draft"),dict(lm,legal_clearance_asserted=True),dict(lm,diagnostics_external_handoff_enabled=True)):
            with self.assertRaises(b.Denied):e.validate_legal_manifest(r,bad)
        for patch in ({"verification_signing_authorized":False},{"publication_authorized":True},{"source_reviewed_after_actual_engineering":False},{"metadata_sha256":{}},{"legal_documents_release_reviewed":False},{"diagnostics_policy_version":"wrong"},{"legal_document_sha256":{}},{"legal_publication_mode":"reviewed-voluntary-test-report-outlook-no-third-party-data"}):
            with self.assertRaises(b.Denied):e.validate_source(dict(r,**patch),p,c)
        with self.assertRaises(b.Denied):e.validate_source(r,p,dict(c,exact_zip_entry_payload_reproduced=False))
        with self.assertRaises(b.Denied):e.validate_source(r,p,dict(c,generated_vcs_metadata_absent_in_both=False))
    def test_mandatory_actual_archive_status(self):
        r={"schema":"darkline-1.1-lean-actual-emulator-v1","api":"29","source_commit":SRC,
           "actual_baseline_diagnostics_privacy_passed":True,"actual_ui_four_variants_passed":True,"actual_backup_process_death_passed":True,"actual_legacy_archive_migration_passed":True,"actual_archived_message_state_migration_passed":True,"actual_legal_acknowledgement_ui_passed":True,"diagnostics_external_handoff_enabled":False,"actual_diagnostics_per_report_consent_controls_passed":False,"actual_diagnostics_external_disabled_guard_passed":True,"diagnostic_report_sent_in_probe":False,"sip_runtime_in_scope":False,"external_meet_call_performed":False,"physical_device_runtime_verified":False,"public_release_approved":False}
        base={"schema":"darkline-1.1-lean-baseline-proof-v1","actual_diagnostic_methods_passed":4,"actual_privacy_methods_passed":2,"actual_legacy_archive_migration_passed":True,"actual_archived_message_state_migration_passed":True,"baseline_passed":8,"public_release_approved":False}
        e.validate_runtime(r,base,"29",SRC,False)
        with self.assertRaises(b.Denied):e.validate_runtime(r,base,"29",SRC,True)
        with self.assertRaises(b.Denied):e.validate_runtime(dict(r,diagnostic_report_sent_in_probe=True),base,"29",SRC)
        with self.assertRaises(b.Denied):e.validate_runtime(dict(r,actual_archived_message_state_migration_passed=False),base,"29",SRC)
        with self.assertRaises(b.Denied):e.validate_runtime(r,dict(base,actual_diagnostic_methods_passed=3),"29",SRC)


class ResumeChecks(unittest.TestCase):
    class Device:
        def __init__(self,states,start="Status: ok\n",events=None):
            self.states=iter(states);self.events=iter(events or [""]*100)
            self.start=start;self.launches=0;self.stops=0
        def adb(self,*args,**kwargs):return SimpleNamespace(stdout=next(self.events,""))
        def shell(self,*args,**kwargs):
            if args[:2]==("am","force-stop"):self.stops+=1;return SimpleNamespace(stdout="",stderr="")
            if args[:2]==("am","start"):self.launches+=1;return SimpleNamespace(stdout=self.start,stderr="")
            return SimpleNamespace(stdout=next(self.states,""))
    def run_device(self,device):
        t=[0.]
        control.resume_main_activity(device,clock=lambda:t[0],sleep=lambda sec:t.__setitem__(0,t[0]+sec))
    def test_delayed_exact_main_activity(self):
        d=self.Device(["mResumedActivity: ActivityRecord{99 u0 com.android.launcher/.Launcher t1}",
                       "topResumedActivity=ActivityRecord{ab u0 com.darkline.phone/.ui.MainActivity t2}"])
        self.run_device(d);self.assertEqual((d.launches,d.stops),(1,1))
    def test_actual_old_style_resume(self):
        d=self.Device(["mResumedActivity: ActivityRecord{ab u0 com.darkline.phone/.ui.MainActivity t2}"])
        self.run_device(d);self.assertEqual(d.launches,1)
    def test_never_accept_other_activity_or_package(self):
        d=self.Device(["mResumedActivity: ActivityRecord{ab u0 com.darkline.phone/.ui.OtherActivity t2}"]*70)
        with self.assertRaises(b.Denied):self.run_device(d)
        self.assertEqual((d.launches,d.stops),(1,1))
    def test_start_error_rejected(self):
        d=self.Device([],start="Status: timeout\n")
        with self.assertRaises(b.Denied):self.run_device(d)
    def test_new_app_crash_rejected_even_if_resumed(self):
        d=self.Device(["mResumedActivity: ActivityRecord{ab u0 com.darkline.phone/.ui.MainActivity t2}"],
                      events=["","I am_crash: [0,123,com.darkline.phone,42,java.lang.Error]"])
        with self.assertRaises(b.Denied):self.run_device(d)
    def test_other_package_crash_not_confused(self):
        d=self.Device(["mResumedActivity: ActivityRecord{ab u0 com.darkline.phone/.ui.MainActivity t2}"],
                      events=["","I am_crash: [0,123,com.android.other,42,java.lang.Error]"])
        self.run_device(d)
    def test_immutable_harness_hash(self):
        control.upgrade_harness_bytes(Path(control.UPGRADE_HARNESS))

if __name__=="__main__":unittest.main()
