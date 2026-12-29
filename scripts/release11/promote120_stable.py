#!/usr/bin/env python3
"""Separate owner-approved stable publication of one already private draft.
No keystore or build. All original automated/draft evidence, explicit physical
checklist and exact remote assets are rebound before the sole release write.
"""
import base64, datetime as dt, os, pathlib as P, subprocess
import held120_candidate_binding as b
import held120_candidate_evidence as e
import held120_candidate_control as c
need=b.need
REPO=b.REPO;RID=e.RID;CERT=e.CERT;TAG="v1.2.0"
PUBLIC_PATH="docs/POST-PHYSICAL-PUBLICATION-1.2.0-AUTHORIZATION.json"
DRAFT_RECEIPT="owner-only-draft-receipt.json"
DRAFT_ARTIFACT="held-release120-owner-only-draft-receipt"
PHYSICAL_REQUIRED={"incoming_foreground","incoming_home_background","incoming_screen_off_locked",
 "incoming_without_active_activity","answered_rejected_missed_and_ended","outgoing_sim1","outgoing_sim2",
 "return_to_active_call","ten_consecutive_real_calls_without_lost_call_or_crash",
 "actual_signed_upgrade_data_roles_preserved","notification_gate_and_lock_privacy","mute_and_speaker"}
CONDITIONAL={"bluetooth_audio_route","wired_audio_route","dtmf_test_peer","hold_second_call_and_conference"}
RECORD_KEYS={"schema","decision","source_commit","control_commit","release_id","draft_receipt_artifact_id",
 "draft_receipt_artifact_sha256","draft_receipt_sha256","assets","asset_ids","certificate_sha256","physical","public_notes_sha256"}
PHYSICAL_KEYS={"source","device_model","android_api","tested_apk_sha256","completed_utc","cases","conditional"}
DRAFT_KEYS={"schema","release_id","source_commit","control_commit","tag","run_id","attempt","job_id",
 "challenge_sha256","hold_artifact_id","hold_artifact_sha256","owner_draft_authorization_commit","owner_draft_workflow_run_id",
 "assets","asset_ids","release_notes_sha256","certificate_sha256","draft_only","physical_device_verified","public_release_approved",
 "unauthenticated_draft_api_and_apk_hidden","actual_authenticated_draft_apk_bytes_verified","created_utc","verified_utc"}
def branch(d):return f"release120-publication/{d['run_id']}-{d['attempt']}"
def exact_row(r):
    b.exact(r,{"size","sha256"},"asset row")
    need(type(r["size"]) is int and 0<r["size"]<=220*1024*1024 and b.hexstr(r["sha256"],64),"bounded assets")
def validate_draft_receipt(d):
    b.exact(d,DRAFT_KEYS,"exact prior draft receipt fields")
    need(d["schema"]=="darkline-120-owner-only-draft-receipt-v1" and d["tag"]==TAG,"candidate draft identity")
    for k in ("release_id","run_id","attempt","job_id","hold_artifact_id","owner_draft_workflow_run_id"):need(b.idstr(d[k]),"draft numeric identity")
    for k in ("source_commit","control_commit","owner_draft_authorization_commit"):need(b.hexstr(d[k],40),"draft git identity")
    for k in ("challenge_sha256","hold_artifact_sha256","release_notes_sha256","certificate_sha256"):need(b.hexstr(d[k],64),"draft digest")
    need(d["certificate_sha256"]==CERT and d["source_commit"]!=d["control_commit"] and d["draft_only"] is True and
         d["physical_device_verified"] is False and d["public_release_approved"] is False and d["unauthenticated_draft_api_and_apk_hidden"] is True and d["actual_authenticated_draft_apk_bytes_verified"] is True,"draft-only actual privacy scope")
    b.exact(d["assets"],b.ASSETS,"draft asset names");b.exact(d["asset_ids"],b.ASSETS,"draft asset id names")
    need(len(set(d["asset_ids"].values()))==len(b.ASSETS) and all(b.idstr(v) for v in d["asset_ids"].values()),"exact unique draft asset ids")
    for v in d["assets"].values():exact_row(v)
    at=b.utc(d["verified_utc"]);b.utc(d["created_utc"])
    return at
