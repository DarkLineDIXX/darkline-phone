# Exact SQLite vendor-library pilot, SDK 5.5.52

Pinned Gitlink: [Linphone vendor SQLite fork, ceb88c26e1bde0ab02b09d09cbb481d9baeeefc4](https://gitlab.linphone.org/BC/public/external/sqlite3/-/tree/ceb88c26e1bde0ab02b09d09cbb481d9baeeefc4), matching `external/sqlite3` in the SDK source manifest. This is SQLite **3.46.0**, source identifier:

`2024-05-23 13:25:27 96c92aba00c8375bc32fafcdf12429c58bd8aabfcadab6683e35bbb9cdebf19e`

## Exact source review

The pinned vendor repository tree has exactly six regular mode-100644 blobs, no nested gitlinks, symlinks, or external fixtures. The selected Android/library production inputs are:

| Input | Bytes | Git blob SHA-1 |
|---|---:|---|
| CMakeLists.txt | 2,637 | 7a20add2e1947f6ef89d2049d24f854c6a2d4f5a |
| sqlite3.c | 9,089,040 | eaa24a131073ed708f03da967f4cbb3686e10168 |
| sqlite3.h | 644,069 | 57df8dcf2027a7cd058befe10c9a69b368142cb1 |
| sqlite3ext.h | 38,149 | ae0949baf75ae83bb4406ccef85f8d05d2542c07 |

Total **9,773,895 bytes**. Exact SHA-256 and all GitLab object identities are in `sqlite3-pilot-provenance.json`. Metadata of the unused standalone CLI (`shell.c`) and Windows export definition (`sqlite3.def`) was checked, but their bodies were not acquired. They are absent from the selected vendor CMake target.

Verified independently via two transports:

1. Vendor File API HEAD identity and GET metadata/decoded contents, exact pinned commit/path, Git object hash and SHA-256.
2. Git protocol v2 advertised filter; a temporary isolated repository fetched only the four approved explicit blob identifiers (no commit, tree, tag, submodule, clone, checkout, or whole-repository archive). Enumeration proved exactly those four regular file objects and exact sizes. Every byte was rehashed. The temporary object store was discarded.

The two independent source sets and staged copies compared byte-for-byte equal for all four files. Source-only staging resides in `.source-cache/sqlite3/source/`, with sibling `provenance.json`; no host objects, archives or executables included there. Reproduce:

```sh
python scripts/sdk-source/sqlite3-pilot.py # dry run, metadata only
python scripts/sdk-source/sqlite3-pilot.py --retrieve /tmp/new-sqlite3 --transport git-blob
# Or: --transport file-api
```

### Notice / license review

There is **no standalone LICENSE file in this exact six-file vendor tree**. Each original SQLite production C/header file contains the upstream copyright disclaimer/public-domain dedication, and those original headers are retained byte-for-byte. [SQLite's upstream copyright terms](https://www.sqlite.org/copyright.html) explain the core project's public-domain dedication and distinguish potentially licensed build scripts; any jurisdiction-specific public-domain/title questions should be evaluated separately.

Importantly, the **vendor CMakeLists.txt is not labelled public domain**: its original Belledonne Communications copyright header specifies GPL version 2 or any later version. Preserve the exact vendor copyright and notice plus the applicable complete GPL text in the eventual source distribution; it is compatible with the project's GPLv3 selection. Do not collapse the vendor build-control license and SQLite core dedication into one label. No proprietary SQLite extensions were identified in this six-file tree. This audit does not establish extra source obligations or link closure for the rest of the SDK.

## Actual host build

Compiler: Debian GCC 14.2.0-19, x86_64 Linux. Built the exact vendored amalgamation (not the system SQLite shared library), separate object and static library in a temporary build directory. The original `sqlite3-host-smoke.c` exercised version/source-id equality, an in-memory database, prepared bound parameters, commit, rollback, retrieval, unique-constraint rejection and clean close. It printed **SQLite 3.46.0 host smoke PASS** and exited 0.

```sh
src="$PWD/.source-cache/sqlite3/source"
build=$(mktemp -d)
cc -std=gnu11 -O0 -fPIC -I"$src" -c "$src/sqlite3.c" -o "$build/sqlite3.o"
ar rcs "$build/libsqlite3.a" "$build/sqlite3.o"
cc -std=gnu11 -O0 -I"$src" scripts/sdk-source/sqlite3-host-smoke.c "$build/libsqlite3.a" -ldl -pthread -lm -o "$build/sqlite3-smoke"
"$build/sqlite3-smoke"
```

Observed host output SHA-256: library `ea2e437ae4a62443a869b34c1f084a0eff35ae18df1efac7afae690887d897a1`, smoke executable `25b7717820a9d8f82c0dce04233fa2d89fde05dcb0ecf215a2ba876b0a202e36` (host observation only, not cross-toolchain reproducibility guarantees).

## Next build gate

The exact vendor CMake control requires CMake 3.22, C-language target `sqlite3` built from only `sqlite3.c`, links `${CMAKE_DL_LIBS}`, exports its include directory, installs both headers, uses PIC for static builds, and declares Windows-only conditional definitions. No network downloads/FetchContent/test target or external sources in this reviewed control. The next out-of-tree build pilot should use the vendored source with `-DBUILD_SHARED_LIBS=OFF`, matching the SDK external-dependency selection, and assert no host SQLite library fallback:

```sh
cmake -S "$src" -B "$build/cmake" -DBUILD_SHARED_LIBS=OFF -DCMAKE_BUILD_TYPE=Release
cmake --build "$build/cmake"
```

**This CMake configure/build has not been executed.** Android NDK toolchain configuration, all ABIs, SDK integration, native link closure, exact vendor AAR reproduction and complete corresponding source remain unverified. The SQLite release/source-id is the pinned 2024 version, not a claim of latest upstream or a security review.
