#!/usr/bin/env python3
"""Patch-scoped exact source, targeted runtime, one signed upgrade; no publication."""
import argparse,datetime as dt,hashlib,json,secrets,shutil
from pathlib import Path
import held120_candidate_binding as b
from patch120_targeted import validate_matrix,validate_runtime
import held111_lean_evidence as legal
from release_profile import VERSION,VERSION_CODE,require_patch
require_patch()
CERT=legal.CERT;RID=legal.RID;APIS=("29","34","37.2");APK=legal.APK;STATIC=legal.STATIC;PROVENANCE=legal.PROVENANCE
LEGAL_PATHS=legal.LEGAL_PATHS;LEGAL_MANIFEST=legal.LEGAL_MANIFEST
RECEIPT="release120-candidate-verification-receipt.json";CHALLENGE="held-release120-candidate-challenge.json"
PROOF_FILES={STATIC,"signed-upgrade-37.2.json","source-review-preview.json","targeted-runtime-29.json","targeted-runtime-34.json","targeted-runtime-37.2.json",PROVENANCE}
SOURCE_ARCHIVE="DarkLine-Phone-1.2.0-corresponding-source.tar.gz"
need=b.need;sha=legal.sha;row=legal.row;read=legal.read;js=legal.js
LEGAL_TEST="com.darkline.phone.ui.DialerSurfaceAcceptanceTest";DIAG="com.darkline.phone.diagnostics.DiagnosticsAndroidTest"
DEBUG="com.darkline.phone.debug.DebugLabAndroidTest";CARD="com.darkline.phone.businesscard.BusinessCardScreenTest";PROVIDER="com.darkline.phone.integrations.ProviderCallsAndroidTest";VIDEO="com.darkline.phone.media.VideoBackdropAndroidTest"
REQUEST_KEYS={"schema","source_commit","source_reviewed_for_patch_verification","reviewed_source_paths","control_paths",
 "verification_only","verification_signing_authorized","public_release_approved","launch_stable_release","publication_authorized",
 "release_notes_base_sha256","legal_documents_release_reviewed","diagnostics_policy_version","diagnostics_external_handoff_enabled",
 "legal_notice_revision","legal_document_sha256","diagnostics_document_url","legal_policy_manifest_sha256","legal_publication_mode","runtime_matrix"}
def validate_request(req):
    need(set(req)==REQUEST_KEYS and req["schema"]=="darkline-1.2.0-candidate-held-verification-request-v1","exact scoped request schema")
    need(req["source_reviewed_for_patch_verification"] is True and req["verification_only"] is True and req["verification_signing_authorized"] is True
      and req["public_release_approved"] is False and req["launch_stable_release"] is False and req["publication_authorized"] is False,"reviewed verification only")
    need(b.hexstr(req["source_commit"],40) and b.hexstr(req["release_notes_base_sha256"],64),"immutable source and notes")
    paths=req["reviewed_source_paths"];need(type(paths) is list and 0<len(paths)<300 and len(set(paths))==len(paths) and all(isinstance(x,str) for x in paths),"explicit reviewed patch scope")
    validate_matrix(req["runtime_matrix"])
    try:legal.validate_legal_review(req)
    except legal.b.Denied as ex:raise b.Denied(str(ex)) from None
    need(req["diagnostics_external_handoff_enabled"] is True and req["legal_publication_mode"]=="reviewed-voluntary-test-report-outlook-no-third-party-data",
      "user-approved restricted own-data test report mode")
def validate_source(req,p):
    validate_request(req)
    need(p["schema"]=="darkline-1.1-lean-source-preview-v1" and p["app_commit"]==req["source_commit"] and p["release_version"]==VERSION and p["release_version_code"]==VERSION_CODE,
      "actual patch version/source proof")
    need(p["deterministic_two_archives_verified"] is True and p["independent_archive_reopened"] is True and p["actual_native_count"]==4
      and p["native_sdk_compiled_or_reused"] is False and p["source_package_complete"] is False and p["public_release_approved"] is False and p["publication_authorized"] is False,
      "actual source audit no native rebuild")
    need(set(p["metadata_sha256"])=={"RELEASE-SOURCE-INVENTORY.json","RELEASE-RUNTIME-SIGNATURE.json","RELEASE-SOURCE-SUPPLEMENT-LOCK.json","THIRD_PARTY_NOTICES.txt","NOTICE-ORIGIN-INDEX.json"},
      "exact source metadata set")
