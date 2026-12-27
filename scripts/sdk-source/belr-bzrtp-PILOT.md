# Belr + BZRTP pinned source-only acquisition

**Reconstruction after cloud reset:** the official mirror metadata and every
reviewed Git blob were reacquired and reverified. Historical native build
results below are retained from observed commands and digests; their raw build
logs/binaries were lost. They have not been rerun after reset. The source-only
verification and exact SHA256 values have been rerun and are current.

Pinned Linphone SDK 5.5.52 top-level commit
`40a0da77344ad3a25e2d71dd72154239ba4cb4fe`; complete official GitHub mirror
recursive tree of 6633 entries, not truncated. Both components are regular
subtrees of this monorepo. 44 reviewed regular source/build/notice paths totaling
732943 bytes, 43 unique exact Git blobs. Belr: 23 files, 181659 bytes.
BZRTP: 21 files, 551284 bytes. GitLab protocol v2 advertises blob filtering.
Isolated fetch requested only the reviewed SHA1s, never a ref, commit, checkout,
recursive submodule or archive. Resulting object inventory exactly matched
43 approved blobs; every file matches Git tree mode, size, Git-framed SHA1,
SHA256 and strict text verification.

Source manifests: `belr-bzrtp-source-plan.json` and
`belr-bzrtp-pilot-provenance.json`. Source-only staging:
`.source-cache/belr/source/`, `.source-cache/bzrtp/source/`.
Original bytes, including CRLF, preserved. Both component LICENSE.txt GPL v3
(blob `810fce6e9bf2aa10265b85614db5ac65941ecf81`, SHA256
`1b3782ccad7b8614100cda30d3faf42fc39f2e97932908c543005053b654ca68`).
Production source headers include GPL v3-or-later; CMake controls GPL
v2-or-later. Preserve applicable exact per-file notices. Complete SDK license
and corresponding source distribution remain separate gates.

Belr: CMake 3.22+, C++17, BCToolbox >=5.3.0, five exact library translation
units, public/internal headers and CMake templates. All three host tool .cc
files are required by its ENABLE_TOOLS=ON target. No example grammar/test
data or binary .blr/.belr grammar acquired. BZRTP: CMake 3.22+, C/C++17,
BCToolbox >=5.3.0, SQLite3 for default ZIDCACHE, optional PQ engine OFF.
Five C and one C++ target files, including PGP SAS word dictionary source.
No tests/crypto vectors/sample database/media acquired.

Offline dry-run and verified-cache check:
```sh
python3 -B scripts/sdk-source/belr-bzrtp-verify.py
python3 -B scripts/sdk-source/belr-bzrtp-verify.py --verify-cache .source-cache
```

Explicit online fresh retrieval:
```sh
python3 -B scripts/sdk-source/belr-bzrtp-verify.py --retrieve /tmp/fresh-belr-bzrtp
```
The retrieval script revalidates exact official metadata and checks filtered
Git protocol advertisement and full downloaded object set. Cache verifier
rejects missing, extra and mutated files; pre-reset synthetic negative tests
for those three cases passed.

## Historical actual host evidence and reproduction

CMake 4.5.1/GCC 14.2.0 Linux x86_64. Initial strict configure failed because
the pinned BCToolbox generated static config unconditionally requested BCUnit
although tester not built. Root separately reviewed the derived host-only
package-config fix (guard BCUnit on tests component, propagate actual OpenSSL),
rebuilt and installed BCToolbox with OpenSSL (not Android backend). Exact
vendor source cache remained unchanged. Subsequent Belr original CMake
Release static build and install passed, compiled all five library units
and all three host tools. Synthetic ABNF parser smoke validated full valid
token, invalid token, and trailing bytes not fully consumed: PASS.
Observed pre-reset hashes in provenance JSON, not newly reproduced after reset.

Set `cmake_bin` to CMake 4.5.1 or compatible, `prefix` to an independently
verified static BCToolbox host install with its real dependencies, `cache`
to verified source cache, `build` to a fresh host build directory (all
absolute paths). Build/install Belr and use the actual compiler:

