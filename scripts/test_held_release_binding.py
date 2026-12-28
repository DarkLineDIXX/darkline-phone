"""Local synthetic fixtures only; no real authorization, network or publish."""
import copy
from datetime import datetime, timezone
from hashlib import sha256
import json
import unittest
import held_release_binding as m


def iso(s):
    return m.utc("2026-01-01T00:"+s+"Z")


def setup():
    assets={n:{"size":i+1,"sha256":"a"*64} for i,n in enumerate(sorted(m.ASSETS))}
    c={"schema":"darkline-held-release-challenge-v1","repo":m.REPO,"repository_id":"123",
       "source_commit":"a"*40,"control_commit":"b"*40,"release_target_commit":"b"*40,"run_id":"999","attempt":"1","job_id":"888",
       "nonce":"f"*64,"opened_utc":"2026-01-01T00:00:00Z","expires_utc":"2026-01-01T00:45:00Z",
       "signed_receipt_sha256":"b"*64,"certificate_sha256":"c"*64,"release_notes_sha256":"d"*64,"assets":assets,
       "publication_authorized":False,"public_release_approved":False}
    rr={"schema":"darkline-held-release-verified-evidence-v1","source_commit":c["source_commit"],
        "verification_control_commit":c["control_commit"],"release_target_commit":c["release_target_commit"],"verification_run_id":c["run_id"],
        "verification_run_attempt":c["attempt"],"signing_certificate_sha256":c["certificate_sha256"],
        "verified_exact_bytes":assets,"signed_emulator_verification_passed":True,"source_bundle_digest_verified":True,
        "verification_only":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,
        "physical_device_runtime_verified":False,"signed_apk_retained_in_ci_workspace_only":True,"signed_apk_publicly_uploaded":False}
    rb=json.dumps(rr).encode(); c["signed_receipt_sha256"]=sha256(rb).hexdigest()
    b=json.dumps(c).encode()
    # Hypothetical test record exists only in process memory; not user approval.
    r={k:copy.deepcopy(c[k]) for k in ("run_id","attempt","job_id","source_commit","control_commit","release_target_commit","nonce","certificate_sha256","assets","expires_utc","release_notes_sha256")}
    r.update({"schema":"darkline-post-verification-publication-authorization-v1",
              "decision":"publish-exact-held-assets","challenge_sha256":sha256(b).hexdigest(),
              "hold_artifact_id":"777","hold_artifact_sha256":"d"*64})
    a={"id":777,"expired":False,"name":m.HOLD_ARTIFACT,"digest":"sha256:"+"d"*64,
       "workflow_run":{"id":999,"repository_id":123,"head_repository_id":123,"head_branch":"main","head_sha":c["control_commit"]},
       "created_at":"2026-01-01T00:03:00Z"}
    repo={"id":123,"full_name":m.REPO}; actor={"id":m.OWNER}; auth_sha="e"*40
    e={"ref":"refs/heads/"+m.branch(c),"deleted":False,"forced":False,"repository":repo,
       "sender":actor,"before":c["control_commit"],"after":auth_sha}
    commit={"sha":auth_sha,"parents":[{"sha":c["control_commit"]}]}
    run={"event":"push","path":m.AUTH_WORKFLOW,"repository":repo,"head_repository":repo,"head_branch":m.branch(c),
         "head_sha":auth_sha,"actor":actor,"triggering_actor":actor,
         "run_attempt":1,"status":"completed","conclusion":"success","created_at":"2026-01-01T00:04:00Z","updated_at":"2026-01-01T00:05:00Z"}
    held={"id":999,"run_attempt":1,"head_sha":c["control_commit"],"head_branch":"main","status":"in_progress",
          "path":m.HELD_WORKFLOW,"repository":repo,"head_repository":repo}
    job={"id":888,"run_id":999,"status":"in_progress"}
    return c,rb,b,r,a,e,commit,run,held,job,auth_sha