def final_notes(base,req,control):
    return legal.final_notes(base,req,control)
def source_artifact(a):
    need(b.idstr(a.source_artifact_id) and b.hexstr(a.source_artifact_sha256,64),"actual source-only artifact identity")
    return {"id":a.source_artifact_id,"sha256":a.source_artifact_sha256}
def visual_artifact(a):
    need(b.idstr(a.visual_artifact_id) and b.hexstr(a.visual_artifact_sha256,64),"actual synthetic visualization artifact identity")
    return {"id":a.visual_artifact_id,"sha256":a.visual_artifact_sha256}
def create(a):
    req=read(a.request);p=read(a.source_candidate/"SOURCE-REVIEW-PREVIEW.json");validate_source(req,p)
    source=req["source_commit"];control=a.control_commit
    need(b.hexstr(control,40) and control!=source and all(b.idstr(k) for k in (a.run_id,a.attempt,a.job_id)),"same held run identity")
    runtimes={}
    for api in APIS:
        rt=read(a.reports/f"targeted-runtime-{api}.json");validate_runtime(req,rt,api);runtimes[api]=rt
    signed=read(a.scratch/STATIC);unsigned=read(a.reports/"universal-static-proof.json");new=row(a.scratch/APK)
    legal.validate_signed_static(signed,source,new,unsigned);need(unsigned["unsigned"]==p["current_unsigned"],"actual current app")
    up=read(a.scratch/"signed-upgrade-37.2.json");legal.validate_upgrade(up,"37.2",source,new)
    native=read(a.source_candidate/"native-origin-proof.json");alias=read(a.source_candidate/"alias-proof.json");cov=read(a.reports/"runtime-coverage-precheck.json")
    need(cov["source_commit"]==source and cov["actual_selected_byte_source_coverage_precheck_passed"] is True and cov["selected_component_count"]==p["actual_components"] and cov["selected_unique_artifact_count"]==p["actual_artifacts"] and not cov["unknown_or_forbidden_selected_coordinates"] and not cov["unknown_selected_artifact_ids"] and not cov["changed_component_artifact_sets"],"actual exact runtime source coverage")
    need(row(a.source_candidate/"native-origin-proof.json")["sha256"]==p["native_origin_proof_sha256"] and row(a.source_candidate/"alias-proof.json")["sha256"]==p["alias_proof_sha256"] and native["app_commit"]==alias["app_commit"]==source and native["all_four_graphics_native_origins_exact"] is True and native["linphone_sdk_absent"] is True and alias["actual_seven_aliases_class_source_correlated"] is True,"actual native/alias proof")
    archive=a.source_candidate/"DarkLine-Phone-1.2.0-corresponding-source-CANDIDATE.tar.gz";notices=a.source_candidate/"THIRD_PARTY_NOTICES.txt"
    need(row(archive)==p["source_archive"] and row(notices)["sha256"]==p["metadata_sha256"]["THIRD_PARTY_NOTICES.txt"],"exact source archive")
    shutil.copyfile(archive,a.scratch/SOURCE_ARCHIVE);shutil.copyfile(notices,a.scratch/"THIRD_PARTY_NOTICES.txt")
    prov={"schema":"darkline-candidate120-signed-verification-provenance-v1","app_commit":source,"release_target_commit":control,
       "source_review_preview":p,"actual_source_only_artifact":source_artifact(a),"actual_synthetic_visual_artifact":visual_artifact(a),"signed_universal_static_proof":signed,
       "actual_targeted_runtime":runtimes,"actual_native_origin":native,"actual_alias":alias,"actual_runtime_source_coverage":cov,
       "actual_signed_higher_version_upgrade":{"37.2":up},"actual_signed_apk":new,
       "verification_only":True,"all_signed_static_verified":True,"signed_higher_version_upgrade_verified":True,
       "actual_independent_clean_app_rebuild_verified":False,"full_previous_release_regression_repeated":False,"signed_runtime_api":"37.2",
       "scope":"Reviewed changed-feature debug/test APK methods on API29, API34, API37.2; actual signed 1.1.2 to 1.2.0 upgrade on API37.2; no prior full regression, independent clean app build, physical phone, carrier call or report submission",
       "physical_device_runtime_verified":False,"source_package_complete":False,"public_release_approved":False,"publication_authorized":False}
    for key in ("legal_document_sha256","diagnostics_policy_version","diagnostics_external_handoff_enabled","legal_notice_revision","diagnostics_document_url","legal_policy_manifest_sha256","legal_publication_mode"):prov[key]=req[key]
    (a.scratch/PROVENANCE).write_bytes(js(prov))
    first=[APK,SOURCE_ARCHIVE,"THIRD_PARTY_NOTICES.txt",PROVENANCE];assets={n:row(a.scratch/n) for n in first}
    (a.scratch/(APK+".sha256")).write_text(new["sha256"]+"  "+APK+"\n")
    (a.scratch/"SHA256SUMS").write_text("".join(assets[n]["sha256"]+"  "+n+"\n" for n in first))
    assets={n:row(a.scratch/n) for n in sorted(b.ASSETS)}
    notes=final_notes(a.notes,req,control);(a.scratch/"FINAL-RELEASE-NOTES.md").write_bytes(notes)
    need(not a.output.exists(),"fresh proof folder");a.output.mkdir(mode=0o700)
    for n in (STATIC,"signed-upgrade-37.2.json",PROVENANCE):shutil.copyfile(a.scratch/n,a.output/n)
    shutil.copyfile(a.source_candidate/"SOURCE-REVIEW-PREVIEW.json",a.output/"source-review-preview.json")
    for api in APIS:shutil.copyfile(a.reports/f"targeted-runtime-{api}.json",a.output/f"targeted-runtime-{api}.json")
    receipt={"schema":"darkline-held-candidate-release120-verified-evidence-v1","source_commit":source,"verification_control_commit":control,"release_target_commit":control,
       "verification_run_id":a.run_id,"verification_run_attempt":a.attempt,"signing_certificate_sha256":CERT,"verified_exact_bytes":assets,
       "retained_files":{n:row(a.output/n) for n in PROOF_FILES},"signed_emulator_verification_passed":True,"signed_higher_version_upgrade_verified":True,
       "all_signed_static_verified":True,"source_bundle_digest_verified":True,"actual_targeted_changed_feature_runtime_verified":True,
       "actual_clean_app_rebuild_verified":False,"full_previous_release_regression_repeated":False,"signed_runtime_api":"37.2",
       "verification_only":True,"public_release_approved":False,"launch_stable_release":False,"publication_authorized":False,
       "physical_device_runtime_verified":False,"signed_apk_retained_in_ci_workspace_only":True,"signed_apks_publicly_uploaded":False}
    (a.output/RECEIPT).write_bytes(js(receipt));now=dt.datetime.now(dt.timezone.utc);stamp=lambda t:t.strftime("%Y-%m-%dT%H:%M:%SZ")
    challenge={"schema":"darkline-held-candidate-release120-challenge-v1","repo":b.REPO,"repository_id":RID,"source_commit":source,"control_commit":control,"release_target_commit":control,
       "run_id":a.run_id,"attempt":a.attempt,"job_id":a.job_id,"nonce":secrets.token_hex(32),"opened_utc":stamp(now),"expires_utc":stamp(now+b.MAX_HOLD),
       "signed_receipt_sha256":row(a.output/RECEIPT)["sha256"],"certificate_sha256":CERT,"release_notes_sha256":sha(notes),"assets":assets,"publication_authorized":False,"public_release_approved":False}
    b.validate_challenge(challenge,dt.datetime.now(dt.timezone.utc));b.validate_hold_receipt(challenge,(a.output/RECEIPT).read_bytes())
    (a.output/CHALLENGE).write_bytes(js(challenge));print("Actual patch-scoped held evidence ready; no publication decision.")
