# Optional SIP audio: independently gated source-only engineering pilot

Not a public release, not a claim of working phone calls, and not a change to the locked four-ABI baseline. SDK commit `40a0da77344ad3a25e2d71dd72154239ba4cb4fe`. First enable RNNoise alone; assess AAudio and WebRTC separately after it passes. No changes to Android cellular-call audio, no root, no audio capture outside app-owned, user-enabled SIP sessions.

## Source identity and offline staging

The reviewed source cache already contains the AAudio (6 paths), WebRTC (570), and RNNoise (42) production source selections. Keep original component notices, plus the exact upstream WebRTC LICENSE, AUTHORS and PATENTS at the notice pin `ca932cbe20e11eca8f29b48ba4e4967a9c4d556a`; the selected WebRTC sources also include their applicable Ooura/Abseil notices. RNNoise code is the pinned vendor revision `d107462bff3bcda43d8115487959d1e66da905dc`; retain COPYING/AUTHORS.

Two MS2 sources were missing from the base source selection. The independent extension lock/provenance adds exactly:
- `mediastreamer2/src/audiofilters/msnoisesuppressor.c` (7,852 bytes, Git blob `b7879903dfae016f22a1ac37fd54fee07b7cbe09`, AGPL-3.0-or-later source header).
- `mediastreamer2/cmake/FindRNNoise.cmake` (2,310 bytes, Git blob `951d37e83c696781fa9be723feefa6b324d61b31`, GPL-3.0-or-later build-control header).

