#!/usr/bin/env python3
"""Create exact text proof only from actual lean universal same-run signed evidence.
No approval record, Git write, draft release, publication or key access here.
"""
import argparse,datetime as dt,hashlib,json,secrets,shutil,re
from pathlib import Path
import held111_lean_binding as b
from release_profile import VERSION,VERSION_CODE,OLD_VERSION,OLD_VERSION_CODE,OLD_SIZE,OLD_SHA,require_patch,LEGAL_REVISION
require_patch()

CERT="4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415"
OLD={"size":OLD_SIZE,"sha256":OLD_SHA}
LEGAL_PATHS={"docs/legal/"+x for x in ("README.md","terms.md","privacy.md","diagnostics-consent.md","diagnostics-consent-v6.md")}
LEGAL_MANIFEST="docs/legal/release-policy.json"
MAIL_MODES={True:"reviewed-voluntary-test-report-outlook-no-third-party-data",False:"disabled-pending-policy-review"}
RID="1513442123";APIS=("29","37.2");MAX_APK=220*1024*1024
APK="DarkLine-Phone.apk";PROVENANCE="release-build-provenance.json";STATIC="signed-universal-static-proof.json"
PROOF_FILES={STATIC,"signed-upgrade-29.json","signed-upgrade-37.2.json","source-review-preview.json","clean-rebuild-proof.json",PROVENANCE}
RECEIPT="release111-verification-receipt.json";CHALLENGE="held-release111-challenge.json"
need=b.need
def sha(raw):return hashlib.sha256(raw).hexdigest()
def row(path):
    need(path.is_file() and not path.is_symlink(),"regular evidence or asset")
    with path.open("rb") as f:return {"size":path.stat().st_size,"sha256":hashlib.file_digest(f,"sha256").hexdigest()}
def read(path):return b.strict_json(path.read_bytes())
def js(x):return (json.dumps(x,sort_keys=True,indent=2)+"\n").encode()
def validate_signed_static(p,source,new,unsigned=None):
    need(p["schema"]=="darkline-1.1-universal-apk-verification-v1" and p["source_commit"]==source and
         p["application_id"]=="com.darkline.phone" and p["version"]==VERSION and p["version_code"]==VERSION_CODE and p["min_sdk"]==29 and
         set(p["abis"])==b.ABIS and p["signed"]==new and 0<new["size"]<=MAX_APK and p["certificate_sha256"]==CERT,
         "exact universal owner signed APK")
    need(set(p["native"])=={"lib/"+abi+"/libandroidx.graphics.path.so" for abi in b.ABIS},"only reviewed four graphics native entries")
    for k in ("v2","v3","zipalign_16k","equal_unsigned_zip_payload","all_signed_static_verified","exact_reviewed_native_origins","generated_vcs_metadata_absent","no_sip_sdk_runtime"):need(p[k] is True,"actual static gate "+k)
    for k in ("physical_device_runtime_verified","public_release_approved","api24_27_runtime_verified"):need(p[k] is False,"actual static scope "+k)
    if VERSION in ("1.1.2","1.2.0"):
        need(p["actual_optional_nfc_hce_and_scoped_microphone_permissions_verified"] is True,"actual optional NFC/HCE and scoped microphone permissions")
        if unsigned is not None:need(unsigned["actual_optional_nfc_hce_and_scoped_microphone_permissions_verified"] is True,"actual unsigned permission scope")
    if unsigned is not None:
        need(unsigned["source_commit"]==source and unsigned["all_signed_static_verified"] is False and unsigned["unsigned"]==p["unsigned"] and unsigned["native"]==p["native"] and
             unsigned["payload_manifest_sha256"]==p["payload_manifest_sha256"],"exact same-run unsigned payload")
