#!/usr/bin/env python3
"""Verify reviewed baseline acceptance despite workflow_run control-head drift.

A successful workflow_run's head SHA is the control checkout metadata, not the
triggering source checkout. Require reviewed artifact digests, successful jobs,
their checkout/action upload logs, and actual test receipts. No artifact is
executed or extracted.
"""
import argparse
import hashlib
import io
import json
import pathlib
import re
import stat
import subprocess
import zipfile
import xml.etree.ElementTree as ET

APIS = ("29", "37.2")
CASES = {
    "archive-retention": ("com.darkline.phone.media.ArchiveRetentionAndroidTest", "workerExpiresOnlyAuthorizedEntriesWithoutArchiveScreenOrNewCommit"),
    "carrier-notification": ("com.darkline.phone.telecom.CallNoticePrivacyAndroidTest", "realNotificationNeverCarriesSyntheticCallerIdentifiers"),
}
SHA = re.compile(r"[0-9a-f]{64}")
COMMIT = re.compile(r"[0-9a-f]{40}")
RUN = re.compile(r"[1-9][0-9]*")

def require(ok, message):
    if not ok:
        raise ValueError(message)

def json_bytes(raw):
    return json.loads(raw.decode("utf-8"))

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

def check_run(run, repo, run_id, path, event):
    require(str(run["id"]) == run_id and run["path"].split("@")[0] == path and run["event"] == event, "wrong workflow identity/event")
    require(run["head_branch"] == "main" and run["repository"]["full_name"] == repo and run["head_repository"]["full_name"] == repo, "wrong repository or branch")
    require(run["status"] == "completed" and run["conclusion"] == "success" and int(run["run_attempt"]) >= 1, "workflow did not succeed")
    require(COMMIT.fullmatch(run["head_sha"]), "invalid workflow control head")

def check_job(job, run, api, row):
    require(str(job["id"]) == row["job_id"] and str(job["run_id"]) == str(run["id"]), "wrong emulator job")
    require(job["name"] == f"devices ({api})" and job["status"] == "completed" and job["conclusion"] == "success", "emulator job not successful")
    if "run_attempt" in job:
        require(job["run_attempt"] == run["run_attempt"], "stale job attempt")
    steps = job["steps"]
    for name in ("Run actions/checkout@v4", "Smoke and instrumentation (synthetic emulator only)", "Upload reports only"):
        found = [i for i in steps if i["name"] == name]
        require(len(found) == 1 and found[0]["status"] == "completed" and found[0]["conclusion"] == "success", "mandatory emulator step failed: " + name)

def check_artifact(meta, run, repo_id, api, row):
    require(str(meta["id"]) == row["artifact_id"] and meta["name"] == f"emulator-api-{api}", "wrong emulator artifact")
    require(meta["expired"] is False and 0 < meta["size_in_bytes"] <= 16*1024*1024 and meta["digest"] == "sha256:" + row["archive_sha256"], "missing, expired or changed emulator archive")
    parent = meta["workflow_run"]
    require(str(parent["id"]) == str(run["id"]) and parent["head_branch"] == "main" and parent["head_sha"] == run["head_sha"], "artifact parent workflow mismatch")
    require(parent["repository_id"] == repo_id and parent["head_repository_id"] == repo_id, "artifact parent repository mismatch")

def check_log(raw, source, run_id, api, row):
    # The previous baseline workflow did not yet emit a dedicated source marker.
    # GitHub actions/checkout logs exact input, checkout command and git log HEAD.
    # The same job's upload-action log links the exact artifact ID and ZIP digest.
    require(len(raw) <= 16*1024*1024, "oversized job log")
    # Only remove SGR color formatting, never interpret cursor/OSC escape codes.
    # Split only actual LF records; do not normalize other control separators into lines.
    lines = raw.decode("utf-8").split("\n")
    lines = [re.sub(r"\x1b\[[0-9;:]*m", "", l.removesuffix("\r")) for l in lines]
    lines = [re.sub(r"^\d{4}-\d\d-\d\dT\S+Z ", "", l) for l in lines]
    markers = [
        f"  ref: {source}",
        f"[command]/usr/bin/git checkout --progress --force {source}",
        "[command]/usr/bin/git log -1 --format=%H",
        source,
        f"  system-image-api-level: {api}",
        "Actual passing SIP loopback instrumentation result found.",
        f"SHA256 digest of uploaded artifact zip is {row['archive_sha256']}",
        f"Artifact emulator-api-{api}.zip successfully finalized. Artifact ID {row['artifact_id']}",
    ]
    positions = []
    for marker in markers:
        match = [i for i, l in enumerate(lines) if l == marker]
        require(len(match) == 1, "missing/ambiguous reviewed checkout, runtime or upload marker")
        positions.append(match[0])
    require(positions == sorted(positions) and positions[3] == positions[2] + 1, "checkout/runtime/upload marker order mismatch")
    require(any(l == f"Artifact download URL: https://github.com/DarkLineDIXX/darkline-phone/actions/runs/{run_id}/artifacts/{row['artifact_id']}" for l in lines), "artifact URL does not bind run")