Exact regular UTF-8 text mode, bytes, Git blob SHA1 and SHA256 independently verified against the official SDK tree. No application/native behavior code has been changed. The model C/H are the pre-existing reviewed generated source pair, 78,003,012 + 926 bytes, pinned model source provenance from `rnnoise-model-plan.json`. Do **not** fetch the model archive or any binary weights, media, samples or fixtures. Missing cache is a blocker, not permission to acquire other artifacts. The upstream RNNoise contributor identified BSD-3-Clause or CC0 licensing for model weights ([upstream statement](https://github.com/xiph/rnnoise/issues/284)); release must still verify that this covers the exact vendor model, preserve all notices, and satisfy the actual corresponding-source and AGPL/GPL obligations across the package. A source-only subset is not a complete release source package.

The exact independent extension lock passes offline structure validation. In a controlled source-only acquisition job, the approved existing explicit-blob materializer can reconstruct just the two missing regular text inputs; place only the resulting component directory in the reviewed cache (no replacement of existing path):

```sh
python -B scripts/sdk-source/materialize-reviewed-lock.py --lock scripts/sdk-source/ms2-rnnoise-extension-lock.json --execute --destination fresh-optional-ms2
mv fresh-optional-ms2/ms2-rnnoise-extension reviewed-source-cache/
python -B scripts/sdk-source/stage-optional-audio.py --cache reviewed-source-cache --features rnnoise --check
python -B scripts/sdk-source/stage-optional-audio.py --cache reviewed-source-cache --features rnnoise --stage sdk-pilot-source
```

The last step requires a baseline source stage already assembled, before configuration and before optional patches; it refuses path overlaps except the two exact pinned SDK-control plugin descriptors, symlinks, changed inventory, unverified pins and binary/opaque payloads. For those descriptors, it keeps byte-identical AAudio control and rewrites only the verified WebRTC build-control derivative, with rollback on failure. It applies the RNNoise offline model patch itself; do not apply it a second time. **Do not** run model acquisition or notice archive scripts as part of this pilot. Existing verified cache only. An independently staged overlay can instead use `--output fresh-overlay`. Local `--check` and `--output` with all three features passed: exactly 625 paths / 83,122,433 bytes, including two exact generated model files and three notice texts; the existing base assembly was not altered. Integrated `--stage` against the four-ABI baseline remains to be run.

The stage marker records source hashes, model/notice provenance, reviewed build-control transformations, replacement CMake args, and explicitly false source-package/public-release gates. Replace the baseline feature flags rather than adding contradictory duplicates. RNNoise only: ENABLE_RNNOISE and BUILD_RNNOISE ON, AAudio and WebRTC AEC/VAD OFF; retain conservative RNN_X86_MAY_HAVE_(SSE/SSE2/SSE4_1/AVX2), RNN_USE_NEON and RNN_MAY_HAVE_NEON OFF for the first Android profile. This does not disable ABI-baseline CPU instructions emitted by the target compiler. CPU and battery feasibility remain measured release requirements.

## Android ISA safety and optional plugin scope

The upstream WebRTC CMake applies -mavx2/-mfma to the whole Android x86 target. That is unsafe for the Android x86 ABI ([official NDK ABI guidance](https://developer.android.com/ndk/guides/abis)). The stage helper accepts exact original CMake SHA256 `af05c38a62ee0cb55862bf0383af8457d62bdd02e6468e1b1332bcf13b722a93` and emits derived SHA256 `a374c34230112fc3ba5fe029656070bf0dc96b28f77c2533be7cea506eabca5a`. Android builds keep the six specialized source objects needed for baseline link references (sinc_resampler_avx2, adaptive_fir_filter_avx2, adaptive_fir_filter_erl_avx2, fft_data_avx2, matched_filter_avx2, vector_math_avx2). Only these receive -mavx2/-mfma/-fno-lto. On Android the compile definition WEBRTC_ENABLE_AVX2 is withheld: exact pinned cpu_features.cc returns false for GetCPUInfo(kAVX2), which gates both AEC3 DetectOptimization and sinc-resampler AVX2 selection. Specialized objects must remain unreachable under that configuration; ARM64 uses its own baseline. This is a source-based analysis, not yet tested machine code.

Fail the Android x86/x86_64 gate if any baseline object uses AVX2/FMA flags, LTO permits cross-inlining from specialized objects, macro-based dispatch becomes available, linked plugins are absent, or a real non-AVX2 target cannot run the audio path. Confirm compile_commands.json and inspect native object ISA / merged-link behavior; run a genuinely non-AVX2 emulator/target, not merely an AVX2 host emulating x86. Host CMake behavior is unchanged. No claim until these are proven.

AAudio is an optional sound-device backend, not noise suppression ([official AAudio API](https://developer.android.com/ndk/guides/audio/aaudio/aaudio)). Vendor plugin has an API-28 floor, compatible with app min29, and a hardware blacklist; test actual selected card and fallback. WebRTC plugin registers acoustic echo cancellation/VAD rather than the RNNoise noise-suppressor filter. Both are shared optional modules in this profile; verify per-ABI module file, init symbol, dynamic load, factory registration, and correct runtime selection. Never equate packaging a module with availability.

## RNNoise signal path and runtime gates

The verified RNNoise source-only CMake transform replaces vendor mixed archive download with exact local C/H pin checks; its derived SHA256 is `39f3497cc26d78422e03b6e20186688b2979e0aa2353b143a8e4544e564b0869`. Verify actual generated code compile and true RNNoise CMake target, not just ENABLE_RNNOISE requested: MS2 can disable it if find_package fails. Direct standalone vendor configuration needs a parent that includes CMakeDependentOption and FeatureSummary (ordinary superproject control). An independent host wrapper can supply these built-in modules without editing vendor source.

Pinned liblinphone coreapi/linphonecore.c defaults software noise suppression OFF even with RNNoise. Verify actual generated Core API for opt-in before next SIP call and explicit availability. Pinned MS2 msnoisesuppressor.c consumes 48kHz mono 480-sample float PCM frames in signed int16 amplitude scale; creates default RNNoise state during preprocessing and can bypass on failed state creation. Presence of a setting alone does not prove filtering. A source inspection also suggests active-call toggle in `mediastreamer2/src/voip/audiostream.c` targets soundread instead of noise_suppressor; report and runtime-test, no unreviewed behavior edit. Do not promise active-call toggling if only next-call opt-in works.

Gates, in order:
1. Actual offline all-required-source configure and build; actual CMake cache, compile commands, native registration, ELF machine/ABI and linkage (no host libraries), each shipped ABI. Verify no hidden download or missing-source fallback.
2. Host numerical test via `rnnoise-synthetic-host-smoke.py --archive <actual host librnnoise.a> --include <verified rnnoise include>`. It generates its own numeric nonmusical inputs in memory only; checks frame size, finite probability/output, silence and stationary-noise energy reduction. A synthetic voiced surrogate is diagnostic only, not intelligibility or actual SIP audio proof.
3. Android instrumentation/isolated authorized SIP endpoint, synthetic numeric nonmusical/noise signal and actual MediaStreamer2 filter registration and capture chain. Check actual start/stop and bypass, far-end received numeric samples only in isolated test, finite output, clipping, noise-energy comparison, resampling/buffering/timing, route/mute. No protected media, no external calls, no recording or upload of user voice. Tests should use app-owned SIP sessions, not cellular audio.
4. Consent-based real SIP voice checks on supported Android29/current hardware, compare far-end intelligibility/noise with explicit suppression off/on; check CPU, battery, latency, echo, speech quality and Bluetooth/wired/headset/speaker transitions. Ensure hardware/software NS are not unintentionally stacked. AAudio real hardware/fallback and WebRTC AEC/VAD tests are separate; first priority RNNoise. Device privacy and user opt-in must hold.

The candidate intentionally makes no assertion of availability, sound quality, live toggle, all-ABI optional build, or full public release.

### Independent host evidence (verified)

A GNU 14.2.0 x86_64 host CMake 4.5.1 Release configure/build succeeded using the exact source-only RNNoise overlay and an ordinary parent CMakeLists.txt:
```cmake
cmake_minimum_required(VERSION 3.22)
project(RNNoiseHostProof LANGUAGES C ASM)
include(CMakeDependentOption)
include(FeatureSummary)
add_subdirectory("<verified-overlay>/external/rnnoise" rnnoise-build)
```
Set CMAKE_EXPORT_COMPILE_COMMANDS=ON and build target rnnoise. Native build compiled all 14 listed production C objects, including the actual generated model C; linked the genuine static librnnoise.a. The independent synthetic host smoke exited 0: noise-only output/input energy **-42.377 dB**, voiced surrogate **-2.382 dB** diagnostic only, plus frame size/silence/finite/probability checks. Host runtime SIMD is not the conservative Android profile; no Android result, actual SIP capture proof, or speech-quality guarantee follows. No host binary enters the Android stage.

### Independent ARM64 native evidence (actual, not runtime)

- RNNoise-only branch run 52101804832 job 161104299341: actual Android NDK r30 ARM64 API21 native build, install and proof succeeded. Exact generated model object, denoise object and MediaStreamer2 noise-suppressor object were compiled and found in actual build output; linked and installed libmediastreamer2.so is AArch64 ELF64 SHA256 cdcae8433439e6f6f587364010dca282a0a81fc144f7cc2b1cf3d0a1226e4c36, includes definitions ms_noise_suppressor_desc/rnnoise_create/rnnoise_process_frame.
- Full optional ARM64 branch retry run 52102219852 job 161105595780: native build/install and proof succeeded, with same RNNoise/MS2 identity plus actual AArch64 ELF64 libmsaaudio.so (API28 compile, exported libmsaaudio_init, SHA256 fae76a47d117d44c542b0521989d5be7542d6da18b642c297cb2aa35a30313eb) and libmswebrtc.so (exported libmswebrtc_init, SHA256 cbd6db3e3275a7d7a52e28eb7acca04fa1a38be843ac195e707209339a33bd72). Installed plugin hashes matched build outputs. Text reports only, no binaries published.
- The new integrated source chain binds 3,074 exact regular Git blob paths (compiled lock SHA256 86171240173d7df5db20d46f0d1cb9e6976b41f769cf05f4a86ad026321905e7) by reusing verified source-only cache run 52098312412 artifact 17972170927 with SHA256 ccfa4a6785f1202b664baf9ce6912c7ba35b9c71ebe1009b3744bde37ebf2af5 and acquiring only two explicit extension blobs. A missing/expired source-only cache is a hard blocker; update the exact reviewed source-only artifact pin after provenance verification, never fetch opaque binary weight archives. New native pilot and four-ABI chain compare the optional source marker, actual native plugin/init proof and installed/AAR hashes; x86 actual compile flags must prove specialized isolation and AVX2 dispatch disabled.

The branch evidence is ARM64-native only. The new four-ABI source-bound chain and actual same-source app SIP runtime must pass before any runtime/quality claim. The public release/legal corresponding-source gate remains closed.
