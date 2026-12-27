# Exact reviewed external-source supplement lock

The source-built SDK engineering archive does not prove the legal source
correspondence of resolved JVM/native third-party artifacts. This lock is an
input transport/identity verification mechanism, **not** an approval record.

Before stable release, a responsible reviewer records the independently
reviewed `docs/RELEASE-SOURCE-SUPPLEMENT-LOCK.json` and pins its exact SHA-256
as `source_supplement_lock_sha256` in the separate final release approval.
No sample approved lock, secret, or source approval is provided.

The gate checks the lock against the exact selected external dependency
signature **before fetching**. On the stable runner it also recomputes the
actual runtime signature from the same-run AAR/APK reports and requires
equality. It materializes a fresh `release-approval/docs/source-supplement`
directory; no source supplement must be committed to main, no opaque archives,
binaries or media are archived in the final source package. The lock itself,
the complete final inventory, original text notices and source files are
included in the deterministic corresponding-source tarball.

## Lock fields

- `schema`: `darkline-release-source-supplement-lock-v1`.
- `app_commit`: exact immutable source revision, not the separate approval commit.
- `runtime_signature_sha256`: SHA256 of reviewed `RELEASE-RUNTIME-SIGNATURE.json`
  (schema v2); must bind exact approved external artifact byte identities.
- `artifact_bindings`: object keyed by each external artifact ID in the
  resolved signature. **Every** selected external artifact must appear exactly
  once. Each contains `coordinate`, `binary_sha256`, `binary_size` (actual
  selected counterpart in that signature), and nonempty unique `source_ids`
  referring to real reviewed source inputs. Shared upstream families can be
  referenced by multiple artifacts. A mere inline claim is not a source.
  Dependency source classifiers must be audited for correspondence; a
  versioned sources.jar without build inputs/notices is not sufficient.
- `inputs`: list whose rows have unique `id` (ASCII alphanumeric,
  dot, underscore, hyphen), and one of:
  - `kind: zip`: **already fully inspected official source-only** Maven
    `-sources.jar`, exact `url`, `transport_size`, `transport_sha256`,
    every regular file in `members` (not directory entries).
    Each member has exact archive-relative `path`, decoded `size`,
    `sha256`, final relative `target`, and optional mode 420 (0644) or
    493 (0755). Explicitly reviewed text omissions may have
    target=null and `omission_reason`; all regular entries must still be
    listed and verified, and any binary/media/secret/unreviewed member fails.
    Do not include whole archives previously found to contain opaque or
    media payloads. Use exact reviewed individual upstream text files instead.
  - `kind: text`: immutable official raw GitHub text URL with exact commit,
    `transport_size`, `transport_sha256`, final relative `target`,
    decoded `size`, `sha256`, optional mode and `git_blob_sha1`.
  - `kind: gitiles-text`: immutable official Gitiles 40-hex commit and
    `?format=TEXT`, final relative target, exact decoded size/SHA256 and
    `git_blob_sha1`. If raw Base64 transport size/SHA256 was also reviewed,
    include both; otherwise decoded identity is mandatory and the encoded
    wire is bounded tightly by Base64 length. This avoids falsely assuming
    an unobserved HTTP transfer hash or line ending.
  - `kind: inline-text`: independently reviewed receipt/build note,
    `target`, UTF-8 `text`, exact size/SHA256, optional mode. No URL.

The intended URL allowlist is official Maven Central sources and Google
Maven sources, immutable Gitiles source/notice paths, and immutable raw
GitHub commit source/notice paths; exact locked bytes only. No credentials,
private keys, unsafe/unknown suffixes, archive expansion path traversal,
symbolic links, duplicates, encrypted members, redirects, unknown files
or fallback repositories. A source-only JAR is used only as transport after
its exact archive contents have already been reviewed. No downloaded JAR
is retained. The exact reviewed AndroidX graphics-path linker version script (85 bytes, SHA256 bc338abd36eeb27059572903ad167cf4231a36ca92be4eae3574501aa83f0d8c) is the only supplement .map exception; all other map paths fail closed. For upstream native source (e.g. AndroidX graphics-path) and
generated metadata (e.g. libphonenumber), include the exact production code,
generator/build inputs and license notices instead of an incomplete JVM
source classifier/opaque data package.

Check metadata before network:

    python3 -B scripts/materialize-release-supplement.py --check-lock \
      --lock /path/to/review-docs/RELEASE-SOURCE-SUPPLEMENT-LOCK.json \
      --signature /path/to/review-docs/RELEASE-RUNTIME-SIGNATURE.json --commit SOURCE_SHA

Materialize only after actual reviewed engineering/runtime reports:

    python3 -B scripts/materialize-release-supplement.py \
      --lock /path/to/review-docs/RELEASE-SOURCE-SUPPLEMENT-LOCK.json \
      --signature /path/to/review-docs/RELEASE-RUNTIME-SIGNATURE.json \
      --commit SOURCE_SHA --reports /path/to/engineering-reports \
      --output /path/to/review-docs/source-supplement

The final source inventory preflight must include the exact materialized
supplement rows and separately reviewed complete `THIRD_PARTY_NOTICES.txt`.
The gate compares their actual hashes and the deterministic source bundle
SHA to the later independent approval. Clean archive rebuilding,
source correspondence, native wrapper/codec/model rights, installation
information and full notices remain **human-review obligations**, not inferred
by transport matching. The engineering candidate may stay incomplete.
