# SIP SDK provenance checkpoint

Run locally from the repository root:

    python3 -B -m unittest discover -s scripts/sdk-source -p 'test_*.py'
    python3 -B scripts/sdk-source/verify_sdk_source.py

Optional explicit metadata verification (HTTPS, pinned endpoints only):

    python3 -B scripts/sdk-source/verify_sdk_source.py --online

The manual SIP SDK source provenance workflow has no push/schedule trigger and
uses read-only permissions. The optional online job verifies the upstream Git
tree, exact reviewed text blobs, gitlink mappings and published artifact
checksums. It never downloads a binary AAR, archive, audio, media or unreviewed
source blob, nor follows a redirect. It does not upload artifacts.

This checkpoint is not a complete Corresponding Source delivery, does not
compile Linphone, and does not approve APK publication. A clean report is a
precondition for proceeding to a separately reviewed source allowlist for
each native component; see docs/SIP-SOURCE-BUILD.md and docs/LICENSE-RELEASE.md.
