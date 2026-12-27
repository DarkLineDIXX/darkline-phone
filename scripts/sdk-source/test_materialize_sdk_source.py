import copy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest

import materialize_sdk_source as materialize
import verify_sdk_source as sdk
import test_verify_sdk_source as provenance_tests


class SourceMaterializationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        provenance_tests.SDKProvenanceTest.setUpClass()
        cls.manifest = provenance_tests.SDKProvenanceTest.manifest
        _, cls.tree = provenance_tests.SDKProvenanceTest().tree_fixture()

    def fixture(self):
        tree = copy.deepcopy(self.tree)
        content = b"/* Synthetic source only */\nint number(void) { return 7; }\n"
        path = "liblinphone/src/synthetic.c"
        blob = {"path": path, "mode": "100644", "type": "blob", "sha": sdk.git_blob_hash(content),
                "size": len(content)}
        tree["tree"][-1] = blob
        review = {"schema": 1, "upstream_commit": sdk.COMMIT, "kind": "explicit-reviewed-source-allowlist",
                  "files": [{"path": path, "git_blob_sha": blob["sha"], "reviewed": True,
                             "reason": "Synthetic reviewed C source fixture."}]}
        return tree, review, content

    @staticmethod
    def never_fetch(*args):
        raise AssertionError("Unexpected network request")

    def test_policy_denies_media_unknown_path_binary_and_escape(self):
        denied = [
            "liblinphone/share/ringback.wav", "liblinphone/share/sample.WAV.in",
            "liblinphone/assets/secret.c", "liblinphone/tester/sample.c",
            "external/foo/example.c", "../liblinphone/src/a.c",
            "liblinphone/src/../a.c", "/liblinphone/src/a.c", "liblinphone\\src\\a.c",
            "liblinphone/src/a.ogg.cpp", "liblinphone/src/unknown.bin", "liblinphone/src/private.pem",
            "liblinphone/src/lyrics.txt", "liblinphone/src/image.png",
        ]
        for path in denied:
            with self.subTest(path=path):
                self.assertFalse(materialize.allowed_source_path(path))
        for path in ("liblinphone/src/a.c", "cmake/Options.cmake", "liblinphone/share/rootca.pem", "LICENSE.txt"):
            self.assertTrue(materialize.allowed_source_path(path))

    def test_checked_in_starter_contains_only_prior_reviewed_text(self):
        review = sdk.parse_json((Path(__file__).parent / "reviewed-top-level-starter.json").read_bytes())
        indexed = materialize.checked_tree(self.tree, self.manifest)
        selected = materialize.validate_review(review, indexed)
        self.assertEqual({row["path"]: row["git_blob_sha"] for row in selected}, sdk.REVIEWED)

    def test_oversized_reviewed_blob_rejected_before_network(self):
        tree, review, _ = self.fixture()
        tree["tree"][-1]["size"] = materialize.MAX_FILE + 1
        with self.assertRaises(sdk.AuditFailure):
            materialize.acquire(review, self.manifest, tree, execute=True,
                                fetch_tree=self.never_fetch, fetch_raw=self.never_fetch)

    def test_plan_does_not_approve(self):
        tree, _, _ = self.fixture()
        result = materialize.plan(tree, self.manifest)
        self.assertEqual(result["kind"], "candidate-plan-not-approval")
        self.assertTrue(result["candidates"])
        self.assertTrue(all(row["reviewed"] is False for row in result["candidates"]))
        self.assertFalse(any(row["path"].endswith(".wav") for row in result["candidates"]))

    def test_dry_run_no_network_or_write(self):
        tree, review, _ = self.fixture()
        with tempfile.TemporaryDirectory() as directory:
            destination = Path(directory) / "result"
            report = materialize.acquire(review, self.manifest, tree, destination,
                                         fetch_tree=self.never_fetch, fetch_raw=self.never_fetch)
            self.assertFalse(destination.exists())
            self.assertFalse(report["source_files_materialized"])
            self.assertFalse(report["source_package_complete"])

    def test_unreviewed_and_symlink_rejected_before_transfer(self):
        for transform in (
            lambda tree, review: review["files"][0].update(reviewed=False),
            lambda tree, review: review["files"][0].update(path="excluded/fixture.wav", git_blob_sha="a" * 40),
            lambda tree, review: tree["tree"][-1].update(mode="120000"),
            lambda tree, review: review["files"][0].update(git_blob_sha="a" * 40),
            lambda tree, review: review["files"].append(copy.deepcopy(review["files"][0])),
        ):
            tree, review, _ = self.fixture()
            transform(tree, review)
            with tempfile.TemporaryDirectory() as directory:
                destination = Path(directory) / "result"
                with self.assertRaises(sdk.AuditFailure):
                    materialize.acquire(review, self.manifest, tree, destination, execute=True,
                                        fetch_tree=self.never_fetch, fetch_raw=self.never_fetch)
                self.assertFalse(destination.exists())

    def test_live_tree_drift_blocks_blob_fetch(self):
        tree, review, _ = self.fixture()
        wrong = copy.deepcopy(tree)
        wrong["tree"][-1]["sha"] = "a" * 40
        with tempfile.TemporaryDirectory() as directory:
            destination = Path(directory) / "result"
            with self.assertRaises(sdk.AuditFailure):
                materialize.acquire(review, self.manifest, tree, destination, execute=True,
                                    fetch_tree=lambda: json.dumps(wrong).encode(), fetch_raw=self.never_fetch)
            self.assertFalse(destination.exists())

    def test_materialization_verified_text_only(self):
        tree, review, content = self.fixture()
        seen = []
        with tempfile.TemporaryDirectory() as directory:
            destination = Path(directory) / "result"

            def fetch(entry):
                seen.append(entry["path"])
                return content

            report = materialize.acquire(review, self.manifest, tree, destination, execute=True,
                                         fetch_tree=lambda: json.dumps(tree).encode(), fetch_raw=fetch)
            path = review["files"][0]["path"]
            self.assertEqual(seen, [path])
            self.assertEqual((destination / "source" / path).read_bytes(), content)
            self.assertEqual(json.loads((destination / "provenance.json").read_text()), report)
            self.assertEqual(report["files"][0]["sha256"], hashlib.sha256(content).hexdigest())
            self.assertTrue(report["source_files_materialized"])
            self.assertFalse(report["source_package_complete"])
            self.assertFalse(report["public_release_approved"])

    def test_changed_blob_leaves_no_output(self):
        tree, review, content = self.fixture()
        with tempfile.TemporaryDirectory() as directory:
            destination = Path(directory) / "result"
            with self.assertRaises(sdk.AuditFailure):
                materialize.acquire(review, self.manifest, tree, destination, execute=True,
                                    fetch_tree=lambda: json.dumps(tree).encode(), fetch_raw=lambda _: content + b"!")
            self.assertFalse(destination.exists())
            self.assertEqual(list(Path(directory).iterdir()), [])

    def test_binary_signature_and_lfs_pointer_refused(self):
        for data in (b"RIFFsynthetic", b"PK\x03\x04synthetic", b"some text\x00", b"version https://git-lfs.github.com/spec/v1\n"):
            entry = {"path": "liblinphone/src/a.c", "size": len(data), "git_blob_sha": sdk.git_blob_hash(data)}
            with self.subTest(data=data), self.assertRaises(sdk.AuditFailure):
                materialize.check_text(entry, data)

    @unittest.skipUnless(hasattr(os, "symlink"), "Symlinks unsupported")
    def test_existing_and_symlink_destination_refused_without_fetch(self):
        tree, review, _ = self.fixture()
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            existing = base / "existing"
            existing.mkdir()
            symlink = base / "link"
            symlink.symlink_to(existing, target_is_directory=True)
            for target in (existing, symlink / "child", symlink):
                with self.subTest(target=target), self.assertRaises(sdk.AuditFailure):
                    materialize.acquire(review, self.manifest, tree, target, execute=True,
                                        fetch_tree=self.never_fetch, fetch_raw=self.never_fetch)


if __name__ == "__main__":
    unittest.main()
