"""Synthetic stable launch tests only: no real approval, key, APK or network."""
import hashlib,importlib.util,json,pathlib,tempfile,unittest,zipfile
P=pathlib.Path(__file__).with_name("verify-stable-release-launch.py")
S=importlib.util.spec_from_file_location("launch",P);m=importlib.util.module_from_spec(S);S.loader.exec_module(m)
class LaunchTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.p=pathlib.Path(self.tmp.name)
        self.a={"schema":"darkline-release-source-approval-v2","app_commit":"a"*40,"sdk_coordinate":m.gate.COORD,**dict.fromkeys(m.gate.FLAGS,True),"source_bundle_sha256":"b"*64,"signing_certificate_sha256":"c"*64,"launch_stable_release":True,**{k:str(i+1) for i,k in enumerate(m.IDS)},**dict.fromkeys(m.DIGESTS,"d"*64)}
        for k,n in (("notices_sha256","THIRD_PARTY_NOTICES.txt"),("inventory_sha256","RELEASE-SOURCE-INVENTORY.json"),("runtime_signature_sha256","RELEASE-RUNTIME-SIGNATURE.json"),("source_supplement_lock_sha256","RELEASE-SOURCE-SUPPLEMENT-LOCK.json"),("approval_text_sha256","RELEASE-APPROVAL.md"),("release_notes_sha256","RELEASE-NOTES-1.0.md")):
            f=self.p/n;f.write_text("synthetic");self.a[k]=m.gate.digest(f)
    def put(self):(self.p/"RELEASE-SOURCE-APPROVAL.json").write_text(json.dumps(self.a))
    def launch(self,event="push",ref="refs/heads/main",accepted="",source="",arm=""):return m.launch(self.p,event,ref,accepted,source,arm)
    def test_absent_or_false_approval_never_launches(self):
        with self.assertRaises(ValueError):self.launch()
        self.a["launch_stable_release"]=False;self.put()
        with self.assertRaises(ValueError):self.launch()
        self.a["launch_stable_release"]=True;self.a["codec_rights_reviewed"]=False;self.put()
        with self.assertRaises(ValueError):self.launch()
    def test_manually_bound_ids_and_only_main_push(self):
        self.put();self.assertEqual(self.launch(),self.a)
        for e,r in (("pull_request","refs/heads/main"),("push","refs/heads/other")):
            with self.assertRaises(ValueError):self.launch(e,r)
        with self.assertRaises(ValueError):self.launch("workflow_dispatch",accepted="true",source="999",arm="2")
        with self.assertRaises(ValueError):self.launch("workflow_dispatch",accepted="false",source="1",arm="2")
        self.assertEqual(self.launch("workflow_dispatch",accepted="true",source="1",arm="2"),self.a)
        self.a["clean_rebuild_run_id"]="bad";self.put()
        with self.assertRaises(ValueError):self.launch()
    def test_metadata_exact_trusted_run(self):
        r={"id":3,"head_branch":"main","repository":{"full_name":m.REPO},"head_repository":{"full_name":m.REPO},"status":"completed","conclusion":"success","event":"push","path":m.WORKFLOW,"head_sha":"e"*40}
        a={"id":4,"name":m.ARTIFACT,"expired":False,"size_in_bytes":100,"digest":"sha256:"+self.a["clean_rebuild_artifact_sha256"],"workflow_run":{"id":3,"head_sha":r["head_sha"]}}
        m.metadata(self.a,r,a,m.REPO)
        r["conclusion"]="failure"
        with self.assertRaises(ValueError):m.metadata(self.a,r,a,m.REPO)
        r["conclusion"]="success";a["workflow_run"]["id"]=999
        with self.assertRaises(ValueError):m.metadata(self.a,r,a,m.REPO)
    def test_clean_evidence_linked_prerequisites_and_actual_pass(self):
        def encode(o):return json.dumps(o).encode()
        r={"source_sha":self.a["app_commit"],"source_cache_run_id":"1","native_run_id":"2","actual_native_install_attested":True}
        q=encode(r)
        c={"app_commit":self.a["app_commit"],"aar_sha256":"f"*64,"files":{"prerequisite-runs.json":m.sha(q)}};d=encode(c)
        p={"app_commit":self.a["app_commit"],"source_archive_run_id":"5","source_artifact_id":"6","archive_zip_sha256":self.a["reviewed_engineering_source_archive_sha256"],"arm64_original_run_id":"2","original_aar_sha256":"e"*64,"rebuilt_aar_sha256":"f"*64,"original_unsigned_apk_sha256":"e"*64,"rebuilt_unsigned_apk_sha256":"f"*64,"aar_byte_identical":False,"unsigned_apk_byte_identical":False,"files":{"sdk-derived-chain.json":m.sha(d)},**dict.fromkeys(("exact_app_git_tree_verified","clean_archive_rebuild_verified","all_four_abi_installs_verified","local_source_aar_verified","app_unsigned_build_verified","android_emulator_runtime_verified"),True),**dict.fromkeys(("source_package_complete","notices_complete","public_release_approved","signed_release_runtime_verified","physical_device_runtime_verified"),False)}
        z=self.p/"proof.zip"
        def package():
            raw=encode(p);self.a["clean_rebuild_proof_sha256"]=m.sha(raw)
            with zipfile.ZipFile(z,"w") as f:
                for n,b in (("clean-archive-rebuild-proof.json",raw),("sdk-derived-chain.json",d),("prerequisite-runs.json",q)):f.writestr("engineering-reports/"+n,b)
            self.a["clean_rebuild_artifact_sha256"]=m.gate.digest(z)
        package();self.assertEqual(m.evidence(self.a,z),p)
        p["clean_archive_rebuild_verified"]=False;package()
        with self.assertRaises(ValueError):m.evidence(self.a,z)
        p["clean_archive_rebuild_verified"]=True;p["app_commit"]="b"*40;package()
        with self.assertRaises(ValueError):m.evidence(self.a,z)
if __name__=="__main__":unittest.main()
