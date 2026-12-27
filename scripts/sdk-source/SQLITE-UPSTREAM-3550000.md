# SQLite 3.55.0 source-only replacement pilot

**Not an Android SDK or release approval.** The native SDK engineering lock
currently stages vendor SQLite 3.46.0 at `external/sqlite3` with three amalgamation
source files and one Belledonne CMake wrapper. This independent candidate preserves
the exact reviewed wrapper but replaces the three amalgamation files with the
official SQLite 3.55.0 production release. It does not touch the shared SDK lock,
assembly mapping, CI workflow or any Git ref.

## Verified source provenance

Official SQLite release 3.55.0 (2026-12-07) identifies the release in
`SQLITE_SOURCE_ID` as
`2026-12-07 14:18:39 c63252be05c68d554991a6c822b67595ea358916c16f2c27d1c611000e56a985`.
The official download table provides the amalgamation archive SHA3-256, and the
release log separately gives the sqlite3.c SHA3-256. Both were verified against
the received bytes, not merely copied from metadata.

- Archive: https://sqlite.org/2026/sqlite-amalgamation-3550000.zip
- Exactly 3,076,745 bytes; SHA3-256
  `d1ae05ff834bde94ce8d795034d3727ea12fae09711b96703539ba580b824214`.
- ZIP inventory exactly one directory and four C/H files. Only sqlite3.c,
  sqlite3.h, sqlite3ext.h were extracted. shell.c is source code, but is not
  needed for the library and was not materialized. No tests, fixtures, media,
  precompiled libraries or other archive types were downloaded or extracted.
- The 3 per-file SHA-256, SHA3-256, byte lengths and computed Git blob IDs are
  locked in `sqlite3-upstream-3550000-lock.json`. Blob IDs are hashes of real
  file bytes, not a representation that upstream SQLite came from the vendor
  Git commit. SQLite release provenance and vendor wrapper provenance are
  deliberately separate.
- Existing vendor CMakeLists.txt was fetched from the exact pinned GitLab
  commit `ceb88c26e1bde0ab02b09d09cbb481d9baeeefc4`, verified against
  previously reviewed 2,637-byte CMake wrapper SHA256
  `696243f072f2ddb7e6601792c1d9eb28c1692f8f8ce6c0f4885dd001b1ce8839`
  and Git blob `7a20add2e1947f6ef89d2049d24f854c6a2d4f5a`.
  
SQLite upstream describes its distributable implementation as dedicated to the
public domain; keep the original dedication comments and identify the upstream
release in the final notices. Some jurisdictions require an additional legal
assessment; this is a source provenance check, not legal advice. The separate
Belledonne CMake wrapper remains GPL-2.0-or-later, including its original
copyright and license notice. Include it and the applicable GPL text in the
final source/notice package. Do not mislabel the whole mixed component as
public domain.

Official primary references:
- https://sqlite.org/download.html
- https://sqlite.org/releaselog/3_55_0.html
- https://sqlite.org/copyright.html

## Reproducible materialization

After the existing source-cache CI has materialized the reviewed vendor wrapper
at reviewed-source-cache/sqlite3/source/CMakeLists.txt, run:

    python3 -B scripts/sdk-source/sqlite3-upstream-3550000.py \
      --download --vendor-cache reviewed-source-cache/sqlite3 \
      --output reviewed-source-cache/sqlite3-upstream

Alternatively supply `--archive /path/to/sqlite-amalgamation-3550000.zip` instead
of --download. Neither mode extracts the shell. The script requires the exact
fixed official HTTPS URL (no redirects), verifies the complete archive hash and
length before opening it, enforces inventory and bounded regular entries, verifies
each extracted file against the pinned receipt, preserves the exact unmodified
vendor wrapper, and atomically materializes a fresh separate folder. Output:

    reviewed-source-cache/sqlite3-upstream/
      provenance.json
      source/
        CMakeLists.txt
        sqlite3.c
        sqlite3.h
        sqlite3ext.h

The exact acquisition script was separately executed in a fresh temporary directory
with --download and the verified vendor wrapper. It succeeded and the resulting
source inventory was exactly the four files above, 10,538,256 bytes total. The
temporary materialized files were removed afterward.

The existing vendor cache remains untouched. To integrate, keep the existing
compiled lock and exact vendor wrapper acquisition, add the separate official
SQLite materialization step to source-cache CI, change only the assembly
layout from `"sqlite3":"external/sqlite3"` to
`"sqlite3-upstream":"external/sqlite3"`, and trigger a fresh reviewed cache +
native pilot. Do not select both as they have conflicting identical target
paths. Add the new script and lock files to path triggers and release
corresponding-source provenance. Root must coordinate these integration edits.
The source receipt contract `files[{path,size,git_blob_sha,sha256}]` matches
assemble-locked-native.py; `source_origins` and official release metadata record
why the computed blob hashes do not reference the original vendor Git tree.
The final source package should archive only files actually built, with the
official release URL/archive SHA3 plus exact per-file hashes and retained vendor
wrapper/license, not the superseded SQLite amalgamation as current source.

## Host verification and CMake compatibility

The exact unchanged wrapper declares CMake 3.22+, adds only sqlite3.c to
target sqlite3, links `CMAKE_DL_LIBS`, adds an install/build include interface,
sets PIC when static, and installs *.h and the same target export. It does not
refer to the removed shell, a SQLite version constant, platform-specific SQLite
generated object, or a separate package archive. The new official amalgamation
meets that unchanged source contract. Windows-specific compiler definitions
remain untouched. The SDK Android pilot currently disables DB storage but
builds SQLite; do not claim application DB features need this replacement or
that updating its SQLite replaces Android framework SQLite. Actual CMake
configure and Android SDK linking must still be validated. The host had GCC
14.2 but no available CMake executable.

The exact 3.55.0 sqlite3.c compiled into a host static archive and linked
to the ordinary local SQL smoke in `sqlite3-upstream-smoke.c`:

    src=reviewed-source-cache/sqlite3-upstream/source
    scratch=$(mktemp -d)
    trap 'rm -rf -- "$scratch"' EXIT
    cc -std=gnu11 -O0 -fPIC -I"$src" -c "$src/sqlite3.c" -o "$scratch/sqlite3.o"
    ar rcs "$scratch/libsqlite3.a" "$scratch/sqlite3.o"
    cc -std=gnu11 -I"$src" scripts/sdk-source/sqlite3-upstream-smoke.c "$scratch/libsqlite3.a" -ldl -pthread -lm -o "$scratch/smoke"
    "$scratch/smoke"

GCC14.2 x86_64 Linux smoke actually **PASS**: version/source-ID parity,
in-memory open, prepared/bound insert, commit/rollback, result count, unique
constraint and close. Static archive digest and smoke binary digest retained
in the lock as historical host evidence; temporary binaries were deleted.
This is not an exploit test, fuzzing result, Android runtime verification,
complete SDK build, or public release.