def validate_artifact(files,now,req):
    c=b.strict_json(files[CHALLENGE]);b.validate_challenge(c,now);receipt=b.validate_hold_receipt(c,files[RECEIPT])
    need(set(files)==PROOF_FILES|{CHALLENGE,RECEIPT} and receipt["retained_files"]=={n:{"size":len(files[n]),"sha256":sha(files[n])} for n in PROOF_FILES},"exact held proof")
    p=b.strict_json(files[PROVENANCE]);need(p["schema"]=="darkline-candidate120-signed-verification-provenance-v1" and p["app_commit"]==c["source_commit"] and p["release_target_commit"]==c["control_commit"],"actual patch provenance")
    legal.validate_legal_provenance(req,p);preview=b.strict_json(files["source-review-preview.json"]);validate_source(req,preview)
    need(preview==p["source_review_preview"] and preview["source_archive"]==c["assets"][SOURCE_ARCHIVE] and preview["metadata_sha256"]["THIRD_PARTY_NOTICES.txt"]==c["assets"]["THIRD_PARTY_NOTICES.txt"]["sha256"],"exact source and notices")
    signed=b.strict_json(files[STATIC]);need(signed==p["signed_universal_static_proof"] and p["actual_signed_apk"]==c["assets"][APK],"actual static proof")
    legal.validate_signed_static(signed,c["source_commit"],c["assets"][APK])
    need(signed["unsigned"]==preview["current_unsigned"],"same-run unsigned source identity")
    for field,key in (("actual_native_origin","native_origin_proof_sha256"),("actual_alias","alias_proof_sha256")):
        need(sha(js(p[field]))==preview[key],"exact source review proof "+field)
    cov=p["actual_runtime_source_coverage"];need(cov["source_commit"]==req["source_commit"] and cov["actual_selected_byte_source_coverage_precheck_passed"] is True and not cov["unknown_or_forbidden_selected_coordinates"] and not cov["unknown_selected_artifact_ids"] and not cov["changed_component_artifact_sets"],"actual exact reviewed dependencies")
    up=b.strict_json(files["signed-upgrade-37.2.json"]);need(p["actual_signed_higher_version_upgrade"]=={"37.2":up},"exact single signed upgrade")
    legal.validate_upgrade(up,"37.2",c["source_commit"],c["assets"][APK])
    for api in APIS:
        rt=b.strict_json(files[f"targeted-runtime-{api}.json"]);need(rt==p["actual_targeted_runtime"][api],"exact actual targeted runtime");validate_runtime(req,rt,api)
    need(p["verification_only"] is True and p["actual_independent_clean_app_rebuild_verified"] is False and p["full_previous_release_regression_repeated"] is False and p["signed_runtime_api"]=="37.2" and p["public_release_approved"] is False and p["publication_authorized"] is False,"explicit patch scope")
    need({"size":len(files[PROVENANCE]),"sha256":sha(files[PROVENANCE])}==c["assets"][PROVENANCE],"exact public provenance")
    one=(c["assets"][APK]["sha256"]+"  "+APK+"\n").encode()
    sums="".join(c["assets"][n]["sha256"]+"  "+n+"\n" for n in (APK,SOURCE_ARCHIVE,"THIRD_PARTY_NOTICES.txt",PROVENANCE)).encode()
    need({"size":len(one),"sha256":sha(one)}==c["assets"][APK+".sha256"] and {"size":len(sums),"sha256":sha(sums)}==c["assets"]["SHA256SUMS"],"exact checksum assets")
    return c,receipt,p
if __name__=="__main__":
    a=argparse.ArgumentParser()
    for n in ("request","source-candidate","reports","scratch","notes","output"):a.add_argument("--"+n,type=Path,required=True)
    for n in ("control-commit","run-id","attempt","job-id","source-artifact-id","source-artifact-sha256","visual-artifact-id","visual-artifact-sha256"):a.add_argument("--"+n,required=True)
    create(a.parse_args())
