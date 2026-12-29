#!/usr/bin/env python3
"""LEAN 1.2 OWNER-ONLY CANDIDATE; pure validation, no network, no publishing.
No actual release approval record is generated. Adapter must bind these
objects to fresh authenticated GitHub responses. The held runner cannot
use this module as an authorization source by itself.
"""
from datetime import datetime, timezone, timedelta
from hashlib import sha256
import json
import re


OWNER = 204783000
REPO = "DarkLineDIXX/darkline-phone"
VERIFY_BRANCH = "verify/1.2.0-candidate"
AUTH_WORKFLOW = ".github/workflows/held-release120-candidate-owner.yml"
AUTH_PATH = "docs/POST-VERIFICATION-DRAFT-1.2.0-AUTHORIZATION.json"
HELD_WORKFLOW = ".github/workflows/held-release120-candidate.yml"
HOLD_ARTIFACT = "held-release120-candidate-verified-text"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
APKS = {"DarkLine-Phone.apk"}
ASSETS = APKS | {n + ".sha256" for n in APKS} | {
    "DarkLine-Phone-1.2.0-corresponding-source.tar.gz", "THIRD_PARTY_NOTICES.txt",
    "release-build-provenance.json", "SHA256SUMS"}
MAX_HOLD = timedelta(minutes=45)


class Denied(ValueError):
    pass


def need(ok, label):
    if not ok:
        raise Denied(label)


def exact(obj, keys, label):
    need(type(obj) is dict and set(obj) == set(keys), label)


def idstr(v):
    return type(v) is str and re.fullmatch(r"[1-9][0-9]*", v) is not None


def hexstr(v, n):
    return type(v) is str and re.fullmatch(rf"[0-9a-f]{{{n}}}", v) is not None