def validate_upgrade(p,api,source,new):
    need(p["schema"]=="darkline-patch"+VERSION.replace(".","")+"-signed-higher-version-upgrade-v1" and p["api"]==api and p["source_commit"]==source and p["certificate_sha256"]==CERT and
         p["application_id"]=="com.darkline.phone" and p["old_version"]==OLD_VERSION and p["old_version_code"]==OLD_VERSION_CODE and p["old_apk"]==OLD and
         p["new_version"]==VERSION and p["new_version_code"]==VERSION_CODE and p["new_abi"]=="universal" and p["new_apk"]==new,"actual signed higher-version proof")
    for k in ("old_published_exact_installed","signed_higher_version_upgrade_verified","uid_retained","dialer_and_screening_role_retained","ui_markers_seeded_and_verified_before_upgrade","ui_markers_verified_after_upgrade_reinstall_wrong_signer","same_version_signed_reinstall_verified","wrong_signature_same_version_rejected","actual_upgrade_legal_notice_later_pending_reviewed_persisted","same_version_reinstall_legal_notice_not_repeated"):
        need(p[k] is True,"actual signed upgrade "+k)
    if VERSION in ("1.1.2","1.2.0"):need(p["actual_old_legal_revision_acknowledged_before_upgrade"] is True,"actual old acknowledgement before higher legal revision")
    for k in ("uninstall_or_clear_used","built_in_updater_installation_tested","physical_device_runtime_verified","real_calls_made","private_credentials_accessed","diagnostic_report_sent_or_consent_granted_in_signed_probe","public_release_approved","publication_authorized"):
        need(p[k] is False,"actual signed scope "+k)
    need(set(p["ui_markers_preserved"])=={"vibration preference","encrypted screening rule","encrypted local caller label","encrypted speed dial"},"exact seeded state preserved")
    need(b.hexstr(p["wrong_signature_certificate_sha256"],64) and p["wrong_signature_certificate_sha256"]!=CERT,"wrong-signer negative control")
    for k in ("installed_sha256_after_upgrade","installed_sha256_after_same_version_reinstall","installed_sha256_after_wrong_signer"):need(p[k]==new["sha256"],"installed exact APK "+k)
    if VERSION=="1.2.0":need(p["version_downgrade_rejected"] is True and p["installed_sha256_after_downgrade"]==new["sha256"],"actual lower-version rejection and exact candidate retention")
def validate_runtime(r,baseline,api,source,expected_mail_enabled=None):
    need(r["schema"]=="darkline-1.1-lean-actual-emulator-v1" and r["api"]==api and r["source_commit"]==source,"actual lean emulator identity")
    for k in ("actual_baseline_diagnostics_privacy_passed","actual_ui_four_variants_passed","actual_backup_process_death_passed","actual_legacy_archive_migration_passed","actual_archived_message_state_migration_passed","actual_legal_acknowledgement_ui_passed"):need(r[k] is True,"actual emulator gate "+k)
    for k in ("sip_runtime_in_scope","external_meet_call_performed","physical_device_runtime_verified","public_release_approved"):need(r[k] is False,"actual runtime scope "+k)
    active=r["diagnostics_external_handoff_enabled"]
    need(type(active) is bool and (expected_mail_enabled is None or active is expected_mail_enabled) and r["actual_diagnostics_per_report_consent_controls_passed"] is active and r["actual_diagnostics_external_disabled_guard_passed"] is (not active) and r["diagnostic_report_sent_in_probe"] is False,"actual diagnostic policy-specific UI outcome")
    need(baseline["schema"]=="darkline-1.1-lean-baseline-proof-v1" and baseline["actual_diagnostic_methods_passed"]==4 and baseline["actual_privacy_methods_passed"]==2 and baseline["actual_legacy_archive_migration_passed"] is True and baseline["actual_archived_message_state_migration_passed"] is True and baseline["baseline_passed"]>=8 and baseline["public_release_approved"] is False,"actual baseline proof")