def validate_physical(physical,d,now):
    b.exact(physical,PHYSICAL_KEYS,"owner physical checklist fields")
    need(physical["source"]=="explicit-owner-manual-checklist" and physical["device_model"]=="Infinix X6855" and physical["android_api"]==36,"actual requested reference device report")
    need(physical["tested_apk_sha256"]==d["assets"][e.APK]["sha256"],"physical acceptance must bind exact signed draft bytes")
    need(b.utc(d["verified_utc"])<=b.utc(physical["completed_utc"])<=now,"physical test must follow verified draft")
    b.exact(physical["cases"],PHYSICAL_REQUIRED,"all mandatory hardware cases must be explicitly addressed")
    need(all(v=="PASS" for v in physical["cases"].values()),"no missing/failed mandatory hardware case")
    b.exact(physical["conditional"],CONDITIONAL,"all conditional hardware cases addressed")
    need(all(v in ("PASS","UNSUPPORTED-ON-TEST-DEVICE") for v in physical["conditional"].values()),"conditional case not confirmed or gracefully unsupported")
    return physical
def public_notes(draft_notes,physical):
    # Candidate notes identify what CI actually did. Add only owner observations.
    supported=", ".join(sorted(k for k,v in physical["conditional"].items() if v=="PASS")) or "none"
    unsupported=", ".join(sorted(k for k,v in physical["conditional"].items() if v=="UNSUPPORTED-ON-TEST-DEVICE")) or "none"
    return draft_notes+("\n\n### Физическая приёмка / Physical acceptance\n\n"
        "Владелец подтвердил обязательные сценарии на Infinix X6855, Android 16/API 36, "
        "включая реальные входящие в фоне и на выключенном/заблокированном экране, обе SIM, "
        "ответ/отклонение/завершение, возврат к разговору, сохранение данных и ролей при обновлении "
        "и десять последовательных тестовых вызовов без потери вызова или сбоя. "
        "Это относится только к проверенной сборке и указанному аппарату, не гарантирует совместимость всех устройств.\n\n"
        "Owner-confirmed manual checklist, Infinix X6855 / Android 16 (API 36), exact signed APK SHA-256: "
        +physical["tested_apk_sha256"]+". Conditional cases passed: "+supported+"; unsupported on this test device: "+unsupported+
        ". No claim of all-device coverage, universal call recording, or actual external-service report delivery.\n").encode("utf-8")
def validate_approval(rec,d,raw_draft,meta,now):
    at=validate_draft_receipt(d)
    b.exact(rec,RECORD_KEYS,"exact stable owner authorization")
    need(rec["schema"]=="darkline-post-physical-publication120-authorization-v1" and
         rec["decision"]=="publish-exact-draft-after-explicit-physical-acceptance","separate explicit public release decision")
    for k in ("source_commit","control_commit","release_id","assets","asset_ids","certificate_sha256"):need(rec[k]==d[k],"stable decision mismatch "+k)
    need(rec["draft_receipt_sha256"]==c.sha(raw_draft) and b.hexstr(rec["public_notes_sha256"],64),"exact historical draft and approved notes")
    need(b.idstr(rec["draft_receipt_artifact_id"]) and b.hexstr(rec["draft_receipt_artifact_sha256"],64),"exact receipt artifact")
    need(str(meta["id"])==rec["draft_receipt_artifact_id"] and meta["name"]==DRAFT_ARTIFACT and meta["expired"] is False and
         meta["digest"]=="sha256:"+rec["draft_receipt_artifact_sha256"],"actual retained draft metadata")
    w=meta["workflow_run"]
    need(str(w["id"])==d["run_id"] and str(w["repository_id"])==str(w["head_repository_id"])==RID and
         w["head_sha"]==d["control_commit"] and w["head_branch"]==b.VERIFY_BRANCH,"original candidate workflow")
    created=b.utc(meta["created_at"])
    need(at<=created<=now and created-at<=dt.timedelta(minutes=10),"draft receipt created during original candidate completion")
    physical=validate_physical(rec["physical"],d,now)
    need(created<=b.utc(physical["completed_utc"]),"physical acceptance after retained draft evidence")
    return physical