def utc(v):
    need(type(v) is str and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", v) is not None, "UTC syntax")
    try:
        return datetime.strptime(v, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    except ValueError as e:
        raise Denied("invalid UTC") from e


def strict_json(data):
    def reject_pairs(pairs):
        out = {}
        for key, value in pairs:
            need(key not in out, "duplicate JSON key")
            out[key] = value
        return out
    need(type(data) is bytes and 1 <= len(data) <= 2_000_000, "bounded JSON bytes")
    try:
        return json.loads(data.decode("utf-8"), object_pairs_hook=reject_pairs,
                          parse_constant=lambda _: (_ for _ in ()).throw(Denied("non-finite JSON")))
    except (UnicodeError, json.JSONDecodeError) as e:
        raise Denied("invalid JSON") from e


CHALLENGE_KEYS = {"schema","repo","repository_id","source_commit","control_commit","release_target_commit","run_id","attempt","job_id",
                  "nonce","opened_utc","expires_utc","signed_receipt_sha256","certificate_sha256","release_notes_sha256","assets",
                  "publication_authorized","public_release_approved"}
RECORD_KEYS = {"schema","decision","challenge_sha256","hold_artifact_id","hold_artifact_sha256",
               "run_id","attempt","job_id","source_commit","control_commit","release_target_commit","nonce","certificate_sha256",
               "assets","expires_utc","release_notes_sha256"}


def validate_challenge(c, now):
    exact(c, CHALLENGE_KEYS, "challenge fields")
    need(c["schema"] == "darkline-held-candidate-release120-challenge-v1" and c["repo"] == REPO, "challenge identity")
    for key in ("repository_id","run_id","attempt","job_id"):
        need(idstr(c[key]), "challenge numeric identity")
    for key in ("source_commit","control_commit","release_target_commit"):
        need(hexstr(c[key],40), "challenge Git identity")
    for key in ("nonce","signed_receipt_sha256","certificate_sha256","release_notes_sha256"):
        need(hexstr(c[key],64), "challenge SHA/nonce")
    need(c["source_commit"] != c["control_commit"] and c["release_target_commit"] == c["control_commit"], "distinct app source and exact combined release controls target")
    need(c["publication_authorized"] is False and c["public_release_approved"] is False, "challenge may not approve publication")
    start,end=utc(c["opened_utc"]),utc(c["expires_utc"])
    need(start <= now < end and timedelta(0) < end-start <= MAX_HOLD, "hold not active or too long")
    exact(c["assets"], ASSETS, "exact asset names")
    for row in c["assets"].values():
        exact(row, {"size","sha256"}, "asset fields")
        need(type(row["size"]) is int and row["size"] > 0 and hexstr(row["sha256"],64), "asset identity")
    return start,end


def validate_hold_receipt(c, raw):
    need(sha256(raw).hexdigest() == c["signed_receipt_sha256"], "signed receipt bytes changed")
    r=strict_json(raw)
    need(r["schema"]=="darkline-held-candidate-release120-verified-evidence-v1", "signed receipt schema")
    for key, other in (("source_commit","source_commit"),("verification_control_commit","control_commit"),("release_target_commit","release_target_commit"),
                       ("verification_run_id","run_id"),("verification_run_attempt","attempt"),
                       ("signing_certificate_sha256","certificate_sha256")):
        need(r.get(key) == c[other], "receipt binding "+key)
    need(r.get("verified_exact_bytes")==c["assets"], "receipt exact assets")
    for key in ("signed_emulator_verification_passed","signed_higher_version_upgrade_verified","all_signed_static_verified","source_bundle_digest_verified","actual_targeted_changed_feature_runtime_verified","verification_only"):
        need(r.get(key) is True, "actual same-run receipt gate "+key)
    for key in ("public_release_approved","launch_stable_release","publication_authorized","physical_device_runtime_verified","actual_clean_app_rebuild_verified","full_previous_release_regression_repeated"):
        need(r.get(key) is False, "receipt may not assert "+key)
    need(r.get("signed_runtime_api")=="37.2","actual signed targeted API scope")
    need(r.get("signed_apk_retained_in_ci_workspace_only") is True and r.get("signed_apks_publicly_uploaded") is False, "held workspace-only asset scope")
    return r


def branch(c):
    return f"release120-candidate-authorization/{c['run_id']}-{c['attempt']}"


def validate_record(c, raw_challenge, record, artifact, now):
    start,end=validate_challenge(c,now)
    need(strict_json(raw_challenge)==c, "challenge object not exact bytes")
    exact(record, RECORD_KEYS, "decision fields")
    need(record["schema"]=="darkline-post-verification-draft120-authorization-v1", "decision schema")
    # A hypothetical value recognized after independent owner review; never emitted here.
    need(record["decision"]=="create-owner-only-draft-with-exact-held-assets", "no affirmative exact-byte decision")
    need(record["challenge_sha256"]==sha256(raw_challenge).hexdigest(), "challenge bytes differ")
    for key in ("run_id","attempt","job_id","source_commit","control_commit","release_target_commit","nonce","certificate_sha256","assets","expires_utc","release_notes_sha256"):
        need(record[key]==c[key], "decision mismatch "+key)
    need(idstr(record["hold_artifact_id"]) and hexstr(record["hold_artifact_sha256"],64), "artifact identity")
    need(str(artifact.get("id"))==record["hold_artifact_id"] and artifact.get("name")==HOLD_ARTIFACT, "artifact metadata")
    need(artifact.get("expired") is False and artifact.get("digest")=="sha256:"+record["hold_artifact_sha256"], "artifact digest or expiry")
    workflow_run=artifact.get("workflow_run") or {}
    need(str(workflow_run.get("id"))==c["run_id"] and str(workflow_run.get("repository_id"))==c["repository_id"]
         and str(workflow_run.get("head_repository_id"))==c["repository_id"] and workflow_run.get("head_branch")==VERIFY_BRANCH
         and workflow_run.get("head_sha")==c["control_commit"], "artifact workflow identity")
    created=utc(artifact["created_at"])
    need(start <= created <= now < end, "artifact time")
    return created


def validate_owner_event(c, event, commit, changed_paths, artifact_created, now):
    start,end=validate_challenge(c,now)
    expected_ref="refs/heads/"+branch(c)
    # event must come through the separate GitHub-hosted push job, not a
    # user/runner-supplied JSON string. API and local checkout independently corroborate.
    need(event.get("ref")==expected_ref and event.get("deleted") is False and event.get("forced") is False, "owner push ref")
    need(str(event.get("repository",{}).get("id"))==c["repository_id"]
         and event.get("repository",{}).get("full_name")==REPO, "owner push repo")
    need(event.get("sender",{}).get("id")==OWNER, "owner push sender")
    need(event.get("before")==c["control_commit"], "owner push must be one CAS commit from reviewed controls")
    head=event.get("after")
    need(hexstr(head,40) and commit.get("sha")==head and head!=c["control_commit"], "owner push commit")
    need([item.get("sha") for item in commit.get("parents",[])]==[c["control_commit"]], "owner push exact parent")
    need(changed_paths==[AUTH_PATH], "approval-only commit")
    # Signed Git author dates are NOT trusted for timing. API workflow run
    # created_at and immutable artifact timestamps checked by held runner.
    need(start <= artifact_created <= now < end, "owner review time window")
    return head


def validate_owner_run(c, run, approval_sha, artifact_created, now):
    need(run.get("event")=="push" and run.get("path","").split("@")[0]==AUTH_WORKFLOW, "owner workflow identity")
    for key in ("repository","head_repository"):
        need(str(run.get(key,{}).get("id"))==c["repository_id"]
             and run.get(key,{}).get("full_name")==REPO, "owner workflow repository")
    need(run.get("head_branch")==branch(c) and run.get("head_sha")==approval_sha, "owner run exact branch/commit")
    need(run.get("actor",{}).get("id")==OWNER and run.get("triggering_actor",{}).get("id")==OWNER, "owner workflow actors")
    need(run.get("run_attempt")==1 and run.get("status")=="completed" and run.get("conclusion")=="success", "owner workflow actual first success")
    started,finished=utc(run["created_at"]),utc(run["updated_at"])
    need(artifact_created <= started <= finished <= now < utc(c["expires_utc"]), "owner workflow post-evidence timing")


def validate_held_run(c, run, job, current_main, current_approval, approval_sha, now, existing_tag, existing_release):
    validate_challenge(c,now)
    need(current_main==c["control_commit"] and current_approval==approval_sha, "verification or approval ref changed/revoked")
    need(existing_tag is False and existing_release is False, "existing release/tag")
    need(str(run.get("id"))==c["run_id"] and str(run.get("run_attempt"))==c["attempt"] and run.get("head_sha")==c["control_commit"]
         and run.get("head_branch")==VERIFY_BRANCH and run.get("status")=="in_progress" and run.get("path","").split("@")[0]==HELD_WORKFLOW, "held workflow still active")
    for key in ("repository","head_repository"):
        need(str(run.get(key,{}).get("id"))==c["repository_id"] and run.get(key,{}).get("full_name")==REPO, "held workflow repository")
    need(str(job.get("id"))==c["job_id"] and str(job.get("run_id"))==c["run_id"] and job.get("status")=="in_progress", "held job still active")
    # Real adapter must check exact mandatory named steps, successful (not
    # skipped/neutral) conclusions and proof asset before accepting this object.
    return "eligible_for_separate_post_verification_decision_only"


def wait_bounded(probe, monotonic, sleep, deadline, interval=10):
    # probe returns None only for absent authorization, NEVER for invalid/revoked.
    # Any malformed response, ambiguity, denial or transport validation error raises.
    while monotonic() < deadline:
        result=probe()
        if result is not None:
            need(monotonic() < deadline, "authorization arrived after bounded deadline")
            return result
        sleep(min(interval, max(0,deadline-monotonic())))
    raise Denied("authorization not received before bounded deadline")

