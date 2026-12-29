#!/usr/bin/env python3
"""Pure synthetic fail-closed fixtures only — never actual release evidence."""
import copy, datetime as dt, json, unittest
import held120_candidate_binding as b
import held120_candidate_evidence as e
import held120_candidate_control as c
import patch120_targeted as t
import promote120_stable as s
from release_profile import VERSION,VERSION_CODE,OLD_VERSION,OLD_VERSION_CODE,OLD_SIZE,OLD_SHA
NOW=dt.datetime(2030,1,1,12,0,0,tzinfo=dt.timezone.utc)
stamp=lambda time:time.strftime("%Y-%m-%dT%H:%M:%SZ")
def dummy_matrix():
    return {api:[({"case":case,"class":"com.darkline.phone.telecom.PrismCallUiAndroidTest","method":"syntheticRendererVisualEvidence","variant":"prism-visual"} if case=="CALL_VISUAL" else {"case":case,"class":t.CASE_PREFIX[case]+case+"SyntheticTest","method":f"fixtureCheck{i}","variant":"default"})
        for case in sorted(t.REQUIRED[api]) for i in range(1 if api=="34" else t.MINIMUM.get(case,1))] for api in t.APIS}
def request():
    return {"schema":"darkline-1.2.0-candidate-held-verification-request-v1","source_commit":"1"*40,
        "source_reviewed_for_patch_verification":True,"reviewed_source_paths":["app/build.gradle.kts"],"control_paths":[c.REQUEST,c.NOTES],
        "verification_only":True,"verification_signing_authorized":True,"public_release_approved":False,"launch_stable_release":False,
        "publication_authorized":False,"release_notes_base_sha256":"a"*64,"legal_documents_release_reviewed":True,
        "diagnostics_policy_version":"DP-DIAG-6","diagnostics_external_handoff_enabled":True,"legal_notice_revision":3,
        "legal_document_sha256":{p:"c"*64 for p in e.LEGAL_PATHS},"diagnostics_document_url":"https://github.com/DarkLineDIXX/darkline-phone/blob/"+"1"*40+"/docs/legal/diagnostics-consent-v6.md",
        "legal_policy_manifest_sha256":"d"*64,"legal_publication_mode":"reviewed-voluntary-test-report-outlook-no-third-party-data","runtime_matrix":dummy_matrix()}
def synthetic_assets():
    return {x:{"size":4,"sha256":"a"*64} for x in b.ASSETS}
def challenge():
    return {"schema":"darkline-held-candidate-release120-challenge-v1","repo":b.REPO,"repository_id":e.RID,
        "source_commit":"1"*40,"control_commit":"2"*40,"release_target_commit":"2"*40,"run_id":"11","attempt":"1","job_id":"12",
        "nonce":"c"*64,"opened_utc":stamp(NOW-dt.timedelta(minutes=4)),"expires_utc":stamp(NOW+dt.timedelta(minutes=5)),
        "signed_receipt_sha256":"e"*64,"certificate_sha256":e.CERT,"release_notes_sha256":"f"*64,
        "assets":synthetic_assets(),"publication_authorized":False,"public_release_approved":False}
def artifact(ch,name,id,digest,created):
    return {"id":int(id),"name":name,"digest":"sha256:"+digest,"expired":False,
            "workflow_run":{"id":int(ch["run_id"]),"repository_id":int(e.RID),"head_repository_id":int(e.RID),
            "head_branch":b.VERIFY_BRANCH,"head_sha":ch["control_commit"]},
            "created_at":stamp(created)}