class DraftBindingTests(unittest.TestCase):
    def validate(self,x,now=iso("10:00")):
        c,rb,b,r,a,e,commit,run,held,job,sha=x
        m.validate_hold_receipt(c,rb)
        created=m.validate_record(c,b,r,a,now)
        self.assertEqual(m.validate_owner_event(c,e,commit,[m.AUTH_PATH],created,now),sha)
        m.validate_owner_run(c,run,sha,created,now)
        return m.validate_held_run(c,held,job,c["control_commit"],sha,sha,now,False,False)

    def test_hypothetical_valid_binding(self):
        self.assertEqual(self.validate(setup()),"eligible_for_separate_post_verification_decision_only")

    def test_mismatch_nonce_hash_source_attempt_and_approval_absence(self):
        for k,v in (("nonce","0"*64),("challenge_sha256","0"*64),("source_commit","0"*40),
                    ("control_commit","0"*40),("release_target_commit","0"*40),("attempt","2"),("job_id","987"),("certificate_sha256","0"*64),
                    ("decision","deny"),("decision",None),("hold_artifact_sha256","0"*64)):
            with self.subTest(k=k):
                x=setup();x[3][k]=v
                with self.assertRaises(m.Denied): self.validate(x)

    def test_wrong_assets(self):
        x=setup(); x[3]["assets"]["DarkLine-Phone.apk"]["size"]+=1
        with self.assertRaises(m.Denied): self.validate(x)

    def test_expired_and_replay(self):
        with self.assertRaises(m.Denied): self.validate(setup(),iso("45:00"))
        x=setup();x[4]["created_at"]="2025-12-31T23:59:59Z"
        with self.assertRaises(m.Denied): self.validate(x)
        x=setup();x[7]["created_at"]="2026-01-01T00:02:00Z"
        with self.assertRaises(m.Denied): self.validate(x)
        x=setup();x[7]["run_attempt"]=2
        with self.assertRaises(m.Denied): self.validate(x)

    def test_wrong_actor_and_non_success(self):
        for k in ("actor","triggering_actor"):
            x=setup();x[7][k]={"id":123456}
            with self.assertRaises(m.Denied): self.validate(x)
        x=setup();x[5]["sender"]={"id":123456}
        with self.assertRaises(m.Denied): self.validate(x)
        x=setup();x[7]["conclusion"]="skipped"
        with self.assertRaises(m.Denied): self.validate(x)

    def test_wrong_changed_paths_and_parent(self):
        c,rb,b,r,a,e,commit,run,held,job,sha=setup()
        with self.assertRaises(m.Denied):m.validate_owner_event(c,e,commit,[m.AUTH_PATH,".github/workflows/unsafe.yml"],iso("03:00"),iso("10:00"))
        commit["parents"]=[{"sha":"0"*40}]
        with self.assertRaises(m.Denied):m.validate_owner_event(c,e,commit,[m.AUTH_PATH],iso("03:00"),iso("10:00"))

    def test_revocation_and_ref_moves(self):
        c,rb,b,r,a,e,commit,run,held,job,sha=setup()
        for main,auth,tag,release in ((c["control_commit"],None,False,False),("0"*40,sha,False,False),
                                     (c["control_commit"],"0"*40,False,False),(c["control_commit"],sha,True,False),
                                     (c["control_commit"],sha,False,True)):
            with self.assertRaises(m.Denied):
                m.validate_held_run(c,held,job,main,auth,sha,iso("10:00"),tag,release)

    def test_timeout_no_approval_and_late_probe(self):
        tick=[0]; calls=[]
        def mono():return tick[0]
        def sleep(d):tick[0]+=d
        def none():calls.append(1);return None
        with self.assertRaises(m.Denied):m.wait_bounded(none,mono,sleep,25,10)
        self.assertEqual(tick[0],25);self.assertEqual(len(calls),3)
        tick[0]=0
        def late():tick[0]=30;return object()
        with self.assertRaises(m.Denied):m.wait_bounded(late,mono,sleep,25,10)

    def test_forbidden_early_flags_and_duplicate_keys(self):
        x=setup();x[0]["publication_authorized"]=True
        with self.assertRaises(m.Denied):self.validate(x)
        with self.assertRaises(m.Denied):m.strict_json(b'{"nonce":"a","nonce":"b"}')
        with self.assertRaises(m.Denied):m.strict_json(b'{"v":NaN}')

    def test_failed_receipt_cannot_start_hold(self):
        c,rb,*_=setup()
        changed=json.loads(rb);changed["signed_emulator_verification_passed"]=False
        rb=json.dumps(changed).encode();c["signed_receipt_sha256"]=sha256(rb).hexdigest()
        with self.assertRaises(m.Denied):m.validate_hold_receipt(c,rb)


if __name__=="__main__":
    unittest.main()

