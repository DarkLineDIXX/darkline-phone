"""Synthetic tests only; never create production approval, key or APK."""
import hashlib,importlib.util,json,pathlib,subprocess,tempfile,unittest,zipfile,tarfile,io
P=pathlib.Path(__file__).with_name("release-source-gate-v2.py")
S=importlib.util.spec_from_file_location("gate",P);g=importlib.util.module_from_spec(S);S.loader.exec_module(g)
class GateTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.p=pathlib.Path(self.tmp.name);self.app=self.p/"repo";self.cache=self.p/"reviewed";self.review=self.p/"review"
        for p in (self.app,self.cache,self.review):p.mkdir()
        subprocess.run(["git","init","-q",str(self.app)],check=True)
        (self.app/"source.kt").write_text("synthetic Kotlin source\n")
        subprocess.run(["git","-C",str(self.app),"add","source.kt"],check=True)
        (self.cache/"code.c").write_text("/* synthetic production source */\n")
        self.commit="1"*40;self.run="123"
        self.inventory={"schema":"darkline-corresponding-source-inventory-v1","app_commit":self.commit,"source_cache_run_id":self.run,"excluded_app_paths":{},"files":[self.row("app/source.kt",self.app/"source.kt"),self.row("cache/code.c",self.cache/"code.c")]}
        self.write("RELEASE-SOURCE-INVENTORY.json",self.inventory);(self.review/"THIRD_PARTY_NOTICES.txt").write_text("SYNTHETIC notice only")
    def row(self,n,p):
        return {"path":n,"size":p.stat().st_size,"sha256":g.digest(p),"mode":420}
    def write(self,name,obj):
        (self.review/name).write_text(json.dumps(obj))
    def test_deterministic_bundle_and_fail_closed_mutation(self):
        rows=g.entries(self.app,self.cache,self.inventory,self.commit,self.run)
        one=self.p/"one.tar.gz";two=self.p/"two.tar.gz"
        for out in (one,two):g.make_bundle(out,rows,self.review/"RELEASE-SOURCE-INVENTORY.json",self.review/"THIRD_PARTY_NOTICES.txt")
        self.assertEqual(g.digest(one),g.digest(two))
        (self.cache/"code.c").write_text("modified")
        with self.assertRaises(ValueError):g.entries(self.app,self.cache,self.inventory,self.commit,self.run)
    def test_no_unreviewed_source_or_media_or_escape(self):
        (self.cache/"extra.c").write_text("not declared")
        with self.assertRaises(ValueError):g.entries(self.app,self.cache,self.inventory,self.commit,self.run)
        for n in ("cache/../escape","cache/file.mp3","cache/file.wav","cache/archive.zip","app/file.jks","cache/unsafe.jar"):
            with self.assertRaises(ValueError):g.safe(n)
    def test_approval_missing_false_wrong_commit_and_notice_hash(self):
        with self.assertRaises(ValueError):g.approval(self.review,self.commit,self.run)
        for n in ("RELEASE-APPROVAL.md","RELEASE-NOTES-1.0.md","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json"):(self.review/n).write_text("SYNTHETIC test only")
        a={"schema":"darkline-release-source-approval-v2","app_commit":self.commit,"source_cache_run_id":self.run,"sdk_coordinate":g.COORD,**dict.fromkeys(g.FLAGS,True),"source_bundle_sha256":"2"*64,"signing_certificate_sha256":"3"*64}
        for field,n in (("inventory_sha256","RELEASE-SOURCE-INVENTORY.json"),("runtime_signature_sha256","RELEASE-RUNTIME-SIGNATURE.json"),("source_supplement_lock_sha256","RELEASE-SOURCE-SUPPLEMENT-LOCK.json"),("notices_sha256","THIRD_PARTY_NOTICES.txt"),("approval_text_sha256","RELEASE-APPROVAL.md"),("release_notes_sha256","RELEASE-NOTES-1.0.md")):a[field]=g.digest(self.review/n)
        self.write("RELEASE-SOURCE-APPROVAL.json",a); self.assertEqual(g.approval(self.review,self.commit,self.run),a)
        with self.assertRaises(ValueError):g.approval(self.review,"4"*40,self.run)
        a["codec_rights_reviewed"]=False;self.write("RELEASE-SOURCE-APPROVAL.json",a)
        with self.assertRaises(ValueError):g.approval(self.review,self.commit,self.run)
        a["codec_rights_reviewed"]=True;self.write("RELEASE-SOURCE-APPROVAL.json",a)
        (self.review/"THIRD_PARTY_NOTICES.txt").write_text("modified")
        with self.assertRaises(ValueError):g.approval(self.review,self.commit,self.run)
    def test_candidate_archive_inventory_and_tamper(self):
        folder=self.p/"candidate";folder.mkdir()
        files={"app-src/source.kt":(self.app/"source.kt").read_bytes(),"native-cache/code.c":(self.cache/"code.c").read_bytes(),"evidence/sdk.json":b"{}"}
        m={"schema":"darkline-corresponding-source-candidate-v1","app_commit":self.commit,"sdk_aar_sha256":"2"*64,**dict.fromkeys(("native_4abi_aar_chain_verified","archived_source_only_stage_reproduced","same_source_debug_emulator_evidence_included","actual_resolved_runtime_metadata_and_notice_texts_included"),True),**dict.fromkeys(("source_package_complete","notices_complete","public_release_approved","signed_release_runtime_verified","physical_device_runtime_verified"),False),"excluded_superseded_components":["sqlite3","mbedtls-sha256"],"omitted_general_purpose_binary_tools":[{"path":"gradle/wrapper/gradle-wrapper.jar","git_blob_sha":"3"*40,"reason":"regenerate exact wrapper"}],"files":{n:{"sha256":hashlib.sha256(b).hexdigest(),"size":len(b),"mode":"0o644"} for n,b in files.items()}}
        mname="SOURCE-CANDIDATE-MANIFEST.json";(folder/mname).write_text(json.dumps(m));files[mname]=(folder/mname).read_bytes()
        (folder/"THIRD_PARTY_NOTICES-CANDIDATE.txt").write_text("synthetic notice")
        arc=folder/"DarkLine-Phone-1.0.0-engineering-source.tar.gz"
        with tarfile.open(arc,"w:gz") as t:
            for n,b in files.items():
                e=tarfile.TarInfo(n);e.size=len(b);e.mode=420;t.addfile(e,io.BytesIO(b))
        (folder/"SOURCE-CANDIDATE-SHA256SUMS").write_text("".join(g.digest(f)+"  "+f.name+"\n" for f in folder.iterdir()))
        got,excluded,proof=g.source_candidate(folder,self.commit)
        self.assertEqual(set(got),{"app/source.kt","cache/code.c"})
        self.assertIn("app/gradle/wrapper/gradle-wrapper.jar",excluded)
        self.assertEqual(proof["engineering_candidate_aar_sha256"],"2"*64)
        (folder/mname).write_text("{}")
        with self.assertRaises((ValueError,KeyError)):g.source_candidate(folder,self.commit)

    def test_runtime_signature_local_digest_changes_but_external_does_not(self):
        reports=self.p/"reports";reports.mkdir()
        def actual(localsha,extsha,apksha,external_observations=None,local_observations=None,invalid_count=False):
            ext="example:artifact:1.0";lname="linphone-sdk.aar";ename="external.jar"
            lk=g.COORD+"/"+lname+"/"+localsha;ek=ext+"/"+ename+"/"+extsha
            def artifact(c,n,h,variants):
                obs=variants if variants is not None else [{"variant":"release","attributes":{}}]
                return {"coordinate":c,"filename":n,"sha256":h,"size":123,"variant":obs[0]["variant"],"attributes":obs[0]["attributes"],"variant_observations":obs,"resolution_occurrence_count":len(obs)+(1 if invalid_count else 0),"native_entries":{},"embedded_legal_entries":0}
            arts={lk:artifact(g.COORD,lname,localsha,local_observations),ek:artifact(ext,ename,extsha,external_observations)}
            comps={g.COORD:{"coordinate":g.COORD,"artifact_ids":[lk],"pom_metadata":{}},ext:{"coordinate":ext,"artifact_ids":[ek],"pom_metadata":{}}}
            base={"app_commit":self.commit,"configuration":"releaseRuntimeClasspath","graph_artifact_inventory_verified":True,"actual_runtime_corresponding_source_and_notices_verified":False,"source_sdk_aar_sha256":localsha,"app_apk_sha256":apksha,"artifacts":arts,"components":comps,"resolved_dependency_edges":[]}
            (reports/"resolved-runtime-inventory.json").write_text(json.dumps(base))
            (reports/"runtime-notices-index.json").write_text(json.dumps({"app_commit":self.commit,"artifact_notices":{lk:[],ek:[]},"embedded_source_and_notice_audit_complete":False}))
            (reports/"apk-library-inventory.json").write_text(json.dumps({"app_commit":self.commit,"sdk_aar_sha256":localsha,"apk_sha256":apksha,"public_release_approved":False,"unmapped_native_libraries":[],"native_libraries":{abi+"/libsample.so":{"candidate_resolved_artifacts":[{"artifact_id":lk}]} for abi in g.ABIS}}))
            return g.runtime_signature(reports,self.commit,localsha,apksha)
        first=actual("2"*64,"3"*64,"4"*64)
        self.assertEqual(first,actual("5"*64,"3"*64,"6"*64))
        self.assertNotEqual(first,actual("5"*64,"7"*64,"6"*64))
        a={"variant":"release","attributes":{}};b={"variant":"runtime","attributes":{"usage":"java-runtime"}}
        two=actual("2"*64,"3"*64,"4"*64,[a,b])
        self.assertEqual(two,actual("5"*64,"3"*64,"6"*64,[b,a]))
        self.assertNotEqual(first,two)
        self.assertNotEqual(two,actual("5"*64,"3"*64,"6"*64,[a,b,b]))
        self.assertNotEqual(first,actual("5"*64,"3"*64,"6"*64,local_observations=[a,b]))
        with self.assertRaises(ValueError):actual("5"*64,"3"*64,"6"*64,[a],invalid_count=True)
        with self.assertRaises(ValueError):g.observed_variants({"variant":"wrong","attributes":{},"variant_observations":[a],"resolution_occurrence_count":1})
        with self.assertRaises(ValueError):g.observed_variants({"variant":"release","attributes":{}})
    def test_only_exact_official_public_ca_paths_and_bytes(self):
        for path in g.PUBLIC_CA_PATHS:
            self.assertEqual(g.safe(path).as_posix(),path)
            with self.assertRaises(ValueError):g.public_ca_payload(path,b"-----BEGIN PRIVATE KEY-----\nnot a certificate\n")
        for path in ("cache/other/rootca.pem","supplement/rootca.pem","app/key.pem","native-cache/liblinphone/source/share/private.pem"):
            with self.assertRaises(ValueError):g.safe(path)
        with self.assertRaises(ValueError):g.public_ca_payload(next(iter(g.PUBLIC_CA_PATHS)),b"X"*g.PUBLIC_CA_SIZE)
    def test_signed_payload_binding(self):
        a=self.p/"unsigned.zip";b=self.p/"signed.zip"
        for p in (a,b):
            with zipfile.ZipFile(p,"w") as z:z.writestr("classes.dex",b"synthetic bytes")
        g.same_apk(a,b)
        with zipfile.ZipFile(b,"w") as z:z.writestr("classes.dex",b"modified")
        with self.assertRaises(ValueError):g.same_apk(a,b)
    def test_runtime_alias_gate_requires_exact_seven_bound_aliases(self):
        reports=self.p/"reports";reports.mkdir();rows=[];arts={}
        report={"sdk_aar_sha256":"2"*64,"unsigned_apk_sha256":"3"*64};lock="4"*64
        fields=("outer_classes","nested_classes","dex_entries","native_entries","resource_entries","asset_entries","unclassified_entries")
        for alias,via in g.ALIAS_CHAINS.items():
            row={"alias":alias,"dependency_chain":[alias]+via,"counterpart_has_classes":True,"alias_empty_with_reviewed_counterpart":True}
            for kind,coord,count in (("alias",alias,0),("counterpart",via[-1],1)):
                aid=coord+"/synthetic.jar/"+("5"*64);arts[aid]={"coordinate":coord,"size":20}
                row.update({kind+"_artifact_id":aid,kind+"_artifact_size":20,kind+"_source":{"coordinate":coord,"source_code_member_count":count},kind+"_inventory":{**dict.fromkeys(fields,0),"outer_classes":count,"own_runtime_payload_empty":count==0}})
            rows.append(row)
        path=reports/"resolved-runtime-inventory.json";path.write_text(json.dumps({"artifacts":arts}))
        alias_path=reports/"alias-class-source-correlation.json"
        a={"schema":"darkline-runtime-alias-class-source-correlation-v1","source_commit":self.commit,"configuration":"releaseRuntimeClasspath","resolved_runtime_inventory_sha256":g.digest(path),"source_supplement_lock_sha256":lock,"source_sdk_aar_sha256":report["sdk_aar_sha256"],"unsigned_apk_sha256":report["unsigned_apk_sha256"],"alias_count":7,"all_aliases_have_no_own_runtime_payload":True,"full_class_to_source_mapping_verified":False,"public_release_approved":False,"aliases":rows}
        alias_path.write_text(json.dumps(a));self.assertEqual(g.check_runtime_aliases(reports,self.commit,report,lock),g.digest(alias_path))
        rows[0]["alias_inventory"]["nested_classes"]=1
        alias_path.write_text(json.dumps(a))
        with self.assertRaises(ValueError):g.check_runtime_aliases(reports,self.commit,report,lock)
    def test_debug_privacy_gate_requires_actual_results_and_unchanged_bytes(self):
        reports=self.p/"reports";reports.mkdir();report={"sdk_aar_sha256":"2"*64,"unsigned_apk_sha256":"3"*64}
        for api in ("29","37.2"):
            base=reports/"runtime"/api;base.mkdir(parents=True);p=reports/"release-sip-probe"/api;p.mkdir(parents=True)
            b={"source_commit":self.commit,"aar_sha256":report["sdk_aar_sha256"],"debug_apk_sha256":"4"*64,"test_apk_sha256":"5"*64}
            (base/"runtime-acceptance.json").write_text(json.dumps(b))
            a={"source_commit":self.commit,"api":api,"aar_sha256":b["aar_sha256"],"debug_apk_sha256_before":b["debug_apk_sha256"],"unsigned_release_apk_sha256_before":report["unsigned_apk_sha256"],"original_test_apk_sha256":b["test_apk_sha256"],"overlay_test_apk_sha256":"6"*64,"exit_status":0,**dict.fromkeys(("actual_stale_dtmf_record_and_active_keyguard_test_passed","production_and_debug_apk_bytes_unchanged","test_overlay_restored"),True),**dict.fromkeys(("physical_device_runtime_verified","signed_release_runtime_verified","source_package_complete","public_release_approved"),False)}
            (p/"release-sip-privacy-proof.json").write_text(json.dumps(a))
            (p/"privacy-probe-result.xml").write_text('<testsuite><testcase classname="com.darkline.phone.sip.SipLoopbackTest" name="digestRegistrationOutgoingAndIncomingCallsWithRemoteToneAndPrivacyGuards"/></testsuite>')
        self.assertEqual(set(g.check_release_privacy(reports,self.commit,report)),{"29","37.2"})
        a["production_and_debug_apk_bytes_unchanged"]=False;(p/"release-sip-privacy-proof.json").write_text(json.dumps(a))
        with self.assertRaises(ValueError):g.check_release_privacy(reports,self.commit,report)
if __name__=="__main__":unittest.main()