def draft():
    return {"schema":"darkline-120-owner-only-draft-receipt-v1","release_id":"9","source_commit":"1"*40,"control_commit":"2"*40,
        "tag":"v1.2.0","run_id":"11","attempt":"1","job_id":"12","challenge_sha256":"a"*64,"hold_artifact_id":"14",
        "hold_artifact_sha256":"b"*64,"owner_draft_authorization_commit":"3"*40,"owner_draft_workflow_run_id":"15",
        "assets":synthetic_assets(),"asset_ids":{n:str(i+1) for i,n in enumerate(sorted(b.ASSETS))},
        "release_notes_sha256":"c"*64,"certificate_sha256":e.CERT,"draft_only":True,"physical_device_verified":False,
        "public_release_approved":False,"unauthenticated_draft_api_and_apk_hidden":True,"actual_authenticated_draft_apk_bytes_verified":True,
        "created_utc":stamp(NOW-dt.timedelta(minutes=5)),"verified_utc":stamp(NOW-dt.timedelta(minutes=4))}
def physical(d):
    return {"source":"explicit-owner-manual-checklist","device_model":"Infinix X6855","android_api":36,
        "tested_apk_sha256":d["assets"][e.APK]["sha256"],"completed_utc":stamp(NOW-dt.timedelta(minutes=1)),
        "cases":{k:"PASS" for k in s.PHYSICAL_REQUIRED},"conditional":{k:"PASS" for k in s.CONDITIONAL}}
