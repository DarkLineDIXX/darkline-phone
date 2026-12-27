# Reviewed P0 dependency controls and direct ARM64 readiness

**Provenance review only; SDK is not built, complete corresponding source is not delivered, no APK release.** The three exact CMake text blobs were authorized and materialized against the live, untruncated pinned Git tree. The initial raw HTTP acquisition timed out, leaving no partial batch; exact GitHub file-API base64 bytes were verified independently against Git blob hash and size, then materialized through the same acquisition validator. See reviewed-p0-control.json and p0-control-review.json. No archive, media, unknown file or gitlink contents were fetched.

## 1. License and exact control-file evidence

Upstream monorepo commit 40a0da77344ad3a25e2d71dd72154239ba4cb4fe, root AGPLv3. The individual file headers identify:

| Text control | License header | SHA-256 of materialized bytes |
|---|---|---|
| cmake/ExternalDependencies.cmake | GPL-2.0-or-later | 2d55c3bcff05fd771b601041b5cf33a38ef274ba4b59fd633d28b20234a43c4a |
| cmake/BCProjects.cmake | AGPL-3.0-or-later | 4da9fdd4d95750e940a258266edae3a986bd6e6f5bdfb4c972b70f59219e4fd1 |
| bctoolbox/cmake/BCToolboxCMakeUtils.cmake | GPL-2.0-or-later | 9a255bc07f79a17828fa517bb2aef82f3ac050826515839f6891a2d07da434be |

Retain the exact notices. For GPLv2-or-later code, the version-3 option allows the applicable GPLv3 combination with AGPLv3; this is not a full component/license clearance.

## 2. Concrete decisions from reviewed source, not from dependency names