def validate_legal_review(req):
    need(req["legal_documents_release_reviewed"] is True and req["diagnostics_policy_version"]=="DP-DIAG-6"
         and type(req["diagnostics_external_handoff_enabled"]) is bool and type(req["legal_notice_revision"]) is int and req["legal_notice_revision"]==LEGAL_REVISION,
         "explicit independently reviewed legal documents and diagnostics policy")
    need(set(req["legal_document_sha256"])==LEGAL_PATHS and all(b.hexstr(x,64) for x in req["legal_document_sha256"].values()),
         "exact reviewed legal document digests")
    need(re.fullmatch(r"https://github\.com/DarkLineDIXX/darkline-phone/blob/[a-f0-9]{40}/docs/legal/diagnostics-consent-v6\.md",req["diagnostics_document_url"]) is not None,
         "immutable pinned diagnostics document URL")
    need(b.hexstr(req["legal_policy_manifest_sha256"],64) and req["legal_publication_mode"]==MAIL_MODES[req["diagnostics_external_handoff_enabled"]],
         "explicit versioned policy publication mode")
def validate_legal_manifest(req,m):
    validate_legal_review(req)
    expected={"schema":"darkline-legal-release-policy-v1","version":VERSION,"legal_notice_revision":LEGAL_REVISION,
         "diagnostics_policy_version":"DP-DIAG-6","publication_status":"reviewed-versioned-release",
         "external_mail_mode":req["legal_publication_mode"],"diagnostics_external_handoff_enabled":req["diagnostics_external_handoff_enabled"],
         "diagnostics_document_url":req["diagnostics_document_url"],"legal_document_sha256":req["legal_document_sha256"],
         "legal_clearance_asserted":False}
    need(type(m) is dict and m==expected and all(type(m[k]) is type(expected[k]) for k in expected),"exact reviewed versioned legal policy manifest")
def validate_source(req,p,c):
    validate_legal_review(req)
    need(p["release_version"]==c["release_version"]==VERSION and p["release_version_code"]==c["release_version_code"]==VERSION_CODE,
         "actual version-bound source and clean proof")
    need(req["schema"]=="darkline-1.1.1-lean-held-verification-request-v1" and b.hexstr(req["source_commit"],40) and req["source_reviewed_after_actual_engineering"] is True and req["verification_only"] is True and req["verification_signing_authorized"] is True and
         req["public_release_approved"] is False and req["launch_stable_release"] is False and req["publication_authorized"] is False,"actual independent verification-only request")
    need(p["schema"]=="darkline-1.1-lean-source-preview-v1" and c["schema"]=="darkline-1.1-lean-clean-rebuild-proof-v1" and p["app_commit"]==c["app_commit"]==req["source_commit"] and p["source_archive"]==c["source_archive"]==req["source_archive"] and p["metadata_sha256"]==req["metadata_sha256"],"actual reviewed deterministic source")
    need(p["deterministic_two_archives_verified"] is True and p["independent_archive_reopened"] is True and p["actual_native_count"]==4 and p["native_sdk_compiled_or_reused"] is False and p["source_package_complete"] is False and p["public_release_approved"] is False and p["publication_authorized"] is False,"source scope")
    need(c["actual_archive_only_offline_build"] is True and c["exact_zip_entry_payload_reproduced"] is True and c["generated_vcs_metadata_absent_in_both"] is True and c["exact_runtime_graph_and_selected_bytes_reproduced"] is True and c["native_sdk_compiled_or_reused"] is False and c["public_release_approved"] is False and c["primary_unsigned"]==p["current_unsigned"],"actual independent clean rebuild")
def validate_legal_provenance(req,p):
    validate_legal_review(req)
    for k in ("legal_document_sha256","diagnostics_policy_version","diagnostics_external_handoff_enabled","legal_notice_revision","diagnostics_document_url","legal_policy_manifest_sha256","legal_publication_mode"):
        need(p[k]==req[k],"exact reviewed legal provenance "+k)
def final_notes(base,req,control):
    raw=base.read_bytes();need(sha(raw)==req["release_notes_base_sha256"],"exact reviewed base notes")
    source=req["source_commit"]
    return raw+(f"\n\n### Ревизии релиза / Release revisions\n\nТег v{VERSION}: коммит управления релизом {control}. APK и соответствующие исходники: неизменяемая ревизия {source}. SIP SDK удалён.\n\nThe v{VERSION} tag identifies reviewed control commit {control}. APK and corresponding source identify immutable app revision {source}. The SIP SDK is absent.\n").encode()
