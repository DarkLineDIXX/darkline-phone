#!/usr/bin/env python3
"""Small synthetic patch-scope fail-closed fixtures, not real runtime evidence."""
import datetime as dt,hashlib,json,unittest,copy,io,zipfile
import held112_patch_binding as b
import held112_patch_evidence as e
import patch112_targeted as target
import zxing112_source as zxing
SRC="1"*40;CONTROL="2"*40;NOW=dt.datetime(2030,1,1,tzinfo=dt.timezone.utc)
def request():
    return {"schema":"darkline-1.1.2-patch-held-verification-request-v1","source_commit":SRC,
        "source_reviewed_for_patch_verification":True,"reviewed_source_paths":["app/build.gradle.kts"],"control_paths":["docs/RELEASE-1.1.2-PATCH-VERIFY-REQUEST.json","docs/RELEASE-NOTES-1.1.2-PATCH.md"],
        "verification_only":True,"verification_signing_authorized":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,
        "release_notes_base_sha256":"a"*64,"legal_documents_release_reviewed":True,"diagnostics_policy_version":"DP-DIAG-6","diagnostics_external_handoff_enabled":True,
        "legal_notice_revision":2,"legal_document_sha256":{p:"c"*64 for p in e.LEGAL_PATHS},"diagnostics_document_url":"https://github.com/DarkLineDIXX/darkline-phone/blob/"+SRC+"/docs/legal/diagnostics-consent-v6.md",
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
               *[{"class":e.DIAG,"method":m,"actual_passed":True,"instrumentation_sha256":"a"*64} for m in ("productionActivityOpensAndProtectsPreview","actualPrivateProviderCarriesOnlyReviewedZip")],
               *[{"class":cls,"method":m,"actual_passed":True,"instrumentation_sha256":"a"*64} for cls,m in ((e.LEGAL_TEST,"ux112TargetedAcceptance"),(e.DEBUG,"exactCodeOpensLabAndNeverCalls"),(e.DEBUG,"countdownCanCancelAndSyntheticCallActionsStayLocal"),(e.CARD,"previewContainsSelectedFieldsOnly"),(e.PROVIDER,"missingOrInvalidContactNeverCreatesNativeCallPlan"),(e.VIDEO,"syntheticDocumentValidationAndPlaybackPreview"),(e.VIDEO,"missingDocumentShowsSafeFallback"))]]
        ux=next(x for x in tests if x["method"]=="ux112TargetedAcceptance")
        ux.update(ux112_evidence_sha256="c"*64,ux112_screenshot_sha256={n:"d"*64 for n in target.UX_IMAGES})
        rt={"schema":"darkline-patch112-targeted-runtime-v1","source_commit":SRC,"api":"29","actual_test_results":tests,
            "actual_legal_acknowledgement_ui_passed":True,"diagnostics_external_handoff_enabled":True,"actual_diagnostics_per_report_consent_controls_passed":True,
            "actual_diagnostics_external_disabled_guard_passed":False,"diagnostic_report_sent_in_probe":False,"real_calls_performed":False,"physical_device_verified":False,
            "full_previous_release_regression_repeated":False,"public_release_approved":False,"actual_legal_large_font_passed":False,"actual_changed_feature_ui_passed":True,"actual_debug_lab_local_only_passed":True,"actual_business_card_selection_passed":True,"actual_missing_provider_safe_plan_passed":True,"actual_video_preview_and_fallback_passed":True}
        e.validate_runtime(r,rt,"29")
        for patch in ({"full_previous_release_regression_repeated":True},{"diagnostic_report_sent_in_probe":True},{"actual_test_results":tests[:-1]}):
            with self.assertRaises(b.Denied):e.validate_runtime(r,dict(rt,**patch),"29")
    def test_dark_ux_actual_evidence(self):
        import struct
        png=b"\x89PNG\r\n\x1a\n"+b"0"*8+struct.pack(">II",360,640)+b"X"
        rows="\n".join(sorted(target.UX_KEYS))+"\nviewport_dp=360x640; system_night=false; app_theme=amoled\n"+"".join(n+"=360x640; luminance=20\n" for n in target.UX_IMAGES)
        imgs={n:png for n in target.UX_IMAGES}
        self.assertEqual(set(target.ux_evidence(rows.encode(),imgs,"37.2")["ux112_screenshot_sha256"]),set(target.UX_IMAGES))
        for bad in (rows.replace("app_theme=amoled","app_theme=dark"),rows.replace("updater112=360x640; luminance=20","updater112=360x640; luminance=180"),rows.replace("ux112_updater_text_contrast=true","ux112_updater_text_contrast=false")):
            with self.assertRaises(ValueError):target.ux_evidence(bad.encode(),imgs,"37.2")
    def test_zxing_freezes_source_transport_and_members(self):
        with self.assertRaises(ValueError):zxing.checked_fetch(zxing.SOURCE,lambda _:b"not reviewed source")
        with self.assertRaises(ValueError):zxing.extend({"components":[],"artifacts":[]},{},{},{},{})
        for name in ("../../bad.java","com/google/zxing/unknown.bin","META-INF/not-reviewed.txt"):
            bts=io.BytesIO()
            with zipfile.ZipFile(bts,"w") as z:z.writestr(name,b"synthetic fixture")
            with self.assertRaises(ValueError):zxing.source_members(bts.getvalue())
    def test_scoped_auth_not_full_gate(self):
        self.assertNotEqual(b.HELD_WORKFLOW,".github/workflows/held-release111-lean.yml")
        self.assertNotEqual(b.AUTH_PATH,"docs/POST-VERIFICATION-PUBLICATION-1.1.2-LEAN-AUTHORIZATION.json")
        self.assertEqual(b.branch({"run_id":"123","attempt":"1"}),"release112-patch-authorization/123-1")
if __name__=="__main__":unittest.main()
