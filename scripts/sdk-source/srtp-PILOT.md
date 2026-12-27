# SRTP 2.7.0 – pinned production source and host acceptance

The Linphone SDK 5.5.52 manifest pins the [vendor SRTP source](https://gitlab.linphone.org/BC/public/external/srtp/-/tree/930ec54bf0c5b63b7e319d8551028af897127f8c) at 930ec54bf0c5b63b7e319d8551028af897127f8c. Its exact CMake control declares libsrtp2 2.7.0. CMakeLists.txt Git blob: aeff13206f5a80764631166d7387e23e7012172f; SHA256: 15c1b13a7744ea3338178d70d8f8719174d6f2a9946db2b61c3e22400841dce8.

Exact LICENSE: BSD-3-Clause, Cisco Systems 2001–2017. Git blob af0a2ac312708a0f9d15aa68472e6863de0156ff; SHA256 8e19d42a1eec9561f3f347253ddf2e385c55f392f025bb0fd41b88dbf38db5ae (1614 bytes). Retain the original license and per-file notices, including Cisco 2013–2021 notices in the four production self-test sources and the Dolby Laboratories 2022 notice in include/stream_list_priv.h, with any distribution.

## Scoped acquisition

The exact vendor GitLab API trees were inspected by scope: root 31 entries, cmake 7, crypto 64, include 5, srtp 1. This is not a full recursive vendor checkout. The fixed allowlist covers the internal-crypto CMake build and relevant public/private headers; alternate crypto backends are listed separately as metadata only. The four crypto/cipher/cipher_test_cases.{c,h} and crypto/hash/auth_test_cases.{c,h} files are required production library source even with test apps disabled. They are ordinary BSD-licensed cryptographic self-test source, not audio files or upstream external test fixtures.

The isolated Git repository advertised protocol v2 filter capability. A fetch with --no-tags --no-write-fetch-head --no-recurse-submodules --filter=blob:none explicitly requested only the 50 approved Git blob SHA1s. Object enumeration exactly matched the 50 requested IDs, all blob type. Each extracted byte sequence independently matched the expected Git blob hash; SHA256 and byte size were recorded. All files were UTF-8 regular text without NUL or LFS pointer and mode 100644 in the scoped pinned tree. LICENSE and CMake controls were independently verified against exact vendor HTTP HEAD and GET metadata and content SHA256.

Materialized: 50 files, 612,021 bytes. No fuzzer corpus, external test application, external fixture, archive or media body was acquired. Source-only staging: .source-cache/srtp/source; provenance: .source-cache/srtp/provenance.json. Durable digest records: srtp-source-plan.json and srtp-source-provenance.json.

The fixed-path HTTP alternative verifies live scoped tree, HEAD/GET identity and content and refuses an existing output directory. Dry-run and retrieval:

    python scripts/sdk-source/srtp-source-pilot.py
    python scripts/sdk-source/srtp-source-pilot.py --retrieve /tmp/reviewed-srtp

## Actual host build

Linux x86_64, GCC 14.2.0, CMake 4.5.1. A direct C99 build compiled all 18 production C units with host-probed configuration and passed the original synthetic smoke. Independent upstream CMake configuration and build also passed using default warnings-as-errors and no upstream test applications:

    src=.source-cache/srtp/source
    build=/tmp/srtp-cmake-new
    cmake -S "$src" -B "$build" -DCMAKE_BUILD_TYPE=Release \
      -DLIBSRTP_TEST_APPS=OFF -DBUILD_SHARED_LIBS=OFF \
      -DENABLE_OPENSSL=OFF -DENABLE_MBEDTLS=OFF -DENABLE_NSS=OFF
    cmake --build "$build"
    cc -std=gnu99 -O2 -I "$src/include" scripts/sdk-source/srtp-host-smoke.c "$build/libsrtp2.a" -o "$build/srtp-host-smoke"
    "$build/srtp-host-smoke"

Both builds reported **libSRTP libsrtp2 2.7.0 host protected packet/authentication/replay smoke PASS**. The smoke constructs an original local synthetic RTP-shaped byte packet; verifies encryption, rejection of a deliberately changed authentication tag, valid packet round-trip and replay rejection. No network connection, audio input, or media. Independent build-output digests and host evidence: srtp-host-build-report.json. These digests are observations, not cross-toolchain reproducibility guarantees. No binaries packed in source staging.

## Limits

Only the internal crypto backend and host static library are verified. The vendor Android backend selection (including requirements for AES-GCM and external crypto), cross-ABI compilation, SDK link, exact Maven AAR reproducibility, complete corresponding source and publication readiness remain unverified. This pilot is not release-source clearance.