References below are to the exact pinned files. 
- [Options.cmake:216–222](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/Options.cmake#L216-L222): SDK sets ENABLE_SOCI based on DB storage or LIME X3DH; it **forces ENABLE_JSONCPP ON**. Moving JSONCPP into the initial dependency review wave is mandatory for the proposed source build.
- [ExternalDependencies.cmake:43–111](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/ExternalDependencies.cmake#L43-L111): BUILD_DECAF, BUILD_MBEDTLS, BUILD_LIBSRTP2, BUILD_OPUS, BUILD_SPEEX and BUILD_JSONCPP select included source submodules when the corresponding enabled features are ON. BUILD_LIBXML2, BUILD_SQLITE3 and BUILD_ZLIB are **independent default-ON options**. Merely switching off a feature named ENABLE_XML2 / ENABLE_SQLITE / ENABLE_ZLIB does not prove those submodule builds disabled. Keep XML2 and SQLite source build ON in the first conservative configure pilot; Android preset explicitly sets BUILD_ZLIB OFF. Assert this leads only to an existing permitted Android NDK/system dependency if needed, never host fallback; a fully vendored Zlib experiment adds its exact ninth gitlink.
- [ExternalDependencies.cmake:219–246](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/ExternalDependencies.cmake#L219-L246): Autotools setup is gated by BUILD_FFMPEG, BUILD_LIBVPX or BUILD_OPENH264. All are OFF in this voice profile: that glue is not needed at this top-level control branch. Android adds cpufeatures unconditionally; support subdir only for NDK <26 (chosen NDK r30 therefore excludes support). No need to fetch conditional desktop/video build wrappers.
- [ExternalDependencies.cmake:434–648](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/ExternalDependencies.cmake#L434-L648) and [:1018–1160](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/ExternalDependencies.cmake#L1018-L1160) contain external Git-repository paths for FFmpeg and OpenSSL. Force those branches OFF for this profile, and enforce a network-disabled configure/build stage after reviewed dependencies are prepared. Do not rely on feature flags alone to prevent fetching.
- [BCProjects.cmake:34–101](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/BCProjects.cmake#L34-L101) and [:156–252](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/BCProjects.cmake#L156-L252): selected monorepo components are bctoolbox, ortp, bzrtp (retained ZRTP), mediastreamer2, msaaudio, mswebrtc, belr, belle-sip and liblinphone. These are monorepo directories, not gitlinks. Tests, G729, MKV, AMR, SIP video capture, Codec2, Oboe, OpenH264, WASAPI, tunnel, vCard, LIME, example/EKT plugins have independent conditions. The suggested voice pilot explicitly turns them off, but must test WAV playback and recording/noise suppression before declaring feature preservation.
- [CMakeLists.txt:48–57](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/CMakeLists.txt#L48-L57) independently computes version, snapshot/release state and branch when unset. Set all three to avoid implicit Git calls for these top-level values. [BCToolbox utils:65–105](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/bctoolbox/cmake/BCToolboxCMakeUtils.cmake#L65-L105) also creates the component git-version target with BCGitVersion.cmake; [:132–214](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/bctoolbox/cmake/BCToolboxCMakeUtils.cmake#L132-L214) uses Git describe for version/state. Explicit top-level overrides do **not** prove every component works without Git. Next review those component descriptors and BCGitVersion.cmake, or patch deterministic version metadata before build. Do not hydrate upstream blobs to create Git history.

Exact eight first-wave gitlinks in p0-control-review.json: Decaf, JsonCpp, LibXML2, Mbed TLS, Opus, Speex, SQLite3, SRTP. Ninth optional Zlib if system NDK path cannot be validated. Gitlink contents/nested revisions not fetched. SDK-wide transitive/native link closure **still unproved** until configure and link.

## 3. First direct isolated ARM64 configure

After exact review/approval of remaining build control and source files, and offline preparation of all eight first-wave source trees with their nested sources/patches/licenses, use a verified pinned Android r30 toolchain. Keep the candidate generator and acquisition reports separate from a complete corresponding-source claim.

Checklist before configure:
- [ ] Materialize and verify every required regular text/source file, including remaining 21 p0 control candidates and component CMake descriptors; no blanket approval. Reconcile direct include/target references, generated JNI and git-version files. The three reviewed controls alone cannot configure SDK.
- [ ] Independently retrieve/verify nested Git tree metadata, create reviewed source allowlists for each of the selected eight external projects; missing exact revision fails closed. Source provider and nested submodule support still require implementation/review. Compare licenses in full.
- [ ] Pin container digest, NDK/SDK/JDK/CMake/Ninja and package/toolchain provenance; no host library fallback. Configure/build now offline in isolated runner after approved source/toolchain preparation.
- [ ] Apply media exclusion patch: share ENABLE_ASSETS=OFF still installs upstream ringback.wav, so patch empty fallback and do not include any original audio/video in source/packaging; retain approved public CA and SIP grammar data.
- [ ] Assert actual selected cache flags, fail on unexpected CMake targets or unpinned source downloads. Capture CMakeCache, CMake File API codemodel, compile commands, linker maps, selected components and dependencies for the future matching source bundle. Confirm no unexpected GPL/non-free codec or media resources.
- [ ] Verify SIP interoperability, security and WAV record/answerer behavior after an actual native build; no feature claim from configure alone.

Candidate direct native child configure (inherits arm64 preset; this is an isolated experimental profile, not executed):

    cmake --preset=android-arm64 -B build/arm64 -G Ninja \
      -DCMAKE_BUILD_TYPE=Release -DLINPHONESDK_BUILD_TYPE=Default \
      -DCMAKE_INSTALL_PREFIX="$PWD/build/install-arm64" \
      -DLINPHONESDK_VERSION=5.5.52 -DLINPHONESDK_STATE=releases -DLINPHONESDK_BRANCH=darkline-reviewed-source \
      -DCMAKE_EXPORT_COMPILE_COMMANDS=ON \
      -DENABLE_ASSETS=OFF -DENABLE_VIDEO=OFF -DENABLE_CAMERA2=OFF \
      -DENABLE_GPL_THIRD_PARTIES=OFF -DENABLE_NON_FREE_FEATURES=OFF \
      -DENABLE_FFMPEG=OFF -DBUILD_FFMPEG=OFF -DENABLE_OPENH264=OFF -DBUILD_OPENH264=OFF \
      -DENABLE_VPX=OFF -DBUILD_LIBVPX=OFF -DENABLE_AV1=OFF \
      -DENABLE_OPENSSL=OFF -DBUILD_OPENSSL=OFF -DENABLE_TUNNEL=OFF \
      -DENABLE_LDAP=OFF -DENABLE_HIDAPI=OFF -DENABLE_OBOE=OFF -DENABLE_RNNOISE=OFF \
      -DENABLE_AMRNB=OFF -DENABLE_AMRWB=OFF -DENABLE_G729=OFF -DENABLE_G729B_CNG=OFF \
      -DENABLE_BV16=OFF -DENABLE_GSM=OFF -DENABLE_CODEC2=OFF -DENABLE_G726=OFF \
      -DENABLE_PQCRYPTO=OFF -DBUILD_LIBOQS=OFF \
      -DENABLE_UNIT_TESTS=OFF -DENABLE_TESTS_COMPONENT=OFF \
      -DENABLE_ADVANCED_IM=OFF -DENABLE_DB_STORAGE=OFF -DENABLE_LIME_X3DH=OFF \
      -DENABLE_VCARD=OFF -DENABLE_XERCESC=OFF -DENABLE_MKV=OFF -DENABLE_FLEXIAPI=OFF \
      -DENABLE_MBEDTLS=ON -DBUILD_MBEDTLS=ON -DENABLE_SRTP=ON -DBUILD_LIBSRTP2=ON \
      -DENABLE_OPUS=ON -DBUILD_OPUS=ON -DENABLE_SPEEX=ON -DBUILD_SPEEX=ON \
      -DENABLE_DECAF=ON -DBUILD_DECAF=ON -DENABLE_ZRTP=ON \
      -DENABLE_AAUDIO=ON -DENABLE_WEBRTC_AEC=ON -DENABLE_WEBRTC_VAD=ON \
      -DBUILD_JSONCPP=ON -DBUILD_LIBXML2=ON -DBUILD_SQLITE3=ON -DBUILD_ZLIB=OFF

Use cmake --build build/arm64 --target install ONLY after an offline configure
succeeds and actual dependency scope matches. Additional ABI/Gradle packaging
is later. ENABLE_MKV=OFF must not break WAV recording/player; disabled database,
IM and XML-related features need targeted tests so call semantics are not lost.
The proposed profile leaves source LibXML2 and SQLite selected despite feature
reductions, by design: their actual consumers are not yet audited. It avoids
accidentally relying on arbitrary host libs or claiming a minimal closure falsely.

No actual SDK configure command ran during this review; it would fail at
missing unreviewed dependencies. No APK, source archive or media created/published.