def check_xml(raw, classname, method, baseline=False):
    require(len(raw) <= 1024*1024 and b"<!DOCTYPE" not in raw.upper() and b"<!ENTITY" not in raw.upper(), "invalid XML")
    root = ET.fromstring(raw)
    require(root.tag == "testsuites" and root.get("failures") == "0" and root.get("errors") == "0", "test suite failed")
    if not baseline:
        require(root.get("tests") == "1" and root.get("skipped") == "0", "SIP suite not fully exercised")
    matches = [x for x in root.iter("testcase") if x.get("classname") == classname and x.get("name") == method]
    require(len(matches) == 1 and not any(x.tag in ("failure", "error", "skipped") for x in matches[0]), "required test did not actually pass")

def check_archive(raw, row):
    require(len(raw) <= 16*1024*1024 and sha(raw) == row["archive_sha256"], "emulator archive digest mismatch")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        infos = z.infolist()
        require(0 < len(infos) <= 2000 and len({i.filename for i in infos}) == len(infos), "duplicate or excessive entries")
        require(sum(i.file_size for i in infos) <= 128*1024*1024, "oversized expanded archive")
        for i in infos:
            p = pathlib.PurePosixPath(i.filename)
            mode = stat.S_IFMT(i.external_attr >> 16)
            require(not p.is_absolute() and ".." not in p.parts and "\\" not in i.filename and mode in (0, stat.S_IFREG, stat.S_IFDIR) and not (i.flag_bits & 1), "unsafe archive entry")
        require(z.read("acceptance/status.txt") == b"ui=0\nbackup=0\nsip=0\n", "baseline acceptance failed")
        pfx = "acceptance/baseline-privacy/"
        proof = json_bytes(z.read(pfx + "baseline-privacy-proof.json"))
        require(proof["schema"] == "darkline-baseline-privacy-tests-v1" and set(proof["cases"]) == set(CASES), "privacy case receipt missing")
        require(all(proof[k] is False for k in ("physical_device_runtime_verified", "signed_release_runtime_verified", "public_release_approved")), "baseline receipt overclaims scope")
        for key, (cls, method) in CASES.items():
            p = proof["cases"][key]
            require(p["classname"] == cls and p["method"] == method and p["xml"] == key+".xml" and p["passed"] is True, "privacy receipt wrong case")
            x = z.read(pfx + p["xml"])
            require(sha(x) == p["xml_sha256"], "privacy XML changed")
            check_xml(x, cls, method, baseline=True)
        sip = [i for i in z.namelist() if i.startswith("outputs/androidTest-results/connected/debug/TEST-") and i.endswith(".xml")]
        require(len(sip) == 1, "SIP XML missing/ambiguous")
        check_xml(z.read(sip[0]), "com.darkline.phone.sip.SipLoopbackTest", "digestRegistrationOutgoingAndIncomingCallsWithRemoteTone")
        for stage, method in (("seed", "seedInterruptedRestore"), ("recover", "recoverAfterRealRestart")):
            out = z.read(f"backup-test/{stage}.txt").decode("utf-8")
            require("INSTRUMENTATION_STATUS: class=com.darkline.phone.data.BackupProcessRestartTest" in out and f"INSTRUMENTATION_STATUS: test={method}" in out and "OK (1 test)" in out and "INSTRUMENTATION_CODE: -1" in out, "backup restart stage failed")
        require("second stage asserts different PID" in z.read("backup-test/restart-evidence.txt").decode("utf-8"), "process restart proof missing")
        for variant in ("day", "night", "compact"):
            out = z.read(f"ui-test/{variant}/instrumentation.txt").decode("utf-8")
            require("OK (1 test)" in out and "INSTRUMENTATION_CODE: -1" in out, "UI variant failed")
            require("no_call_session_or_log=true" in z.read(f"ui-test/{variant}/evidence.txt").decode("utf-8"), "UI no-call safety evidence missing")

