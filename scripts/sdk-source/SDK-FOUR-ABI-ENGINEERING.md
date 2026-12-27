# Engineering build, all four Android ABIs, from reviewed source

This autonomous/manual workflow is an engineering proof, not a release workflow.
Its outputs contain **no APK/AAR/JNI/static library publication**. It requires
the maintained 1.6.1 Opus source integration, successful native ARM64 install
on the same committed source and the already reviewed source-cache workflow.
It activates only after the trusted ARM64 pilot workflow completes successfully
and issues an install attestation for maintained Opus, or via explicit manual dispatch.

## Readiness / dispatch

Integrate this candidate only after the exact Opus 1.6.1 source lock and its
two reviewed build patches, and the provisioning-doc-disabled Java wrapper
fix are in main. Ensure the existing ARM64 pilot uses those same maintained
components and reviewed patch set. Source cache must report
`opus-1.6.1/provenance.json`, and `assemble-locked-native.py` must select only
`opus-1.6.1` for `external/opus`. The candidate preserves the integrated source lock and the existing ARM64
patch loop, adding only a narrow post-install attestation step, and provides a
matching patch helper for all four builds. Both apply the original-gated XML
helper before the Opus integration patch modifies ExternalDependencies.cmake.
The ARM64 pilot may centralize on that helper in a later coordinated change.

The existing source-cache workflow starts the ARM64 pilot. Only after actual
install success, on a maintained Opus source receipt, the native workflow runs
`attest-native-install.py`. It invokes the same real ARM64-only local AAR staging
verifier (ELF/JNI, generated Java, manifests, CA/grammar, source checkout and
install paths) in a temporary directory. It then creates the success-only
`reviewed-arm64-install-attestation` artifact containing the marker, SHA256/size
receipts, source/grammar proof, exact CMake cache/install manifest/native log,
and stage proof JSON — no binaries. Earlier baseline source or skipped/incomplete
pilot has no eligible marker. Diagnostic log artifacts stay separate.

The all-ABI workflow triggers automatically on a successful ARM64 pilot from
trusted same repo/main, with an optional manual dispatch requiring native run ID
and optionally a source-cache run ID to cross-check. The small first gate job
checks native workflow/event, repo, branch, success, exact run ID and attempt,
and eligibility of the success-only artifact. If absent on an automatic run,
it prints a skip reason and the expensive all-ABI build job never starts; a
manual run without marker fails. It hashes and validates each attested report,
ARM64 install/staging proof and the maintained Opus source selection. It trusts
**the source-cache run ID and checked-out full SHA recorded by the native
attestation**, not the native workflow's own head SHA (which GitHub can set to
later default-branch HEAD for workflow_run). The original source-cache workflow
metadata must confirm that exact SHA and same trusted repo/main, and that SHA
must be an ancestor of current main. The native run ID/attempt guards against
stale marker artifacts from reruns. The next single build runner checks out the
attested original source SHA, retrieves the exact source cache and same marker,
rechecks their hashes, and compares reconstructed assembly/grammar receipts
byte-for-byte to those attested by ARM64. The workflow never relies on a
merely green/skipped pilot. No separate manual approval is required to run
these engineering tests.

One hosted build runner (after the small read-only prerequisite gate job) builds all ABIs serially from the same immutable reviewed
source tree, separate CMake build directories and install prefixes. No matrix
artifact exchange across public GitHub Actions jobs: authenticated users can
potentially download those artifacts. One NDK/Doxygen/Python toolchain and one
host grammar-generation pass per engineering run, no automatic repeat. Completed
ABI object trees are removed after copying their exact CMakeCache, install
manifest and logs, leaving the install outputs needed by the AAR verifier.
On the first configure/build/source-verification failure the workflow stops
rather than publishing a partial result; its retained reports identify the blocker.

## ABI/native configuration

`configure-android-abi.sh ABI SOURCE_DIR BUILD_DIR INSTALL_DIR` maps four current
Android ABIs to the exact pinned upstream Linphone SDK presets:
- arm64-v8a → android-arm64
- armeabi-v7a → android-armv7
- x86 → android-x86
- x86_64 → android-x86_64

The Android NDK r30 30.0.16248370 is checked using the existing exact official
ZIP SHA1 and `source.properties`; NDK `meta/abis.json` must list all four.
Upstream ARMv7 preset uses the old "armeabi-v7a with NEON" alias that Android
NDK's legacy toolchain normalizes; no new unsupported ABI is introduced.
Native API21 matches the working SDK baseline toolchain; app and AAR minimum
API29 remains unchanged. C++ shared NDK runtime and normal canonical NDK ABI
ISA defaults are retained; no blanket new optional instruction-set requirements
on x86/x86_64. Official references:
- https://developer.android.com/ndk/guides/abis
- https://developer.android.com/ndk/guides/cmake
- https://developer.android.com/ndk/downloads
- https://android.googlesource.com/toolchain/prebuilts/ndk/r30/+/refs/heads/androidx-lifecycle-release/build/cmake/android-legacy.toolchain.cmake

Release CMake mode, Java wrapper, non-video/no-assets and media features
follow the current ARM64 pilot. This is not an audio-complete product.
Maintained Opus1.6.1 uses fixed-point and float API support (the latter is
required by existing mediastreamer calls), hardening ON; tests, custom modes,
DRED/OSCE/deep PLC and demo/programs OFF. Use generic `OPUS_DISABLE_INTRINSICS=ON`
for the first all-ABI engineering baseline. This avoids imposing optional
SIMD or compiling uncertain extra ARMv7/x86 paths. It can use more CPU than
the optimized implementation; ARM64 NEON/other compatible runtime-tested
optimizations should be benchmarked after the generic build passes. Do not
take a generic host Opus smoke as Android voice quality or real-time proof.

