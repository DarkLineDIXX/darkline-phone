# Mbed TLS 3.6.8 – isolated SHA-256 host pilot

SDK gitlink `bd38a8932dd6ffb12d5916e6303115456f3346f1` from the [Linphone vendor fork](https://gitlab.linphone.org/BC/public/external/mbedtls/-/tree/bd38a8932dd6ffb12d5916e6303115456f3346f1). The exact vendor GitLab root, `include/mbedtls`, and `library` directory listings (including paginated library entries) were verified, not the complete repository. The LICENSE text (29,852 bytes, git blob `776ac77eaf5a0da545f95ad7386b9954378fa8ae`, SHA256 `9b405ef4c89342f5eae1dd828882f931747f71001cfba7d114801039b52ad09b`) was independently verified from metadata and decoded bytes before further retrieval. It offers Apache-2.0 OR GPL-2.0-or-later; preserve the complete license and exact copyright/SPDX notices in any eventual source/notice bundle.

21 approved regular source/build/notice files, 294,216 bytes. Each exact file path, commit, blob, size, and SHA256 was verified via GitLab tree / HEAD / GET, decoded content SHA1 + SHA256 and UTF-8 checks. The `threading.h` dependency was added after observing the compiler missing-header diagnostic for `platform_util.c`; its exact pinned tree hash was checked before retrieval. No upstream fixtures, media, archives or unreviewed files acquired. The source/cache layout is `source/`, `provenance.json`; the latter has `files` list and all hashes. `mbedtls-component-cache.py` independently checks file set, no symlinks, byte lengths and both content hashes. Current canonical content manifest SHA256 `da668817fe2588542f22831f1dd521200d51c9c43a298bf5b311a5935d05c3e7`.

## Reproduce source and host test

```sh
python scripts/sdk-source/mbedtls-acquire.py  # offline dry run
python scripts/sdk-source/mbedtls-acquire.py --retrieve /tmp/new-reviewed-mbedtls
python scripts/sdk-source/mbedtls-component-cache.py /tmp/new-reviewed-mbedtls
src=/tmp/new-reviewed-mbedtls/source
build=/tmp/new-reviewed-mbedtls/host-build
mkdir "$build"
for name in sha256 platform_util; do
  cc -std=c11 -O2 -fPIC -I"$src/include" -I"$PWD/scripts/sdk-source" \
    '-DMBEDTLS_CONFIG_FILE="mbedtls-sha256-host-config.h"' \
    -c "$src/library/$name.c" -o "$build/$name.o"
done
ar rcs "$build/libmbedtls_sha256_pilot.a" "$build/sha256.o" "$build/platform_util.o"
cc -std=c11 -O2 -I"$src/include" -I"$PWD/scripts/sdk-source" \
  '-DMBEDTLS_CONFIG_FILE="mbedtls-sha256-host-config.h"' \
  scripts/sdk-source/mbedtls-sha256-host-smoke.c "$build/libmbedtls_sha256_pilot.a" \
  -o "$build/mbedtls_sha256_host_smoke"
"$build/mbedtls_sha256_host_smoke"
```

Actual x86_64 Linux with GCC Debian 14.2.0-19, GNU ar 2.44 compiled both source C files and linked the original synthetic SHA-256 test. Exit 0, `Mbed TLS 3.6.8 SHA-256 host smoke PASS` (standard `abc` digest and equivalent incremental hashing). Archive SHA256 `a4be9eca66c82ae8fc5034a0d6af1a277b9c4179b655ac7dc247d7b0ee5c0afc`, test binary SHA256 `c3719163d8b520197cc25b112c564c22312ca72f501856a23ff215a16c5917dd`. Build metadata in `mbedtls-pilot-provenance.json`; host config intentionally defines only MBEDTLS_SHA256_C, not production TLS.

## Full configure blockers and next step

`framework` is a nested gitlink `ced31491c5ec907a6be533512f19dc1779230ac1`, URL verified from exact `.gitmodules`: `https://github.com/Mbed-TLS/mbedtls-framework`. MbedTLS root `CMakeLists.txt` lines 435–446 requires `framework/CMakeLists.txt` and unconditionally adds framework and `3rdparty`. `3rdparty` contains `everest` and `p256-m` directories, their notices and production code need separate review. A full source-backed MbedTLS build must inspect this nested framework and third-party CMake closure, verify generated files and disable tests/programs explicitly (`ENABLE_TESTING=OFF`, `ENABLE_PROGRAMS=OFF`, `GEN_FILES=OFF` only if exact pre-generated files are sufficient). The batch proves isolated SHA256 only, not full mbedcrypto or TLS, not Android, not a final SDK source package. No release approval or binary publication.