def verify(approved, repo, source, cache, approval_commit, api_get):
    require(repo == "DarkLineDIXX/darkline-phone" and COMMIT.fullmatch(source) and RUN.fullmatch(cache) and COMMIT.fullmatch(approval_commit), "invalid trusted source identity")
    require(approved["app_commit"] == source and approved["source_cache_run_id"] == cache, "reviewed baseline bound to different source")
    b = approved["baseline_emulator_acceptance"]
    require(b["source_commit"] == source and b["source_cache_run_id"] == cache and set(b["apis"]) == set(APIS), "reviewed baseline source/API mismatch")
    android_id, run_id = b["android_verification_run_id"], b["emulator_run_id"]
    require(RUN.fullmatch(android_id) and RUN.fullmatch(run_id) and android_id != run_id, "invalid baseline run IDs")
    def get(p):
        return api_get("repos/" + repo + "/" + p)
    def j(p):
        return json_bytes(get(p))
    android = j(f"actions/runs/{android_id}")
    check_run(android, repo, android_id, ".github/workflows/android.yml", "push")
    require(android["head_sha"] == source, "Android verification did not build exact source")
    run = j(f"actions/runs/{run_id}")
    check_run(run, repo, run_id, ".github/workflows/emulator.yml", "workflow_run")
    # Query the latest attempt explicitly and require exact reviewed job IDs below.
    require(j(f"compare/{run['head_sha']}...{approval_commit}")["status"] in ("ahead", "identical"), "emulator control head not trusted approval ancestry")
    jobs = j(f"actions/runs/{run_id}/attempts/{run['run_attempt']}/jobs?per_page=100")
    require(jobs["total_count"] == 2 and len(jobs["jobs"]) == 2, "exact two emulator matrix jobs required")
    artifacts = j(f"actions/runs/{run_id}/artifacts?per_page=100")
    require(artifacts["total_count"] == 2 and len(artifacts["artifacts"]) == 2, "exact two emulator artifacts required")
    for api in APIS:
        row = b["apis"][api]
        require(RUN.fullmatch(row["job_id"]) and RUN.fullmatch(row["artifact_id"]) and SHA.fullmatch(row["archive_sha256"]), "invalid reviewed baseline artifact identity")
        m = [x for x in jobs["jobs"] if x["name"] == f"devices ({api})"]
        a = [x for x in artifacts["artifacts"] if x["name"] == f"emulator-api-{api}"]
        require(len(m) == len(a) == 1, "missing/duplicate baseline API result")
        check_job(m[0], run, api, row)
        check_artifact(a[0], run, run["repository"]["id"], api, row)
        check_log(get(f"actions/jobs/{row['job_id']}/logs"), source, run_id, api, row)
        raw = get(f"actions/artifacts/{row['artifact_id']}/zip")
        require(len(raw) == a[0]["size_in_bytes"], "artifact length differs from metadata")
        check_archive(raw, row)
    print("Exact source Android verification and both trusted baseline emulator artifacts verified.")

def gh_command(endpoint):
    command = ["gh", "api"]
    # The CLI protects terminals from escape sequences. Allow only exact
    # trusted-repository Actions job log endpoints, captured as bytes in memory.
    # Never pass this option to arbitrary API/JSON calls or render raw job logs.
    if re.fullmatch(r"repos/DarkLineDIXX/darkline-phone/actions/jobs/[1-9][0-9]*/logs", endpoint):
        command.append("--allow-escape-sequences")
    return [*command, endpoint]

def gh(endpoint):
    return subprocess.check_output(gh_command(endpoint), stderr=subprocess.PIPE, timeout=90)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--approval", type=pathlib.Path, required=True)
    p.add_argument("--repo", required=True)
    p.add_argument("--source", required=True)
    p.add_argument("--cache", required=True)
    p.add_argument("--approval-commit", required=True)
    a = p.parse_args()
    verify(json_bytes(a.approval.read_bytes()), a.repo, a.source, a.cache, a.approval_commit, gh)

if __name__ == "__main__":
    main()
