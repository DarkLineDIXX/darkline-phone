"""A verification request never authorizes production publication."""
import hashlib
import json
import pathlib
import runpy
import tempfile
import unittest

ROOT=pathlib.Path(__file__).parent
G=runpy.run_path(str(ROOT/"release-source-gate-v2.py"))
V=runpy.run_path(str(ROOT/"verify-stable-release-launch.py"))
COMMIT="1"*40
RUN="123"
FILES={"notices_sha256":"THIRD_PARTY_NOTICES.txt","inventory_sha256":"RELEASE-SOURCE-INVENTORY.json","runtime_signature_sha256":"RELEASE-RUNTIME-SIGNATURE.json","source_supplement_lock_sha256":"RELEASE-SOURCE-SUPPLEMENT-LOCK.json","approval_text_sha256":"RELEASE-APPROVAL.md","release_notes_sha256":"RELEASE-NOTES-1.0.md"}
class VerificationScope(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder=pathlib.Path(self.temp.name)
        self.record={"schema":"darkline-release-verification-request-v1","verification_only":True,"preflight_reviewed":True,"public_release_approved":False,"launch_stable_release":False,"security_acceptance_confirmed":False,"sdk_runtime_bound_to_build":False,"source_package_complete":False,"notices_complete":False,"source_inventory_reviewed":True,"source_notice_bytes_reviewed":True,"codec_rights_reviewed":True,"rebuild_inputs_verified":True,"hardware_support_unverified_acknowledged":True,"app_commit":COMMIT,"source_cache_run_id":RUN,"sdk_coordinate":G["COORD"],"source_bundle_sha256":"a"*64,"signing_certificate_sha256":"b"*64}
        for k,n in FILES.items():
            self.folder.joinpath(n).write_bytes(n.encode())
            self.record[k]=hashlib.sha256(n.encode()).hexdigest()
        for k in V["IDS"]:self.record[k]=RUN
        for k in V["DIGESTS"]:self.record[k]="c"*64
        self.write()
    def write(self):
        self.folder.joinpath("RELEASE-VERIFICATION-REQUEST.json").write_text(json.dumps(self.record))
    def check(self):
        return G["approval"](self.folder,COMMIT,RUN,True)
    def test_verification_request_only(self):
        self.assertIs(self.check()["public_release_approved"],False)
        self.assertIs(V["launch"](self.folder,"push","refs/heads/main","","","",True)["launch_stable_release"],False)
    def test_no_stable_record(self):
        with self.assertRaises(ValueError):G["approval"](self.folder,COMMIT,RUN)
    def test_copied_verification_not_stable(self):
        self.folder.joinpath("RELEASE-SOURCE-APPROVAL.json").write_text(json.dumps(self.record))
        with self.assertRaises(ValueError):G["approval"](self.folder,COMMIT,RUN)
    def test_public_true_rejected(self):
        self.record["public_release_approved"]=True;self.write()
        with self.assertRaises(ValueError):self.check()
    def test_launch_true_rejected(self):
        self.record["launch_stable_release"]=True;self.write()
        with self.assertRaises(ValueError):self.check()
    def test_security_claim_rejected(self):
        self.record["security_acceptance_confirmed"]=True;self.write()
        with self.assertRaises(ValueError):self.check()
    def test_completeness_claim_rejected(self):
        self.record["source_package_complete"]=True;self.write()
        with self.assertRaises(ValueError):self.check()
    def test_wrong_digest_rejected(self):
        self.folder.joinpath("THIRD_PARTY_NOTICES.txt").write_bytes(b"changed")
        with self.assertRaises(ValueError):self.check()
    def test_wrong_revision_rejected(self):
        with self.assertRaises(ValueError):G["approval"](self.folder,"2"*40,RUN,True)
    def test_untrusted_event_rejected(self):
        with self.assertRaises(ValueError):V["launch"](self.folder,"push","refs/heads/other","","","",True)

if __name__=="__main__":
    unittest.main()
