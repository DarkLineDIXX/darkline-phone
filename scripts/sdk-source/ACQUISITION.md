# Single-repository reviewed source acquisition

This is a limited implementation of the first source preparation stage. It
does not clone, checkout, download archives, follow Git LFS, resolve any gitlink,
build or publish. No media is fetched. All paths/commits are pinned to the top-level
Linphone SDK commit in the existing provenance manifest; later submodule support
requires separate exact metadata and review.

Run offline tests:

    python3 -B -m unittest discover -s scripts/sdk-source -p 'test_*.py'

If explicitly needed on a networked runner, retrieve only exact Git-tree
metadata (stdout redirection is the caller's choice), then inspect a candidate
plan. This touches no upstream blobs:

    python3 -B scripts/sdk-source/materialize_sdk_source.py fetch-tree > sdk-tree.json
    python3 -B scripts/sdk-source/materialize_sdk_source.py plan --tree sdk-tree.json > sdk-candidates.json

The plan distinguishes text/source candidates from ineligible entries and
marks every candidate "reviewed": false. It is not executable approval.
After independent provenance/rights review of each required specific path and
blob, create a separate JSON file with schema 1, kind
"explicit-reviewed-source-allowlist", upstream_commit equal to the pinned
commit, and a files list. Each entry is exactly {path, git_blob_sha, reviewed,
reason}; reviewed must be true, reason must be specific. No blanket approval,
prefix-match approval or automatic approve-all operation is provided. The
checked-in starter file lists only the ten text/control files independently
pinned and reviewed by the existing provenance gate, not the native build inputs.

Dry run (no network and no directory creation):

    python3 -B scripts/sdk-source/materialize_sdk_source.py acquire --tree sdk-tree.json --review scripts/sdk-source/reviewed-top-level-starter.json

Only after that report passes, run explicit acquisition if appropriate:

    python3 -B scripts/sdk-source/materialize_sdk_source.py acquire --tree sdk-tree.json --review scripts/sdk-source/reviewed-top-level-starter.json --destination sdk-reviewed-batch --execute

Execution re-verifies the live exact commit tree before reading any selected
blob; every request is generated from reviewed regular file metadata. It refuses
unknown path classes, media/archives including disguised suffixes, symlinks,
gitlinks, unknown paths, redirects, oversized files, content/hash mismatches,
binary and LFS markers, and writes only UTF-8 reviewed text. Each batch is bounded
to 300 files and 32 MiB total, each file 2 MiB. The destination must be fresh
and its parent already exist without symlinks. Final provenance.json is the
completion marker. It lists per-file Git blob SHA and SHA-256. No permission or
copyright clearance is inferred by a plausible extension alone; independent
review is required. An output missing its completion marker is incomplete.
Source completeness and public release approval remain false in every report.

Do not run a whole-repo checkout or try to approve denied assets to make a
build succeed. Some required scripts/templates may need a further deliberate
allowlist review; future build patches, nested submodule resolution,
component notices and build reproducibility remain separate gates.
