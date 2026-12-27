import copy
import json
import unittest
from pathlib import Path

import verify_sdk_source as sdk


class SDKProvenanceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = Path(__file__).resolve().parents[2] / "docs" / "linphone-5.5.52-source-manifest.json"
        cls.manifest = sdk.parse_json(path.read_bytes())

    def test_pinned_manifest(self):
        self.assertEqual(len(sdk.validate_manifest(self.manifest)), 31)

    def test_unreviewed_source_asset_rejected(self):
        changed = copy.deepcopy(self.manifest)
        changed["verified_source_files"][0]["path"] = "liblinphone/share/ringback.wav"
        with self.assertRaises(sdk.AuditFailure):
            sdk.validate_manifest(changed)

    def test_unreviewed_network_endpoints_rejected_before_io(self):
        for url in (sdk.RAW_BASE + "liblinphone/share/ringback.wav",
                    sdk.MAVEN + sdk.ARTIFACT + ".aar",
                    sdk.MAVEN + sdk.ARTIFACT + "-sources.jar",
                    "https://not-an-upstream.invalid/"):
            with self.subTest(url=url), self.assertRaises(sdk.AuditFailure):
                sdk.fetch_metadata(url)

    def test_substituted_link_and_checksum_fail(self):
        for field, replacement in (("source_git_url", "https://unreviewed.invalid/repo.git"),
                                   ("commit", "main"),
                                   ("commit", "a" * 40),
                                   ("path", "../outside")):
            changed = copy.deepcopy(self.manifest)
            changed["submodules"][0][field] = replacement
            with self.subTest(field=field), self.assertRaises(sdk.AuditFailure):
                sdk.validate_manifest(changed)
        changed = copy.deepcopy(self.manifest)
        changed["maven"]["artifacts"][0]["vendor_sha256"] = "a" * 64
        with self.assertRaises(sdk.AuditFailure):
            sdk.validate_manifest(changed)

    def test_exact_gitmodules_mapping(self):
        links = sdk.validate_manifest(self.manifest)
        text = "\n".join(f'[submodule "{path}"]\n    path = {path}\n    url = {item["gitmodules_url"]}\n'
                         for path, item in links.items())
        sdk.validate_gitmodules(text, links)
        with self.assertRaises(sdk.AuditFailure):
            sdk.validate_gitmodules(text.replace("https://github.com/google/oboe", "https://unreviewed.invalid/oboe"), links)

    def tree_fixture(self):
        # Metadata only. No real content or network access.
        links = sdk.validate_manifest(self.manifest)
        entries = [{"path": path, "mode": "100644", "type": "blob", "sha": sha, "size": 32}
                   for path, sha in sdk.REVIEWED.items()]
        entries += [{"path": path, "mode": "160000", "type": "commit", "sha": item["commit"]}
                    for path, item in links.items()]
        entries += [{"path": "excluded/fixture.wav", "mode": "100644", "type": "blob", "sha": "a" * 40, "size": 1}]
        entries += [{"path": f"synthetic/{i}.c", "mode": "100644", "type": "blob", "sha": "a" * 40, "size": 1}
                    for i in range(sdk.EXPECTED_TREE_ENTRIES - len(entries))]
        return links, {"sha": sdk.COMMIT, "truncated": False, "tree": entries}

    def test_complete_tree_and_media_metadata_only(self):
        links, tree = self.tree_fixture()
        self.assertEqual(sdk.validate_tree(tree, links), 1)

    def test_tree_fail_closed(self):
        links, tree = self.tree_fixture()
        for mutation in (
            lambda obj: obj.update(truncated=True),
            lambda obj: obj["tree"][0].update(mode="120000"),
            lambda obj: obj["tree"][0].update(sha="a" * 40),
            lambda obj: obj["tree"][-1].update(path=obj["tree"][0]["path"]),
            lambda obj: obj["tree"][len(sdk.REVIEWED)].update(sha="b" * 40),
        ):
            changed = copy.deepcopy(tree)
            mutation(changed)
            with self.assertRaises(sdk.AuditFailure):
                sdk.validate_tree(changed, links)

    def test_wrong_blob_rejected_before_remaining_requests(self):
        _, tree = self.tree_fixture()
        requested = []

        def fake_fetch(url):
            requested.append(url)
            return json.dumps(tree).encode() if url == sdk.TREE_URL else b"not the expected text"

        with self.assertRaises(sdk.AuditFailure):
            sdk.online_audit(self.manifest, fake_fetch)
        self.assertEqual(requested, [sdk.TREE_URL, sdk.RAW_BASE + ".gitmodules"])

    def test_exact_git_blob_implied_header(self):
        self.assertEqual(sdk.git_blob_hash(b""), "e69de29bb2d1d6434b8b29ae775ad8c2e48c5391")

    def test_duplicate_json_fields_rejected(self):
        with self.assertRaises(sdk.AuditFailure):
            sdk.parse_json(b'{"tag":"5.5.52","tag":"changed"}')


if __name__ == "__main__":
    unittest.main()
