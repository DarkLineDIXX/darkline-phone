#!/usr/bin/env python3
"""Audit the pinned Linphone source metadata without downloading SDK artifacts/media.

Only --online performs network I/O. The executable fetch allowlist is independent of
the repository manifest. The report is provenance evidence, never release approval.
"""
from __future__ import annotations

import argparse
import configparser
import hashlib
import json
import posixpath
import re
import sys
from pathlib import Path, PurePosixPath
from typing import Callable
from urllib.parse import quote, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

COMMIT = "40a0da77344ad3a25e2d71dd72154239ba4cb4fe"
TAG = "5.5.52"
MIRROR = "https://github.com/BelledonneCommunications/linphone-sdk"
UPSTREAM = "https://gitlab.linphone.org/BC/public/linphone-sdk.git"
TREE_URL = f"https://api.github.com/repos/BelledonneCommunications/linphone-sdk/git/trees/{COMMIT}?recursive=1"
RAW_BASE = f"https://raw.githubusercontent.com/BelledonneCommunications/linphone-sdk/{COMMIT}/"
MAVEN = f"https://download.linphone.org/maven_repository/org/linphone/linphone-sdk-android/{TAG}/"
ARTIFACT = f"linphone-sdk-android-{TAG}"
# Exact reviewed source/control files. No paths from untrusted metadata are fetched.
REVIEWED = {
    ".gitmodules": "e5a817e32cc6c3da2a738ea0a26330b25bea48fa",
    "LICENSE.txt": "be3f7b28e564e7dd05eaf59d64adba1a4065ac0e",
    "README.md": "e877d77b1d9e0bffa57d2553f07bfc8e1152894b",
    ".gitlab-ci-files/android/builds.yml": "ba9fe54dcae44a9f972213fc97064a849912250f",
    ".gitlab-ci-files/android/uploads.yml": "18268090fc63de8e52032c7d28ad36833ba84bbb",
    ".gitlab-ci-files/.docker-images.yml": "62bfd34696dfd544c49a5acacd304cd0100b4a4c",
    "CMakePresets.json": "0a2761e01ac13c52f1e8c4d8460a5029d75a2448",
    "CMakeLists.txt": "09ba59ecf121561a495359c5682709a23e9058e3",
    "cmake/Android/gradle/build.gradle.cmake": "7dab7d23c905c21aa41692d4d39a2172db17312a",
    "cmake/Android/gradle/upload.gradle.cmake": "c453105a9ba46592ca79220d9d056a7c492d990d",
}
PUBLISHED_CHECKSUMS = {
    f"{ARTIFACT}.aar": "1bee87c68e4fc96b86f4d23ffe362bf37b3ea5c7a9defc56c87303f591855512",
    f"{ARTIFACT}-sources.jar": "60cc112fb8a5b4a2a772a42a71a406f3d2d7bb3a3a37a1ae6f57d93760cf2c19",
    f"{ARTIFACT}.pom": "9bad37bcd9b50f444367067b21b5eac0720e6f49daccbcb0a6a984d0473f3fb5",
}
EXPECTED_LINKS = 31
# SHA-256 of canonical sorted path/commit/resolved-origin triples from the verified full tree.
PINNED_LINKS_SHA256 = "46ada0a46976b515c6ac61aad1f52416d1b70deaa1ea755f4698ea0de0dc8ed7"
EXPECTED_TREE_ENTRIES = 6633
SHA1 = re.compile(r"[0-9a-f]{40}\Z")
SHA256 = re.compile(r"[0-9a-f]{64}\Z")
MEDIA = {".wav", ".mkv", ".mp3", ".ogg", ".flac", ".aac", ".m4a", ".aiff", ".mp4", ".webm",
         ".mov", ".mid", ".midi", ".amr", ".3gp", ".sil", ".au", ".opus", ".raw", ".pcm"}
MAX_TREE = 4 * 1024 * 1024
MAX_TEXT = 512 * 1024


class AuditFailure(ValueError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise AuditFailure(message)


def safe_path(path: str) -> bool:
    return (isinstance(path, str) and bool(path) and len(path) <= 512 and
            not path.startswith("/") and "\\" not in path and
            all(ord(char) >= 32 and ord(char) != 127 for char in path) and
            all(part not in ("", ".", "..", ".git") for part in path.split("/")))


def parse_json(content: bytes) -> dict:
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, "Duplicate JSON field")
            result[key] = value
        return result
    value = json.loads(content.decode("utf-8"), object_pairs_hook=unique)
    require(isinstance(value, dict), "Expected a JSON object")
    return value