def create(a):
    req=read(a.request);p=read(a.source_candidate/"SOURCE-REVIEW-PREVIEW.json");c=read(a.reports/"clean-rebuild-proof.json");validate_source(req,p,c)
    source=req["source_commit"];control=a.control_commit
    need(b.hexstr(control,40) and control!=source and all(b.idstr(k) for k in (a.run_id,a.attempt,a.job_id)),"actual held run identity")
    runtimes={};baselines={}
    for api in APIS:
        folder=a.reports/"runtime"/api
        r=read(folder/"runtime-acceptance.json");base=read(folder/"baseline-proof.json");validate_runtime(r,base,api,source,req["diagnostics_external_handoff_enabled"])
        need(r["baseline_proof_sha256"]==row(folder/"baseline-proof.json")["sha256"],"actual baseline bytes")
        runtimes[api]=r;baselines[api]=base
    signed=read(a.scratch/STATIC);unsigned=read(a.reports/"universal-static-proof.json");new=row(a.scratch/APK)
    validate_signed_static(signed,source,new,unsigned)
    need(unsigned["unsigned"]==p["current_unsigned"],"exact current app")
    ups={api:read(a.scratch/f"signed-upgrade-{api}.json") for api in APIS}
    for api,u in ups.items():validate_upgrade(u,api,source,new)
    native=read(a.source_candidate/"native-origin-proof.json");alias=read(a.source_candidate/"alias-proof.json")
    coverage=read(a.reports/"runtime-coverage-precheck.json")
    need(coverage["source_commit"]==source and coverage["actual_selected_byte_source_coverage_precheck_passed"] is True and coverage["selected_component_count"]==p["actual_components"] and coverage["selected_unique_artifact_count"]==p["actual_artifacts"] and not coverage["unknown_or_forbidden_selected_coordinates"] and not coverage["unknown_selected_artifact_ids"] and not coverage["changed_component_artifact_sets"],"actual same-run exact no-SIP source coverage")
    need(row(a.source_candidate/"native-origin-proof.json")["sha256"]==p["native_origin_proof_sha256"] and row(a.source_candidate/"alias-proof.json")["sha256"]==p["alias_proof_sha256"] and native["app_commit"]==alias["app_commit"]==source and native["all_four_graphics_native_origins_exact"] is True and native["linphone_sdk_absent"] is True and alias["actual_seven_aliases_class_source_correlated"] is True,"actual native/source alias proof")
    archive=a.source_candidate/"DarkLine-Phone-1.1.1-corresponding-source-CANDIDATE.tar.gz"
    notices=a.source_candidate/"THIRD_PARTY_NOTICES.txt"
    need(row(archive)==p["source_archive"] and row(notices)["sha256"]==p["metadata_sha256"]["THIRD_PARTY_NOTICES.txt"],"actual corresponding-source/notice bytes")
    shutil.copyfile(archive,a.scratch/"DarkLine-Phone-1.1.1-corresponding-source.tar.gz");shutil.copyfile(notices,a.scratch/"THIRD_PARTY_NOTICES.txt")
    provenance={"schema":"darkline-1.1.1-lean-signed-verification-provenance-v1","app_commit":source,"release_target_commit":control,
                "source_review_preview":p,"clean_rebuild_proof":c,"signed_universal_static_proof":signed,
                "legal_document_sha256":req["legal_document_sha256"],"diagnostics_policy_version":req["diagnostics_policy_version"],"diagnostics_external_handoff_enabled":req["diagnostics_external_handoff_enabled"],"legal_notice_revision":req["legal_notice_revision"],"diagnostics_document_url":req["diagnostics_document_url"],"legal_policy_manifest_sha256":req["legal_policy_manifest_sha256"],"legal_publication_mode":req["legal_publication_mode"],
                "actual_lean_runtime":runtimes,"actual_baseline":baselines,"actual_native_origin":native,"actual_alias":alias,"actual_runtime_source_coverage":coverage,
                "actual_signed_higher_version_upgrade":ups,"actual_signed_apk":new,"native_sdk_compiled_or_reused":False,
                "verification_only":True,"all_signed_static_verified":True,"signed_higher_version_upgrade_verified":True,
                "scope":"one universal signed APK, four graphics ABI native files; actual x86_64 emulator upgrade API29 and 37.2; physical handsets and live public updater not exercised",
                "physical_device_runtime_verified":False,"source_package_complete":False,"public_release_approved":False,"publication_authorized":False}
    (a.scratch/PROVENANCE).write_bytes(js(provenance))
    first=[APK,"DarkLine-Phone-1.1.1-corresponding-source.tar.gz","THIRD_PARTY_NOTICES.txt",PROVENANCE]
    assets={n:row(a.scratch/n) for n in first}
    (a.scratch/(APK+".sha256")).write_text(new["sha256"]+"  "+APK+"\n")
    (a.scratch/"SHA256SUMS").write_text("".join(assets[n]["sha256"]+"  "+n+"\n" for n in first))
    assets={n:row(a.scratch/n) for n in sorted(b.ASSETS)}
    notes=final_notes(a.notes,req,control);(a.scratch/"FINAL-RELEASE-NOTES.md").write_bytes(notes)
    need(not a.output.exists(),"fresh proof folder");a.output.mkdir(mode=0o700)
    for n in (STATIC,"signed-upgrade-29.json","signed-upgrade-37.2.json",PROVENANCE):shutil.copyfile(a.scratch/n,a.output/n)
    shutil.copyfile(a.source_candidate/"SOURCE-REVIEW-PREVIEW.json",a.output/"source-review-preview.json")
    shutil.copyfile(a.reports/"clean-rebuild-proof.json",a.output/"clean-rebuild-proof.json")
    receipt={"schema":"darkline-held-lean-release111-verified-evidence-v1","source_commit":source,"verification_control_commit":control,"release_target_commit":control,
             "verification_run_id":a.run_id,"verification_run_attempt":a.attempt,"signing_certificate_sha256":CERT,"verified_exact_bytes":assets,
             "retained_files":{n:row(a.output/n) for n in PROOF_FILES},"signed_emulator_verification_passed":True,"signed_higher_version_upgrade_verified":True,
             "all_signed_static_verified":True,"source_bundle_digest_verified":True,"actual_clean_app_rebuild_verified":True,
             "verification_only":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,
             "physical_device_runtime_verified":False,"signed_apk_retained_in_ci_workspace_only":True,"signed_apks_publicly_uploaded":False}
    (a.output/RECEIPT).write_bytes(js(receipt))
    now=dt.datetime.now(dt.timezone.utc);stamp=lambda t:t.strftime("%Y-%m-%dT%H:%M:%SZ")
    challenge={"schema":"darkline-held-lean-release111-challenge-v1","repo":b.REPO,"repository_id":RID,"source_commit":source,"control_commit":control,"release_target_commit":control,
               "run_id":a.run_id,"attempt":a.attempt,"job_id":a.job_id,"nonce":secrets.token_hex(32),"opened_utc":stamp(now),"expires_utc":stamp(now+b.MAX_HOLD),
               "signed_receipt_sha256":row(a.output/RECEIPT)["sha256"],"certificate_sha256":CERT,"release_notes_sha256":sha(notes),"assets":assets,
               "publication_authorized":False,"public_release_approved":False}
    b.validate_challenge(challenge,dt.datetime.now(dt.timezone.utc));b.validate_hold_receipt(challenge,(a.output/RECEIPT).read_bytes())
    (a.output/CHALLENGE).write_bytes(js(challenge));print("Actual lean signed held proof ready; no publication authorization.")