def record_at(head,path):
    d=c.api("contents/"+path+"?ref="+head)
    need(d["type"]=="file" and d["encoding"]=="base64" and d["size"]<=100_000,"bounded owner decision")
    raw=base64.b64decode(d["content"].replace("\n",""),validate=True)
    need(len(raw)==d["size"],"owner decision exact bytes")
    return b.strict_json(raw)
def validate_event(rec,d,event,head):
    need(event.get("ref")=="refs/heads/"+branch(d) and event.get("deleted") is False and event.get("forced") is False,"stable owner push ref")
    need(str(event.get("repository",{}).get("id"))==RID and event.get("repository",{}).get("full_name")==REPO and event.get("sender",{}).get("id")==b.OWNER,"actual owner stable push")
    need(event["before"]==d["control_commit"] and event["after"]==head and b.hexstr(head,40),"separate public authorization CAS")
    commit=c.api("commits/"+head)
    need(commit["sha"]==head and [x["sha"] for x in commit["parents"]]==[d["control_commit"]],"exact public authorization parent")
    fs=commit["files"];need(len(fs)==1 and fs[0]["filename"]==PUBLIC_PATH and fs[0]["status"]=="added","publication-only commit")
    need(c.ref("main")==d["control_commit"] and c.ref(b.VERIFY_BRANCH)==d["control_commit"] and c.ref(branch(d))==head,"public authorization ref or main changed")
def historical_proof(d):
    """Re-bind original proof at actual draft verification time, not an expired
    old challenge reused to create a new candidate."""
    at=validate_draft_receipt(d)
    req=b.strict_json(c.file_bytes(c.REQUEST,d["control_commit"]))
    c.controls_only(req,d["control_commit"])
    meta,files=c.zip_read(d["hold_artifact_id"],d["hold_artifact_sha256"],e.PROOF_FILES|{e.CHALLENGE,e.RECEIPT})
    challenge=b.strict_json(files[e.CHALLENGE])
    need(c.sha(files[e.CHALLENGE])==d["challenge_sha256"],"exact historical held challenge")
    for k in ("source_commit","control_commit","run_id","attempt","job_id","assets","certificate_sha256","release_notes_sha256"):
        need(challenge[k]==d[k],"draft historical proof mismatch "+k)
    old_head=d["owner_draft_authorization_commit"]
    need(c.ref(b.branch(challenge))==old_head,"draft authorization withdrawn or changed")
    c.commit_diff(old_head,d["control_commit"]);old_record=c.get_record(old_head)
    artifact_created=b.validate_record(challenge,files[e.CHALLENGE],old_record,meta,at)
    got,receipt,prov=e.validate_artifact(files,at,req);need(got==challenge,"same held challenge")
    owner=c.owner_run(challenge,old_head)
    need(owner is not None and str(owner["id"])==d["owner_draft_workflow_run_id"],"actual independent draft approval run")
    b.validate_owner_run(challenge,owner,old_head,artifact_created,at)
    run=c.run(d["run_id"]);c.trusted_run(run,b.HELD_WORKFLOW,d["control_commit"],b.VERIFY_BRANCH,d["attempt"])
    need(run["status"]=="completed" and run["conclusion"]=="success","original held candidate must finish successfully")
    jobs=c.jobs(d["run_id"],d["attempt"]);gate=c.job_by_name(jobs,"gate");assemble=c.job_by_name(jobs,"assemble")
    need(gate["conclusion"]==assemble["conclusion"]=="success" and str(assemble["id"])==d["job_id"],"actual original candidate success")
    c.step_success(gate,["Verify independently reviewed patch source and legal policy"])
    c.step_success(assemble,c.HOLD_STEPS+["Wait for separate independent owner authorization of exact draft bytes",
        "Retain exact owner-only draft receipt text","Delete all held disposable APKs and build outputs"])
    c.verify_source_artifact(req,prov["source_review_preview"],run,prov["actual_source_only_artifact"])
    c.verify_visual_artifact(prov,run)
    return req