def resolved_source_url(path: str, declared: str) -> str:
    """Resolve only expected vendor paths; never pass arbitrary origins to network code."""
    require(safe_path(path), "Unsafe submodule path")
    if path in {"bcg729", "bcmatroska2"}:
        require(declared == f"../{path}.git", "Unexpected relative submodule origin")
        return f"https://gitlab.linphone.org/BC/public/{path}.git"
    exceptions = {
        "belle-sip/tester/cpp-httplib": "https://gitlab.linphone.org/BC/public/external/cpp-httplib.git",
        "external/hidapi": "https://github.com/libusb/hidapi.git",
        "msoboe/oboe": "https://github.com/google/oboe",
    }
    expected = exceptions.get(path)
    if expected is None:
        require(path.startswith("external/") and path.count("/") == 1, "Unreviewed submodule namespace")
        expected = f"https://gitlab.linphone.org/BC/public/{path}.git"
    require(declared == expected, "Unexpected submodule origin")
    return expected


def git_blob_hash(content: bytes) -> str:
    header = b"blob " + str(len(content)).encode("ascii") + b"\x00"
    return hashlib.sha1(header + content).hexdigest()  # Git object identity, not content authentication alone.


def validate_manifest(manifest: dict) -> dict[str, dict]:
    require(manifest.get("schema") == 1, "Unknown manifest schema")
    upstream = manifest["upstream"]
    require(upstream["commit"] == COMMIT and upstream["tag"] == TAG
            and upstream["repository"] == UPSTREAM and upstream["official_github_mirror"] == MIRROR
            and upstream["tree_api"] == TREE_URL and upstream["tree_complete"] is True
            and upstream["tree_entries"] == EXPECTED_TREE_ENTRIES
            and upstream["tag_license"] == "AGPL-3.0" and upstream["artifact_pom_license"] == "GPL-3.0",
            "Unexpected upstream identity, license or incomplete tree")
    files = manifest["verified_source_files"]
    require(isinstance(files, list) and len(files) == len(REVIEWED), "Reviewed source file count differs")
    actual = {}
    for item in files:
        path = item["path"]
        require(path in REVIEWED and path not in actual and safe_path(path), "Unreviewed/repeated source file")
        sha = item["git_blob_sha"]
        require(sha == REVIEWED[path] and item["url"] == f"{MIRROR}/blob/{COMMIT}/{path}", "Source blob identity differs")
        actual[path] = sha
    require(actual == REVIEWED, "Reviewed source file set differs")

    maven = manifest["maven"]
    require(maven["coordinate"] == f"org.linphone:linphone-sdk-android:{TAG}"
            and maven["directory"] == MAVEN, "Unexpected Maven origin or coordinate")
    artifacts = maven["artifacts"]
    require(isinstance(artifacts, list) and len(artifacts) == len(PUBLISHED_CHECKSUMS), "Artifact count differs")
    checksums = {}
    for item in artifacts:
        url = item["url"]
        filename = posixpath.basename(urlsplit(url).path)
        require(filename in PUBLISHED_CHECKSUMS and filename not in checksums and url == MAVEN + filename,
                "Unknown/repeated Maven artifact")
        require(item["vendor_sha256_url"] == url + ".sha256", "Invalid checksum URL")
        sha = item["vendor_sha256"]
        require(sha == PUBLISHED_CHECKSUMS[filename] and SHA256.fullmatch(sha) is not None, "Vendor checksum differs")
        require(type(item["file_hash_independently_verified"]) is bool, "Invalid artifact evidence flag")
        require(filename.endswith(".pom") or item["file_hash_independently_verified"] is False,
                "Binary/source archive hash must not be claimed verified by metadata audit")
        checksums[filename] = sha
    require(checksums == PUBLISHED_CHECKSUMS, "Artifact set differs")

    links = manifest["submodules"]
    require(isinstance(links, list) and len(links) == EXPECTED_LINKS, "Pinned submodule count differs")
    by_path = {}
    for item in links:
        path = item["path"]
        require(safe_path(path) and path not in by_path, "Unsafe/repeated submodule path")
        require(isinstance(item["commit"], str) and SHA1.fullmatch(item["commit"]) is not None,
                "Submodule revision must be an exact Git commit")
        require(item["source_git_url"] == resolved_source_url(path, item["gitmodules_url"]), "Source origin differs")
        by_path[path] = item
    triples = sorted((path, item["commit"], item["source_git_url"]) for path, item in by_path.items())
    encoded = json.dumps(triples, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    require(hashlib.sha256(encoded).hexdigest() == PINNED_LINKS_SHA256, "Pinned gitlink inventory differs")
    return by_path


def validate_tree(tree: dict, links: dict[str, dict]) -> int:
    require(tree.get("sha") == COMMIT and tree.get("truncated") is False, "Unexpected or truncated tree")
    entries = tree.get("tree")
    require(isinstance(entries, list) and len(entries) == EXPECTED_TREE_ENTRIES, "Tree inventory count differs")
    indexed = {}
    for entry in entries:
        path = entry["path"]
        require(safe_path(path) and path not in indexed, "Unsafe/repeated tree path")
        require(isinstance(entry["sha"], str) and SHA1.fullmatch(entry["sha"]) is not None, "Invalid tree SHA")
        indexed[path] = entry
    actual_links = {path: entry["sha"] for path, entry in indexed.items() if entry.get("mode") == "160000"}
    require(actual_links == {path: item["commit"] for path, item in links.items()}, "Submodule commits differ")
    require(all(indexed[path].get("type") == "commit" for path in actual_links), "Invalid gitlink type")
    for path, sha in REVIEWED.items():
        entry = indexed.get(path, {})
        require(entry.get("mode") in {"100644", "100755"} and entry.get("type") == "blob"
                and entry.get("sha") == sha and type(entry.get("size")) is int and 0 <= entry["size"] <= MAX_TEXT,
                "Reviewed file missing, substituted, symlinked or oversized")
    return sum(entry.get("type") == "blob" and PurePosixPath(path).suffix.lower() in MEDIA
               for path, entry in indexed.items())


def validate_gitmodules(text: str, links: dict[str, dict]) -> None:
    config = configparser.ConfigParser(interpolation=None, strict=True)
    config.read_string(text)
    found = {}
    for section in config.sections():
        require(section.startswith('submodule "') and section.endswith('"'), "Unexpected submodule section")
        path = config[section]["path"]
        url = config[section]["url"].strip()
        require(path in links and path not in found, "Missing/repeated gitlink declaration")
        require(url == links[path]["gitmodules_url"] and resolved_source_url(path, url) == links[path]["source_git_url"],
                "Gitmodule URL differs")
        found[path] = url
    require(set(found) == set(links), "Incomplete .gitmodules declarations")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise AuditFailure("Redirect blocked: provenance endpoints are pinned")


def allowed_endpoints() -> dict[str, int]:
    return {TREE_URL: MAX_TREE,
            **{RAW_BASE + quote(path, safe="/"): MAX_TEXT for path in REVIEWED},
            **{MAVEN + name + ".sha256": 128 for name in PUBLISHED_CHECKSUMS}}


def fetch_metadata(url: str) -> bytes:
    allowed = allowed_endpoints()
    require(url in allowed, "Unreviewed network destination; no artifact or asset downloads")
    limit = allowed[url]
    request = Request(url, headers={"User-Agent": "DarkLinePhone-SDK-Provenance/1", "Accept-Encoding": "identity"})
    with build_opener(NoRedirect).open(request, timeout=15) as response:
        require(response.status == 200 and response.geturl() == url, "Unexpected HTTP response")
        require(response.headers.get("Content-Encoding", "identity").lower() == "identity", "Compressed response refused")
        declared = response.headers.get("Content-Length")
        if declared is not None:
            require(0 <= int(declared) <= limit, "Oversized metadata")
        result = response.read(limit + 1)
        require(len(result) <= limit, "Oversized metadata")
        return result


def online_audit(manifest: dict, fetch: Callable[[str], bytes] = fetch_metadata) -> dict:
    links = validate_manifest(manifest)
    media_paths = validate_tree(parse_json(fetch(TREE_URL)), links)
    for path, sha in REVIEWED.items():
        data = fetch(RAW_BASE + quote(path, safe="/"))
        require(len(data) <= MAX_TEXT and b"\x00" not in data and git_blob_hash(data) == sha,
                "Reviewed source metadata content differs")
        text = data.decode("utf-8")
        if path == ".gitmodules":
            validate_gitmodules(text, links)
    for filename, expected in PUBLISHED_CHECKSUMS.items():
        data = fetch(MAVEN + filename + ".sha256")
        require(len(data) <= 128 and data.decode("ascii").strip() == expected, "Published checksum differs")
    return {"online_metadata_verified": True, "tree_entries": EXPECTED_TREE_ENTRIES,
            "pinned_gitlinks": len(links), "reviewed_text_blobs": len(REVIEWED),
            "media_path_count_metadata_only": media_paths, "published_checksums": len(PUBLISHED_CHECKSUMS)}


def main(argv=None) -> int:
    default = Path(__file__).resolve().parents[2] / "docs" / "linphone-5.5.52-source-manifest.json"
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=default)
    parser.add_argument("--online", action="store_true", help="Read only pinned upstream metadata endpoints")
    args = parser.parse_args(argv)
    try:
        with args.manifest.open("rb") as source:
            content = source.read(MAX_TEXT + 1)
        require(len(content) <= MAX_TEXT, "Oversized local manifest")
        manifest = parse_json(content)
        links = validate_manifest(manifest)
        report = {"upstream_commit": COMMIT, "offline_manifest_verified": True,
                  "online_metadata_verified": False, "pinned_gitlinks": len(links),
                  "source_package_complete": False, "binary_hash_verified_here": False,
                  "public_release_approved": False}
        if args.online:
            report.update(online_audit(manifest))
        print(json.dumps(report, sort_keys=True))
        return 0
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError) as error:
        print("SDK provenance audit failed: " + str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