def validate_artifact(files,now):
    c=b.strict_json(files[CHALLENGE]);b.validate_challenge(c,now);receipt=b.validate_hold_receipt(c,files[RECEIPT])
    need(set(files)==PROOF_FILES|{CHALLENGE,RECEIPT} and receipt["retained_files"]=={n:{"size":len(files[n]),"sha256":sha(files[n])} for n in PROOF_FILES},"exact held text proof")
    p=b.strict_json(files[PROVENANCE]);need(p["schema"]=="darkline-1.1.1-lean-signed-verification-provenance-v1" and p["app_commit"]==c["source_commit"] and p["release_target_commit"]==c["control_commit"] and p["native_sdk_compiled_or_reused"] is False and p["verification_only"] is True and p["public_release_approved"] is False and p["publication_authorized"] is False and p["physical_device_runtime_verified"] is False,"lean provenance scope")
    need({"size":len(files[PROVENANCE]),"sha256":sha(files[PROVENANCE])}==c["assets"][PROVENANCE],"exact provenance asset")
    signed=b.strict_json(files[STATIC]);need(signed==p["signed_universal_static_proof"] and p["actual_signed_apk"]==c["assets"][APK],"exact same-run signed proof")
    validate_signed_static(signed,c["source_commit"],c["assets"][APK])
    for api in APIS:
        u=b.strict_json(files[f"signed-upgrade-{api}.json"]);need(u==p["actual_signed_higher_version_upgrade"][api],"exact signed upgrade")
        validate_upgrade(u,api,c["source_commit"],c["assets"][APK]);validate_runtime(p["actual_lean_runtime"][api],p["actual_baseline"][api],api,c["source_commit"],p["diagnostics_external_handoff_enabled"])
        need(p["actual_lean_runtime"][api]["baseline_proof_sha256"]==sha(js(p["actual_baseline"][api])),"actual held baseline proof bytes")
    preview=b.strict_json(files["source-review-preview.json"]);clean=b.strict_json(files["clean-rebuild-proof.json"])
    need(preview==p["source_review_preview"] and clean==p["clean_rebuild_proof"] and preview["source_archive"]==clean["source_archive"]==c["assets"]["DarkLine-Phone-1.1.1-corresponding-source.tar.gz"] and preview["metadata_sha256"]["THIRD_PARTY_NOTICES.txt"]==c["assets"]["THIRD_PARTY_NOTICES.txt"]["sha256"],"exact source/notice bytes")
    need(preview["native_origin_proof_sha256"]==sha(js(p["actual_native_origin"])) and preview["alias_proof_sha256"]==sha(js(p["actual_alias"])) and p["actual_native_origin"]["all_four_graphics_native_origins_exact"] is True and p["actual_alias"]["actual_seven_aliases_class_source_correlated"] is True,"actual held native/source correlation")
    cov=p["actual_runtime_source_coverage"]
    need(cov["source_commit"]==c["source_commit"] and cov["actual_selected_byte_source_coverage_precheck_passed"] is True and not cov["unknown_or_forbidden_selected_coordinates"] and not cov["unknown_selected_artifact_ids"] and not cov["changed_component_artifact_sets"],"held exact lean runtime coverage")
    raw=(c["assets"][APK]["sha256"]+"  "+APK+"\n").encode();need(c["assets"][APK+".sha256"]=={"size":len(raw),"sha256":sha(raw)},"exact APK checksum asset")
    order=[APK,"DarkLine-Phone-1.1.1-corresponding-source.tar.gz","THIRD_PARTY_NOTICES.txt",PROVENANCE]
    raw="".join(c["assets"][n]["sha256"]+"  "+n+"\n" for n in order).encode()
    need(c["assets"]["SHA256SUMS"]=={"size":len(raw),"sha256":sha(raw)},"exact global checksum asset")
    return c,receipt,p
if __name__=="__main__":
    a=argparse.ArgumentParser()
    for n in ("request","source-candidate","reports","scratch","notes","output"):a.add_argument("--"+n,type=Path,required=True)
    for n in ("control-commit","run-id","attempt","job-id"):a.add_argument("--"+n,required=True)
    create(a.parse_args())