def draft_state(d):
    x=c.api("releases/"+d["release_id"])
    need(str(x["id"])==d["release_id"] and x["draft"] is True and x["prerelease"] is True and
         x["tag_name"]==TAG and x["target_commitish"]==d["control_commit"] and c.sha(x["body"].encode())==d["release_notes_sha256"],
         "exact still-private draft identity and notes")
    inventory=x["assets"];need(len(inventory)==len(b.ASSETS) and {v["name"] for v in inventory}==b.ASSETS,"exact draft asset names")
    for item in inventory:
        name=item["name"];row=d["assets"][name]
        need(str(item["id"])==d["asset_ids"][name] and item["state"]=="uploaded" and item["size"]==row["size"] and item["digest"]=="sha256:"+row["sha256"],"draft exact asset metadata "+name)
    need(c.api("git/ref/tags/"+TAG,absent=True) is None,"unexpected existing public tag")
    return x
def actual_asset_bytes(d):
    # Official REST binary response may redirect to signed object storage.
    # gh uses authorized endpoint; no content or temporary URLs are printed.
    for n in sorted(b.ASSETS):
        expected=d["assets"][n]
        raw=c.gh(["api","--header","Accept: application/octet-stream","--allow-escape-sequences",
            "repos/"+REPO+"/releases/assets/"+d["asset_ids"][n]],label="verify exact retained private release asset")
        need(len(raw)==expected["size"] and c.sha(raw)==expected["sha256"],"actual downloaded draft asset mismatch "+n)
        print("Verified exact retained draft bytes:",n,flush=True)
def public_verify(d,notes):
    x=c.api("releases/"+d["release_id"]);tag=c.api("git/ref/tags/"+TAG)
    need(x["draft"] is False and x["prerelease"] is False and x["tag_name"]==TAG and
         x["target_commitish"]==d["control_commit"] and x["body"].encode()==notes and
         tag["object"]["type"]=="commit" and tag["object"]["sha"]==d["control_commit"],"exact published stable tag/release")
    need(len(x["assets"])==len(b.ASSETS) and {z["name"] for z in x["assets"]}==b.ASSETS,"exact public inventory")
    for z in x["assets"]:
        n=z["name"];row=d["assets"][n]
        need(str(z["id"])==d["asset_ids"][n] and z["state"]=="uploaded" and z["size"]==row["size"] and z["digest"]=="sha256:"+row["sha256"],"public exact asset metadata")
    url="https://github.com/"+REPO+"/releases/download/"+TAG+"/"+e.APK
    got=subprocess.run(["curl","-fsSL","--retry","2","--max-time","300",url],capture_output=True,timeout=340)
    need(got.returncode==0 and len(got.stdout)==d["assets"][e.APK]["size"] and c.sha(got.stdout)==d["assets"][e.APK]["sha256"],"public exact APK download")
    print("Exact physical-owner-approved stable release verified: https://github.com/"+REPO+"/releases/tag/"+TAG)
def main():
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")==REPO and os.environ.get("GITHUB_EVENT_NAME")=="push" and os.environ.get("GITHUB_ACTOR_ID")==str(b.OWNER),"actual reviewed owner public authorization runner only")
    head=os.environ["GITHUB_SHA"];now=c.now();rec=record_at(head,PUBLIC_PATH)
    meta,files=c.zip_read(rec["draft_receipt_artifact_id"],rec["draft_receipt_artifact_sha256"],{DRAFT_RECEIPT})
    raw=files[DRAFT_RECEIPT];d=b.strict_json(raw);physical=validate_approval(rec,d,raw,meta,now)
    event=b.strict_json(P.Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes());validate_event(rec,d,event,head)
    historical_proof(d);draft=draft_state(d);actual_asset_bytes(d)
    notes=public_notes(draft["body"].encode(),physical)
    need(c.sha(notes)==rec["public_notes_sha256"],"explicit public notes approval")
    # Final recheck immediately before sole publication write.
    validate_event(rec,d,event,head);draft_state(d)
    result=c.write_release("PATCH","releases/"+d["release_id"],{"draft":False,"prerelease":False,"make_latest":"true",
        "name":"DarkLine Phone 1.2.0","body":notes.decode("utf-8")},"publish separately owner-approved exact physical candidate")
    need(str(result["id"])==d["release_id"] and result["draft"] is False and result["prerelease"] is False,"actual stable publish result")
    public_verify(d,notes)
if __name__=="__main__":main()