```sh
set -euo pipefail
"$cmake_bin" -S "$cache/belr/source" -B "$build/belr" \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_PREFIX_PATH="$prefix" \
  -DCMAKE_INSTALL_PREFIX="$prefix" -DBUILD_SHARED_LIBS=OFF \
  -DENABLE_TOOLS=ON -DENABLE_UNIT_TESTS=OFF -DENABLE_PACKAGE_SOURCE=OFF
"$cmake_bin" --build "$build/belr" --parallel 2
"$cmake_bin" --install "$build/belr"
g++ -std=c++17 -O2 -DBELR_STATIC -I"$prefix/include" \
  scripts/sdk-source/belr-host-smoke.cpp "$prefix/lib/libbelr.a" \
  "$prefix/lib/libbctoolbox.a" -lrt -ldl -lssl -lcrypto -pthread \
  -o "$build/belr/belr-host-smoke"
"$build/belr/belr-host-smoke"
```

For a production grammar explicitly approved as plain source text, run
`"$prefix/bin/belr-compiler" "$verified_text_rule" "$derived_output"` in a
derived build directory and compare the generated Git blob hash against
pinned metadata (`git hash-object --no-filters "$derived_output"`).
Never fetch or substitute the upstream binary grammar itself. Screening
agent reported both Belle-SIP generated hashes matched the pinned tree
before reset; exact spellings/hashes were in that agent's separate work and
are not reconstructed here. SIP agent was also given identitygrammar.txt
exact blob `eb4a0a1e5558a5750150c66dfd10de608c563415`, mode 100644, 456 bytes,
for liblinphone's authorized text grammar build; it is intentionally outside
this exact 44-file Belr/BZRTP library+tool batch.

### BZRTP diagnostic only

The prior exact pinned SQLite3 3.46.0 source was built static at -O2.
Unmodified pinned BZRTP CMake config succeeded with ZID cache ON and
PQ crypto OFF. **Strict GCC14 build failed** with stringop-overflow promoted
to error in packetParser.c lines 396, 400, 404, 408, 412 around Hello
algorithm arrays of seven items. Counts are explicitly clamped to 7 and
message length checked before the loops, suggesting an optimizer diagnostic;
runtime boundary safety has not been independently ruled out. The warning
was retained (not suppressed) and demoted to nonfatal only for a host
diagnostic. All six actual production units compiled and installed; synthetic
context and in-memory SQLite lifecycle smoke PASS, including cache setup,
.invalid URIs, local Hello hash kept in memory, supported hash count, MTU
and cleanup. No actual handshake, encrypted calls, parser sanitizer/boundary
test, Android build or security claim.

After verifying SQLite's pinned source with the separately reviewed
sqlite3-pilot manifest, diagnostic reproduction:

```sh
set -euo pipefail
"$cmake_bin" -S "$cache/sqlite3/source" -B "$build/sqlite3" \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
  -DCMAKE_C_FLAGS_RELEASE="-O2 -DNDEBUG"
"$cmake_bin" --build "$build/sqlite3" --parallel 2
"$cmake_bin" -S "$cache/bzrtp/source" -B "$build/bzrtp" \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_PREFIX_PATH="$prefix" \
  -DCMAKE_INSTALL_PREFIX="$prefix" -DBUILD_SHARED_LIBS=OFF \
  -DENABLE_UNIT_TESTS=OFF -DENABLE_DOC=OFF -DENABLE_PACKAGE_SOURCE=OFF \
  -DENABLE_PQCRYPTO=OFF -DENABLE_ZIDCACHE=ON \
  -DSQLite3_INCLUDE_DIR="$cache/sqlite3/source" \
  -DSQLite3_LIBRARY="$build/sqlite3/libsqlite3.a" \
  -DCMAKE_C_FLAGS=-Wno-error=stringop-overflow
"$cmake_bin" --build "$build/bzrtp" --parallel 2 2>&1 | tee "$build/bzrtp/host-warning-build.log"
"$cmake_bin" --install "$build/bzrtp"
gcc -std=c11 -O2 -DBZRTP_STATIC -I"$prefix/include" \
  -I"$cache/sqlite3/source" -c scripts/sdk-source/bzrtp-host-smoke.c \
  -o "$build/bzrtp/bzrtp-host-smoke.o"
g++ "$build/bzrtp/bzrtp-host-smoke.o" "$prefix/lib/libbzrtp.a" \
  "$prefix/lib/libbctoolbox.a" "$build/sqlite3/libsqlite3.a" \
  -lrt -ldl -lssl -lcrypto -pthread -lm -o "$build/bzrtp/bzrtp-host-smoke"
"$build/bzrtp/bzrtp-host-smoke"
```

Do not carry the warning demotion into Android/release builds. Verify
strict Android NDK/ABI, intended MbedTLS/Decaf backend and parser boundary
sanitizer separately. Host artifacts not public release evidence.
