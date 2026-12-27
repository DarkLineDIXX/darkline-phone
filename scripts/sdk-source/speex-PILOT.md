# Pinned Speex codec + DSP pilot

Vendor gitlink: [Speex vendor tree](https://gitlab.linphone.org/BC/public/external/speex/-/tree/52f01d5a680efd0433df5e130997f01e1976939a), exact commit `52f01d5a680efd0433df5e130997f01e1976939a` from the SDK 5.5.52 source manifest. The complete vendor Git tree was enumerated via four exact commit pages (100, 100, 100, 64 entries). The upstream vendor CMake project declares version 1.1.16 and then overrides SPEEX_VERSION to 1.2rc1; this is the pinned vendor fork, not a claim of an unmodified recent Speex release.

## Source scope and license

103 explicitly reviewed regular files, 848681 bytes, verified against the exact tree, Git SHA1 blob framing, byte size, SHA256 and strict UTF-8/no NUL/LFS pointer. Source-only staging is `.source-cache/speex/source/`; manifests are `speex-source-plan.json` and `speex-pilot-provenance.json` in this directory. All 43 C translation units listed by the actual pinned Linux/Android CMake controls, C headers, CMake templates and applicable notices are included. The `test_inline.c` file is only a configure-time compiler feature probe, not a test vector or fixture. The `libspeex/scal.c` file was explicitly accepted despite its regular executable-mode 100755 upstream blob, since the reviewed DSP CMake target compiles it as C; staged text is not executable. `vorbis_psy.h` is unconditionally included by that file, but the unrelated optional Vorbis psychoacoustic implementation is excluded and disabled. Source code tables are codec mathematics, not audio or test data.

`COPYING`: Git blob `de6fbe2c9158bdbaccf76a8c3c1221bfaa0c9244`, SHA256 `671bb5d8fd3c6b05a2e831d90f978ac27965c92bd8ea6d16b3df76e3440c0e9f`. It contains a BSD three-clause-style source and binary redistribution notice. Pin-preserving vendor CMake scripts carry GPL-2.0-or-later headers. Preserve COPYING, AUTHORS, all source notices including Mark Borgerding's KISS FFT notices and Xiphophorus copyright in smallft; incorporate applicable exact notices in eventual binary distribution documentation. No claim of complete distribution license review is made.

Initially selected Git object set 102, expanded by exactly one required source header after CMake compilation showed its unconditional include. Vendor Git protocol v2 advertised filter. An isolated object-only Git repository requested only known approved blob identities by SHA1, using a blob:none filter, no tags, fetch head, checkout or recursive submodules. Enumerated resulting object database and verified that every object was a requested blob, none extra. Selected notices/build controls were also independently retrieved using verified GitLab HEAD/GET metadata and compared to the Git bytes. No media, music, archives, fixtures, test vectors, binaries, or vendor commit/tree object bodies were acquired.

Offline verification or explicit fresh retrieval:

```sh
python3 -B scripts/sdk-source/speex-verify.py
python3 -B scripts/sdk-source/speex-verify.py --verify-cache .source-cache/speex
python3 -B scripts/sdk-source/speex-verify.py --retrieve /tmp/fresh-speex-source
```

## Host build and synthetic smoke

CMake 4.5.1, GCC 14.2.0 Debian, x86_64 Linux. Upstream CMake configure and static builds of both codec and DSP succeeded. The smoke creates only numerical zero PCM and one isolated impulse in memory, validates codec narrowband frame encode/decode, zero/impulse sample-rate conversion, echo cancellation and preprocessing. It writes no media and never plays anything.

```sh
src="$PWD/.source-cache/speex/source"
build="$(mktemp -d)"
cmake -S "$src" -B "$build" -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=OFF -DENABLE_SPEEX_CODEC=ON -DENABLE_SPEEX_DSP=ON \
  -DENABLE_FIXED_POINT=OFF -DENABLE_ARM_NEON_INTRINSICS=OFF \
  -DENABLE_VORBIS_PSY=OFF -DENABLE_BLACKFIN_ASM=OFF -DENABLE_SSE=OFF
cmake --build "$build" --parallel 2
gcc -std=c11 -O2 -I"$src/include" -I"$build" \
  scripts/sdk-source/speex-host-smoke.c \
  "$build/libspeex/libspeex.a" "$build/libspeex/libspeexdsp.a" \
  -lm -o "$build/speex-host-smoke"
"$build/speex-host-smoke"
```

Observed PASS; build digests are recorded in `speex-pilot-provenance.json`. They are not cross-toolchain reproducibility promises. No binaries retained in the project source cache. Android NDK/ABI compilation, full SIP SDK dependency/link configuration, product integration, exact AAR link provenance and complete Corresponding Source still require verification. This pilot alone does not authorize release.
