#!/usr/bin/env python3
"""Plan or materialize reviewed source text from the single pinned SDK superproject.

The default acquisition mode is a dry run. No clone, checkout, archive, submodule
fetch or media fetch is supported. A successful batch is NOT Corresponding Source.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import sys
import tempfile
from typing import Callable
from urllib.parse import quote
from urllib.request import Request, build_opener

import verify_sdk_source as pinned

MAX_FILE = 2 * 1024 * 1024
MAX_BATCH = 32 * 1024 * 1024
MAX_FILES = 300
MAX_REVIEW = 256 * 1024
ROOT_COMPONENTS = frozenset({
    "bctoolbox", "belle-sip", "belcard", "belr", "liblinphone", "mediastreamer2",
    "ortp", "bzrtp", "lime", "msoboe", "msaaudio", "msandroidcamera2", "mswebrtc",
    "cmake", "docker-files", ".gitlab-ci-files",
})
ROOT_FILES = frozenset({
    ".gitmodules", "CMakeLists.txt", "CMakePresets.json", "LICENSE.txt", "README.md",
    "CHANGELOG.md", ".gitlab-ci.yml", ".gitignore", ".gitattributes",
})
TEXT_SUFFIXES = frozenset({
    ".c", ".cc", ".cpp", ".cxx", ".h", ".hh", ".hpp", ".hxx", ".m", ".mm",
    ".s", ".asm", ".java", ".kt", ".kts", ".sh", ".py", ".cmake",
    ".gradle", ".yml", ".yaml", ".json", ".xml", ".properties", ".pc", ".belr",
    ".conf", ".cfg", ".rc", ".def", ".map", ".in",
})
DENIED_PARTS = frozenset({
    "test", "tests", "tester", "testing", "fixtures", "testdata", "test-data",
    "example", "examples", "sample", "samples", "demo", "demos", "assets", "rings",
    "ringtone", "ringtones", "sounds", "music", "movies", "recordings", "captures",
    "resources", "res", "build", "outputs", "binary", "binaries",
})
DENIED_SUFFIXES = pinned.MEDIA | frozenset({
    ".zip", ".jar", ".aar", ".apk", ".tar", ".gz", ".tgz", ".bz2", ".xz", ".7z",
    ".rar", ".so", ".a", ".o", ".elf", ".exe", ".dll", ".class", ".bin", ".dat",
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".pdf", ".ttf", ".otf",
    ".ico", ".bmp", ".p12", ".jks", ".key", ".pfx", ".p7b", ".der",
})
NOTICE_NAME = re.compile(r"(?:LICENSE|COPYING|NOTICE|AUTHORS|COPYRIGHTS?)(?:[._-][A-Za-z0-9_+-]+)?\Z", re.I)
REVISION = pinned.COMMIT


def allowed_source_path(path: str) -> bool:
    """Eligibility, not automatic approval: path class AND explicit reviewed hash are required."""
    if not pinned.safe_path(path):
        return False
    parts = PurePosixPath(path).parts
    if any(part.casefold() in DENIED_PARTS for part in parts[:-1]):
        return False
    # Examine *every* suffix so e.g. demo.wav.in cannot qualify as a template.
    suffixes = [s.casefold() for s in PurePosixPath(path).suffixes]
    if any(suffix in DENIED_SUFFIXES for suffix in suffixes):
        return False
    if path in ROOT_FILES:
        return True
    if len(parts) < 2 or parts[0] not in ROOT_COMPONENTS:
        return False
    # Reviewed textual certificate exception only. No other PEM/key path can qualify.
    if path == "liblinphone/share/rootca.pem":
        return True
    if NOTICE_NAME.fullmatch(parts[-1]) or parts[-1] in {"README", "README.md", "CMakeLists.txt", "Makefile"}:
        return True
    # Exact source/text categories. Unknown suffixes, markdown docs and extensionless
    # content are not fetched unless they become an explicit separately reviewed rule.
    return bool(suffixes and suffixes[-1] in TEXT_SUFFIXES)


def eligible(entry: dict) -> bool:
    return (entry.get("type") == "blob" and entry.get("mode") in {"100644", "100755"}
            and type(entry.get("size")) is int and 0 < entry["size"] <= MAX_FILE
            and isinstance(entry.get("sha"), str) and pinned.SHA1.fullmatch(entry["sha"]) is not None
            and allowed_source_path(entry.get("path", "")))


def safe_json_file(path: Path, limit: int) -> dict:
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    pinned.require(len(data) <= limit, "Input exceeds size limit")
    return pinned.parse_json(data)


def checked_tree(tree: dict, manifest: dict) -> dict[str, dict]:
    links = pinned.validate_manifest(manifest)
    pinned.validate_tree(tree, links)
    return {entry["path"]: entry for entry in tree["tree"]}


def plan(tree: dict, manifest: dict) -> dict:
    indexed = checked_tree(tree, manifest)
    candidates = []
    for path, entry in sorted(indexed.items()):
        if eligible(entry):
            candidates.append({"path": path, "git_blob_sha": entry["sha"], "size": entry["size"],
                               "reviewed": False, "reason": ""})
    return {
        "schema": 1, "upstream_commit": REVISION, "kind": "candidate-plan-not-approval",
        "total_tree_entries": len(indexed), "candidates": candidates,
        "candidate_count": len(candidates), "candidate_bytes": sum(x["size"] for x in candidates),
        "gitlinks_not_fetched": sum(entry.get("mode") == "160000" for entry in indexed.values()),
        "ineligible_or_non_file_entries": len(indexed) - len(candidates),
        "source_package_complete": False, "public_release_approved": False,
    }


def validate_review(review: dict, indexed: dict[str, dict]) -> list[dict]:
    pinned.require(review.get("schema") == 1 and review.get("upstream_commit") == REVISION
                   and review.get("kind") == "explicit-reviewed-source-allowlist",
                   "Expected an explicit reviewed allowlist for this exact commit")
    records = review.get("files")
    pinned.require(isinstance(records, list) and 0 < len(records) <= MAX_FILES, "Review batch count outside limit")
    result = []
    seen = set()
    total = 0
    for row in records:
        pinned.require(isinstance(row, dict) and set(row) == {"path", "git_blob_sha", "reviewed", "reason"},
                       "Unexpected approval fields")
        path = row["path"]
        pinned.require(isinstance(path, str) and allowed_source_path(path) and path not in seen,
                       "Unsafe, ineligible or duplicate source path")
        pinned.require(row["reviewed"] is True and isinstance(row["reason"], str)
                       and 8 <= len(row["reason"].strip()) <= 512,
                       "Explicit positive per-file review and reason required")
        entry = indexed.get(path, {})
        pinned.require(eligible(entry) and entry["sha"] == row["git_blob_sha"],
                       "Approved entry is not an exact eligible regular Git blob")
        total += entry["size"]
        pinned.require(total <= MAX_BATCH, "Reviewed batch exceeds byte limit")
        result.append({"path": path, "git_blob_sha": entry["sha"], "size": entry["size"],
                       "reason": row["reason"].strip()})
        seen.add(path)
    return sorted(result, key=lambda item: item["path"])


def check_text(entry: dict, data: bytes) -> str:
    pinned.require(len(data) == entry["size"] <= MAX_FILE and pinned.git_blob_hash(data) == entry["git_blob_sha"],
                   "Source blob size/hash mismatch")
    pinned.require(not data.startswith((b"RIFF", b"OggS", b"ID3", b"fLaC", b"\x1a\x45\xdf\xa3", b"PK\x03\x04",
                                       b"\x7fELF", b"%PDF", b"\x89PNG", b"GIF8", b"\x1f\x8b")),
                   "Binary/container signature refused")
    text = data.decode("utf-8", errors="strict")
    pinned.require(all(ord(c) >= 32 and ord(c) != 127 or c in "\t\n\r\f" for c in text),
                   "Non-text control data refused")
    pinned.require(not text.lstrip().startswith("version https://git-lfs.github.com/spec/v1"),
                   "Git LFS object reference refused")
    if entry["path"] == "liblinphone/share/rootca.pem":
        pinned.require("-----BEGIN CERTIFICATE-----" in text and "PRIVATE KEY" not in text,
                       "Only public CA certificates are permitted")
    return hashlib.sha256(data).hexdigest()


def fetch_reviewed_raw(entry: dict) -> bytes:
    # This function receives only preflight-validated entries from acquire. It still
    # restricts path/size/hash syntax independently and never accepts a caller URL.
    path = entry["path"]
    pinned.require(allowed_source_path(path)
                   and isinstance(entry["git_blob_sha"], str) and pinned.SHA1.fullmatch(entry["git_blob_sha"]) is not None
                   and type(entry["size"]) is int and 0 < entry["size"] <= MAX_FILE,
                   "Unapproved source transfer")
    url = pinned.RAW_BASE + quote(path, safe="/")
    request = Request(url, headers={"User-Agent": "DarkLinePhone-SDK-Source/1", "Accept-Encoding": "identity"})
    with build_opener(pinned.NoRedirect).open(request, timeout=15) as response:
        pinned.require(response.status == 200 and response.geturl() == url, "Unexpected source HTTP response")
        pinned.require(response.headers.get("Content-Encoding", "identity").lower() == "identity",
                       "Compressed source response refused")
        declared = response.headers.get("Content-Length")
        if declared is not None:
            pinned.require(int(declared) == entry["size"], "Source HTTP length differs")
        data = response.read(entry["size"] + 1)
    check_text(entry, data)
    return data


def fresh_destination(destination: Path) -> Path:
    # Reject symlinks (including dangling links) and any existing destination.
    # Existing parent only: no implicit creation outside the reviewed output root.
    absolute = destination.absolute()
    pinned.require(not absolute.exists() and not absolute.is_symlink(), "Destination already exists")
    for parent in absolute.parents:
        pinned.require(not parent.is_symlink(), "Destination ancestor is a symlink")
    pinned.require(absolute.parent.is_dir(), "Destination parent must be an existing directory")
    return absolute


def acquire(review: dict, manifest: dict, local_tree: dict, destination: Path | None = None, *,
            execute: bool = False,
            fetch_tree: Callable[[], bytes] = lambda: pinned.fetch_metadata(pinned.TREE_URL),
            fetch_raw: Callable[[dict], bytes] = fetch_reviewed_raw) -> dict:
    # Complete validation before network I/O or filesystem creation, even in execute mode.
    indexed = checked_tree(local_tree, manifest)
    selected = validate_review(review, indexed)
    report = {"schema": 1, "upstream_commit": REVISION, "reviewed_file_count": len(selected),
              "reviewed_bytes": sum(row["size"] for row in selected),
              "source_files_materialized": False, "live_tree_verified": False,
              "source_package_complete": False, "public_release_approved": False,
              "files": selected}
    if not execute:
        return report
    pinned.require(destination is not None, "An explicit fresh destination is mandatory")
    destination = fresh_destination(destination)
    # Never trust a possibly edited local tree file when acquiring content.
    live = checked_tree(pinned.parse_json(fetch_tree()), manifest)
    pinned.require(validate_review(review, live) == selected, "Live metadata differs from the reviewed plan")
    report["live_tree_verified"] = True

    # Stage in a private sibling; the final destination is reserved only after all
    # blobs check out. Failures leave no destination and temporary bytes are removed.
    with tempfile.TemporaryDirectory(prefix=".sdk-source-", dir=destination.parent) as temp:
        stage = Path(temp)
        source = stage / "source"
        source.mkdir(mode=0o700)
        verified = []
        for entry in selected:
            data = fetch_raw(entry)
            file_sha256 = check_text(entry, data)
            path = source.joinpath(*PurePosixPath(entry["path"]).parts)
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as output:
                output.write(data)
            os.chmod(path, 0o600)
            verified.append({**entry, "sha256": file_sha256})
        report["files"] = verified
        report["source_files_materialized"] = True
        report["completion_marker"] = "reviewed-source-batch-not-complete-sdk"
        metadata = stage / "provenance.json"
        metadata.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        os.chmod(metadata, 0o600)
        # mkdir is no-clobber; completion marker is moved LAST. An interrupted
        # output lacking provenance.json must never be consumed as a valid batch.
        destination.mkdir(mode=0o700, exist_ok=False)
        try:
            source.rename(destination / "source")
            metadata.rename(destination / "provenance.json")
        except OSError:
            # Do not remove or replace any pre-existing user files. An incomplete
            # newly reserved destination is explicitly not a valid batch.
            raise
    return report


def main(argv=None) -> int:
    default = Path(__file__).resolve().parents[2] / "docs" / "linphone-5.5.52-source-manifest.json"
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=default)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("fetch-tree", help="Read only the exact upstream Git tree metadata to stdout")
    plan_parser = commands.add_parser("plan", help="List candidates, never approvals, from an offline tree")
    plan_parser.add_argument("--tree", type=Path, required=True)
    acquire_parser = commands.add_parser("acquire", help="Validate reviewed source batch; dry-run by default")
    acquire_parser.add_argument("--tree", type=Path, required=True)
    acquire_parser.add_argument("--review", type=Path, required=True)
    acquire_parser.add_argument("--destination", type=Path)
    acquire_parser.add_argument("--execute", action="store_true",
                                help="Explicitly fetch verified reviewed text into a fresh destination")
    args = parser.parse_args(argv)

    try:
        manifest = safe_json_file(args.manifest, pinned.MAX_TEXT)
        if args.command == "fetch-tree":
            tree = pinned.parse_json(pinned.fetch_metadata(pinned.TREE_URL))
            checked_tree(tree, manifest)
            result = tree
        else:
            tree = safe_json_file(args.tree, pinned.MAX_TREE)
            if args.command == "plan":
                result = plan(tree, manifest)
            else:
                review = safe_json_file(args.review, MAX_REVIEW)
                result = acquire(review, manifest, tree, args.destination, execute=args.execute)
        print(json.dumps(result, indent=2, sort_keys=True))
        return 0
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError) as error:
        print("SDK source acquisition failed: " + str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