After all patches and grammar generation, the source inventory records every
regular staged file's SHA256 and size; symlinks, unexpected files and mutation
are rejected. After every ABI install it rechecks this exact snapshot. Upstream
CMake-generated files should live in the per-ABI build tree, not contaminate
shared source. If evidence shows an intentional generator writes approved files
into the source, isolate true per-ABI source copies and adjust source-receipt
binding explicitly; do not suppress the check or permit unexplained edits.

## Actual local AAR and application engineering proof

The existing `prepare-local-aar.py` takes the four real install prefixes,
install manifests and CMake caches. It validates SDK options, exact installation
prefix and source checkout, ELF classes/machines, 64-bit LOAD alignment, JNI
exports and dependency closure with actual NDK readelf, verified grammars/CA,
generated Java rules/API/parity, and plugin inventories.
`verify-local-aar.py` checks the actual Gradle AAR ZIP against that staged proof,
with all four ABIs mandatory and no fallback to any vendor Maven AAR. The
new workflow builds actual AAR in a standalone AGP9.5.3/Gradle9.6.0 library
project using the existing verified Android SDK and wrapper. It resolves the
official Java/Android dependency graph, then repeats offline. No signing,
local-only Maven coordinate, explicit app `-PdarklineRequireSourceSdk=true`
and exact verified AAR SHA256. App release compile/unit tests/lint/unsigned
assembly all must pass; the unsigned engineering APK stays on that runner.
A final app ZIP inventory asserts all native SDK entries per ABI and excludes
bundled media. This is metadata verification only, not runtime execution or
bit-identical APK/JNI bytes after AGP stripping. The retention step uploads
explicit JSON receipts, build text logs, CMake caches and install manifests,
test result XML and lint report XML only. Local AAR/native/APK binaries are
deleted at end. Source receipt and post-patch inventory, build-control hashes,
per-ABI stage proof, exact AAR proof and app inventory are bound through
`sdk-derived-chain.json`. No receipt claims source package completeness or
runtime/release approval.

Release signing/publication remains separate and blocked on final review,
audited corresponding source + notices, exact verified dependencies and
runtime device tests. A four-ABI compile proof does not establish that SIP
calls work on any physical device. Later acceptance must prove native load,
local test endpoint SIP registration/dial/answer/hold/DTMF, media SRTP/TLS,
audio routing, recording/answer greeting where supported and Telecom coexistence.

## Additional audio feature graduation (not silently enabled)

User requires echo and noise control. Current baseline leaves
`ENABLE_AAUDIO=OFF`, `ENABLE_WEBRTC_AEC=OFF`, `ENABLE_WEBRTC_VAD=OFF`,
`ENABLE_RNNOISE=OFF`. The AAR may expose related API even if implementation
is unavailable; never mark the setting as functionally accepted just from
Java method presence.

Separate source-only components exist in source cache but are not yet in
the baseline native assembly mapping:
- **MSAAudio**: staged reviewed 6 files; upstream CMake defines plugin target
  msaaudio, links aaudio and Mediastreamer2, adjusts native build target to
  API28 deliberately. Add only reviewed `msaaudio` source to assembly,
  opt in `ENABLE_AAUDIO=ON` as a separate ARM64 run, verify actual plugin
  install under lib/mediastreamer/plugins and API-level dependencies.
  App minimum API29 allows this plugin, but verify speaker, earpiece and
  Bluetooth fallback; never assume improved noise suppression from AAudio.
- **WebRTC AEC/VAD**: 570 reviewed production source files and separately
  acquired upstream legal notices; upstream BCProjects passes
  ENABLE_WEBRTC_AEC/VAD to plugin options ENABLE_AEC/VAD and registers
  libmswebrtc_init with corresponding filters. Add exactly reviewed
  `mswebrtc`, confirm source lists and actual ARM64/ARMv7/x86/x86_64
  NEON/SSE feature gates (no unreviewed SIMD inputs or forced ISA), verify
  both filter registrations and plugin dependency closure with real SDK.
- **RNNoise**: 42 reviewed production source files, plus exact separately
  verified generated C model source/header under
  `reviewed-source-cache/rnnoise/model-source/src/rnnoise_data.c` and
  `rnnoise_data.h`. Their `model-provenance.json` is separate from the
  main source receipt. Materialize only the two verified C/H files with
  explicit path/size/hash, preserve model license and provenance; do not
  copy model archive, opaque .pth weights, alternate model, tests or media.
  Review CMake to disable any external model fetch in offline build and use
  exact local files. Add reviewed `rnnoise` source, enable BUILD_RNNOISE and
  ENABLE_RNNOISE for a separate ARM64 run; Mediastreamer2 may silently force
  ENABLE_RNNOISE OFF if find_package fails, so gate actual CMake cache,
  compiled symbols/filter registration and effective media configuration.

After each optional feature builds on ARM64, test with deterministic locally
generated non-music test speech/noise or actual consented test speech, and
controlled loopback/echo, no user data or external real contacts.
Measure echo attenuation, noise suppression without clipping speech, VAD
behavior, audio-route switching, latency/CPU under simultaneous SIP traffic,
and compare on supported Android 10+ devices (including 32-bit if supported).
Only enable defaults after runtime tests; then run the complete all-ABI
engineering workflow against the new validated configuration. Keep source,
license manifests and AAR proof aligned. No final release until user-required
voice functionality is actually verified or visibly documented as unsupported.
