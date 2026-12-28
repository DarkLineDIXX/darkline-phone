#!/usr/bin/env python3
"""Small synthetic patch-scope fail-closed fixtures, not real runtime evidence."""
import datetime as dt,hashlib,json,unittest,copy
import held111_patch_binding as b
import held111_patch_evidence as e
import patch111_targeted as target
SRC="1"*40;CONTROL="2"*40;NOW=dt.datetime(2030,1,1,tzinfo=dt.timezone.utc)
def request():
    return {"schema":"darkline-1.1.1-patch-held-verification-request-v1","source_commit":SRC,
        "source_reviewed_for_patch_verification":True,"reviewed_source_paths":["app/build.gradle.kts"],"control_paths":["docs/RELEASE-1.1.1-PATCH-VERIFY-REQUEST.json","docs/RELEASE-NOTES-1.1.1-PATCH.md"],
        "verification_only":True,"verification_signing_authorized":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,
        "release_notes_base_sha256":"a"*64,"legal_documents_release_reviewed":True,"diagnostics_policy_version":"DP-DIAG-6","diagnostics_external_handoff_enabled":True,
        "legal_notice_revision":1,"legal_document_sha256":{p:"c"*64 for p in e.LEGAL_PATHS},"diagnostics_document_url":"https://github.com/DarkLineDIXX/darkline-phone/blob/"+SRC+"/docs/legal/diagnostics-consent-v6.md",
        "legal_policy_manifest_sha256":"d"*64,"legal_publication_mode":"reviewed-voluntary-test-report-outlook-no-third-party-data"}
class Tests(unittest.TestCase):
    def test_exact_scope(self):
        r=request();e.validate_request(r)
        for change in ({"public_release_approved":True},{"verification_signing_authorized":False},{"source_reviewed_for_patch_verification":False},{"diagnostics_external_handoff_enabled":False},{"legal_documents_release_reviewed":False},{"legal_publication_mode":"other"}):
            with self.assertRaises(b.Denied):e.validate_request(dict(r,**change))
    def test_target_method_exact(self):
        cls=target.LEGAL;method="legalSurfaceAcceptance"
        good=(f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n").encode()
        self.assertTrue(target.parse_one(good,cls,method)["actual_passed"])
        for v in (good.replace(b"CODE: 0",b"CODE: -3"),good.replace(b"OK (1 test)",b"OK (2 tests)"),good.replace(method.encode(),b"other"),good+b"FAILURES!!!"):
            with self.assertRaises(ValueError):target.parse_one(v,cls,method)
    def test_actual_legal_keys(self):
        raw=("\n".join(sorted(target.LEGAL_KEYS))+"\nviewport_dp=320x640; system_night=false; app_theme=day\nlegal=320x640; luminance=200\n").encode()
        self.assertEqual(target.legal_evidence(raw),hashlib.sha256(raw).hexdigest())
        with self.assertRaises(ValueError):target.legal_evidence(raw.replace(b"legal_later_no_ack=true",b"legal_later_no_ack=false"))
        with self.assertRaises(ValueError):target.legal_evidence(b"font_scale=1.0\nlegal_controls_reachable=true\nlegal_large_font_ack=true\n",True)
        target.legal_evidence(b"font_scale=1.3\nlegal_controls_reachable=true\nlegal_large_font_ack=true\n",True)
    def test_runtime_no_full_claim(self):
        r=request()
        tests=[{"class":e.LEGAL_TEST,"method":"legalSurfaceAcceptance","actual_passed":True,"instrumentation_sha256":"a"*64,"legal_evidence_sha256":"b"*64,"settings_screenshot_sha256":"c"*64},
               *[{"class":e.DIAG,"method":m,"actual_passed":True,"instrumentation_sha256":"a"*64} for m in ("productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip")]]
        rt={"schema":"darkline-patch111-targeted-runtime-v1","source_commit":SRC,"api":"29","actual_test_results":tests,
            "actual_legal_acknowledgement_ui_passed":True,"diagnostics_external_handoff_enabled":True,"actual_diagnostics_per_report_consent_controls_passed":True,
            "actual_diagnostics_external_disabled_guard_passed":False,"diagnostic_report_sent_in_probe":False,"real_calls_performed":False,"physical_device_verified":False,
            "full_previous_release_regression_repeated":False,"public_release_approved":False,"actual_legal_large_font_passed":False}
        e.validate_runtime(r,rt,"29")
        for patch in ({"full_previous_release_regression_repeated":True},{"diagnostic_report_sent_in_probe":True},{"actual_test_results":tests[:-1]}):
            with self.assertRaises(b.Denied):e.validate_runtime(r,dict(rt,**patch),"29")
    def test_scoped_auth_not_full_gate(self):
        self.assertNotEqual(b.HELD_WORKFLOW,".github/workflows/held-release111-lean.yml")
        self.assertNotEqual(b.AUTH_PATH,"docs/POST-VERIFICATION-PUBLICATION-1.1.1-LEAN-AUTHORIZATION.json")
        self.assertEqual(b.branch({"run_id":"123","attempt":"1"}),"release111-patch-authorization/123-1")
if __name__=="__main__":unittest.main()
