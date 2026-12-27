# Opus codec: exact generic host build pilot

Pinned Linphone vendor gitlink:
[external/opus](https://gitlab.linphone.org/BC/public/external/opus/-/tree/f86ad14bbbe9644efee876ebb73a5931b25c4627),
commit `f86ad14bbbe9644efee876ebb73a5931b25c4627`, matching Linphone
SDK 5.5.52 source manifest. Vendor tree enumerated completely: 100 + 100 +
100 + 100 + 28 = **428 objects/entries**. The exact vendor `COPYING` permits
source and binary redistribution with modified BSD terms, retention of the
copyright, terms and disclaimer, and no endorsement. Its SHA-256 is
`8338ce8d922bb4416ce3dd1e5680173332435e3f0755007ac7801ccd674fe682`.
`LICENSE_PLEASE_READ.txt` and AUTHORS also retained. Preserve the referenced
IETF royalty-free patent declarations, which are not replaced by a copyright
license; this is not patent/legal clearance or a full distribution package.

## Acquisition result

The explicit scope is the generic floating-point (no SIMD/architecture-specific)
production codec host target, selected from the exact opus/celt/silk source and
header lists. **221** regular 100644 text files: 136 production translation
units, 64 headers, 18 build controls, and 3 notices. Total 2,219,994 bytes.
`opus-reviewed.json` records every path, mode, Git blob SHA-1, SHA-256 and size.
Nineteen initial controls/notices (51,603 bytes) were retrieved with GitLab API
HEAD/GET identity comparison. The remaining exact 202 requested SHA-1 blobs
were acquired via vendor protocol v2 with advertised filter support in an
isolated bare object store (no checkout/ref fetch). `cat-file --batch-all-objects`
confirmed the set was exactly 202 blobs, 2,168,391 bytes, no other objects.
Each decoded text body was verified against Git blob hash, its size and UTF-8,
and SHA-256 recorded. No media, music, test vectors, fixtures, demos, repository
archive or LFS objects were requested or downloaded. No binary build outputs
are retained in the source cache. Exact source-only cache and its provenance
are under `.source-cache/opus`. Audit confirmed 221/221, also under Python -O.

Reproduction (fresh cache or validated existing cache):

```sh
python3 -B scripts/sdk-source/opus-pilot.py                 # offline allowlist
python3 -B scripts/sdk-source/opus-pilot.py --retrieve-git /tmp/new-opus
# Alternative slower API, HEAD + GET:
python3 -B scripts/sdk-source/opus-pilot.py --retrieve /tmp/new-opus
python3 -B scripts/sdk-source/opus-pilot.py --audit /tmp/new-opus
python3 -B scripts/sdk-source/opus-pilot.py --build /tmp/new-opus /tmp/new-opus-host-build
```

The actual direct C99/O2/PIC static build succeeded under GCC 14.2.0 (Debian)
and GNU ar 2.44. The original smoke test encodes and decodes twenty 20 ms
48 kHz mono frames of a generated 440 Hz diagnostic tone, verifies frame
length and decoded energy and exercises loss concealment. Samples/packets
remain in memory only. It exited 0, **Opus host smoke PASS
(libopus 1.3.1-pinned-host-pilot)**. Direct archive SHA256:
`f586bca604a6d8c3edcd0e2854f2a366f2ac97e1dd9d9c2b2cf5eb42390b5ac3`;
smoke executable SHA256:
`9bdc3801f1bc2785603292a982bda354e4dda47d649e5d968dd8d8d9845e52af`.

The actual vendor CMake configure/build also passed, using CMake 4.5.1 with
programs/custom modes/SIMD disabled, floating-point static library. Vendor
CMake reports fallback package version 1.3.1, library version 0.8.0. This
configuration does not need upstream tests or fixture retrieval.

```sh
src=/tmp/new-opus/source
build=/tmp/new-opus-cmake
cmake -S "$src" -B "$build" -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=OFF -DOPUS_BUILD_PROGRAMS=OFF \
  -DOPUS_FIXED_POINT=OFF -DOPUS_CUSTOM_MODES=OFF \
  -DOPUS_X86_MAY_HAVE_SSE=OFF -DOPUS_X86_MAY_HAVE_SSE2=OFF \
  -DOPUS_X86_MAY_HAVE_SSE4_1=OFF -DOPUS_X86_MAY_HAVE_AVX=OFF \
  -DOPUS_X86_PRESUME_SSE=OFF -DOPUS_X86_PRESUME_SSE2=OFF \
  -DOPUS_X86_PRESUME_SSE4_1=OFF -DOPUS_X86_PRESUME_AVX=OFF
cmake --build "$build" --parallel 3
cc -std=c99 -O2 -I"$src/include" scripts/sdk-source/opus-host-smoke.c \
  "$build/libopus.a" -lm -o "$build/opus-host-smoke"
"$build/opus-host-smoke"
```

Observed CMake smoke output: **Opus host smoke PASS (libopus 1.3.1)**.
Archive SHA256 `65cf8df85739933dc222ba3e9d9c258c2e60156c18e83e80ab075a3383d457f2`,
smoke executable SHA256
`af55c7b4224d97925ec9f0a20792400210e08bc1e9c157f336d9e004cb01f836`.
These host artifacts are not distributed; output hashes are observations, not
guarantees across toolchains. CMake emitted the expected no-Git-repo fallback
diagnostic and upstream GCC 14 stringop-overread warnings in SILK float
wrappers, plus potential stringop-overflow warnings in decode_indices.c.
No upstream code was modified; warnings require separate triage and
sanitizer/architecture testing before production qualification.

## Remaining gates

No Android ABI, architecture-specific acceleration, exact Linphone AAR link
configuration, source package completeness, integration, patent clearance,
or publication approval has been established. This is a verified generic
host build only, not evidence that the installed AAR was built from these
inputs. Fixed point, NEON/SSE, CPU dispatch and other configurations require
their own reviewed exact source coverage. No upstream audio/vector assets or
unreviewed dependencies may be pulled merely to make another build pass.