class Gates(unittest.TestCase):
    def test_bounded_framework_metadata_only(self):
        raw=b'java.lang.ArrayIndexOutOfBoundsException: secret content +998000000000\n'
        raw+=b'  at androidx.compose.ui.test.Example.refresh(Example.kt:93)\n  at android.view.accessibility.AccessibilityNodeInfo.getChild(AccessibilityNodeInfo.java:11)\n'
        raw+=b'  at malicious.unreviewed.Person.call(Private.java:8)\n'
        x=t.candidate_failure_summary(raw)
        self.assertEqual(x['bounded_framework_frames'],['androidx.compose.ui.test.Example.refresh(Example.kt:93)','android.view.accessibility.AccessibilityNodeInfo.getChild(AccessibilityNodeInfo.java:11)'])
        self.assertNotIn('secret',json.dumps(x));self.assertNotIn('+998',json.dumps(x));self.assertNotIn('malicious',json.dumps(x))
    def test_profile(self):
        self.assertEqual((VERSION,VERSION_CODE,OLD_VERSION,OLD_VERSION_CODE,OLD_SIZE,OLD_SHA),
            ("1.2.0",5,"1.1.2",4,29096733,"c1f2ac677478db82ccb67056c1e66623ea623f494c7dbebd747c3e2bc715f635"))
    def test_reviewed_matrix_no_missing_case_or_duplicate(self):
        m=dummy_matrix();self.assertEqual(t.validate_matrix(m),m)
        for alter in ("missing","duplicate","wrongclass","variant"):
            bad=copy.deepcopy(m)
            if alter=="missing":bad["29"]=[x for x in bad["29"] if x["case"]!="CALL_NOTIFICATION_POLICY"]
            elif alter=="duplicate":bad["29"].append(dict(bad["29"][0]))
            elif alter=="wrongclass":bad["29"][0]["class"]="com.other.NotTheApp"
            else:bad["29"][0]["variant"]="legal-day"
            with self.assertRaises(ValueError):t.validate_matrix(bad)
    def test_request_no_public_approval(self):
        e.validate_request(request())
        for change in ({"public_release_approved":True},{"publication_authorized":True},{"verification_signing_authorized":False},{"legal_notice_revision":2},{"diagnostics_policy_version":"DP-DIAG-5"}):
            with self.assertRaises(ValueError):e.validate_request(dict(request(),**change))
    def test_real_output_format_no_skip(self):
        row=request()["runtime_matrix"]["29"][0];cls=row["class"];method=row["method"]
        raw=(f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 1\n"
             f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n").encode()
        self.assertTrue(t.parse_one(raw,cls,method)["actual_passed"])
        for bad in (raw.replace(b"CODE: 0",b"CODE: -3"),raw+b"FAILURES!!!",raw.replace(b"OK (1 test)",b"OK (0 tests)")):
            with self.assertRaises(ValueError):t.parse_one(bad,cls,method)
    def test_draft_authorization_not_publish(self):
        ch=challenge();raw=e.js(ch);b.validate_challenge(ch,NOW)
        rec={k:ch[k] for k in ("run_id","attempt","job_id","source_commit","control_commit","release_target_commit","nonce","certificate_sha256","assets","expires_utc","release_notes_sha256")}
        rec.update(schema="darkline-post-verification-draft120-authorization-v1",decision="create-owner-only-draft-with-exact-held-assets",
            challenge_sha256=c.sha(raw),hold_artifact_id="14",hold_artifact_sha256="d"*64)
        meta=artifact(ch,b.HOLD_ARTIFACT,"14","d"*64,NOW-dt.timedelta(minutes=3))
        b.validate_record(ch,raw,rec,meta,NOW)
        for bad in (dict(rec,decision="publish-exact-held-assets"),dict(rec,source_commit="9"*40),dict(rec,hold_artifact_sha256="a"*64)):
            with self.assertRaises(ValueError):b.validate_record(ch,raw,bad,meta,NOW)
        meta2=copy.deepcopy(meta);meta2["workflow_run"]["head_branch"]="main"
        with self.assertRaises(ValueError):b.validate_record(ch,raw,rec,meta2,NOW)
        with self.assertRaises(ValueError):b.validate_record(ch,raw,rec,meta,NOW+dt.timedelta(minutes=6))
    def test_public_requires_exact_physical_owner_record(self):
        d=draft();p=physical(d);s.validate_draft_receipt(d);s.validate_physical(p,d,NOW)
        for change in ({"tested_apk_sha256":"e"*64},{"source":"emulator"},{"completed_utc":stamp(NOW-dt.timedelta(minutes=5))},{"android_api":35}):
            with self.assertRaises(ValueError):s.validate_physical(dict(p,**change),d,NOW)
        q=copy.deepcopy(p);q["cases"]["incoming_home_background"]="FAIL"
        with self.assertRaises(ValueError):s.validate_physical(q,d,NOW)
        q=copy.deepcopy(p);q["conditional"]["bluetooth_audio_route"]="NOT-TESTED"
        with self.assertRaises(ValueError):s.validate_physical(q,d,NOW)
        with self.assertRaises(ValueError):s.validate_draft_receipt(dict(d,public_release_approved=True))
        with self.assertRaises(ValueError):s.validate_draft_receipt(dict(d,actual_authenticated_draft_apk_bytes_verified=False))
        raw=e.js(d);digest="f"*64
        rec={k:d[k] for k in ("source_commit","control_commit","release_id","assets","asset_ids","certificate_sha256")}
        rec.update(schema="darkline-post-physical-publication120-authorization-v1",decision="publish-exact-draft-after-explicit-physical-acceptance",
          draft_receipt_sha256=c.sha(raw),draft_receipt_artifact_id="19",draft_receipt_artifact_sha256=digest,
          physical=p,public_notes_sha256="c"*64)
        meta=artifact(d,s.DRAFT_ARTIFACT,"19",digest,NOW-dt.timedelta(minutes=3))
        s.validate_approval(rec,d,raw,meta,NOW)
        for bad in (dict(rec,decision="draft-only"),dict(rec,draft_receipt_sha256="d"*64),dict(rec,physical=q)):
            with self.assertRaises(ValueError):s.validate_approval(bad,d,raw,meta,NOW)
    def test_public_notes_narrow_scope(self):
        d=draft();p=physical(d);p["conditional"]["wired_audio_route"]="UNSUPPORTED-ON-TEST-DEVICE"
        notes=s.public_notes(b"reviewed base",p)
        self.assertTrue(notes.startswith(b"reviewed base"));self.assertIn(b"exact signed APK SHA-256",notes)
        self.assertIn(b"wired_audio_route",notes);self.assertIn(b"No claim of all-device coverage",notes)
if __name__=="__main__":unittest.main()
