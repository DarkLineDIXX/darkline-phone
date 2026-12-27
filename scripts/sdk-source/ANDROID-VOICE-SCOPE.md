# Android voice-only SDK review seed

This is a metadata-only candidate list, not reviewed source or release approval.
Generate from the exact top-level tree fetched using the existing metadata tool:

    python3 -B scripts/sdk-source/materialize_sdk_source.py fetch-tree | python3 -B scripts/sdk-source/scope_android_voice.py

No source blobs are downloaded by the scope tool. The JSON excludes desktop/iOS,
test fixtures, demo, documentation and audio/video assets. The small number of
license/build-control text files are necessary provenance. Every candidate is
reviewed=false and required_for_build_proven=false, even if previously inspected.

## Priority and proof

- p0_arm64_control: root CMakeLists, preset, direct CMake includes, Android
  arm64/common toolchains, PlatformAndroid's gdbserver and strip configuration.
  **ExternalDependencies.cmake and BCProjects.cmake are the first exact next
  text reviews**: CMakeLists directly includes them for the Default native
  child. Their transitive graph is NOT yet proven. Before fetching other
  candidates, compare their include/add_subdirectory paths to this seed.
- p0_component_descriptors: build descriptions for native portability/SIP/RTP,
  audio, AAudio/WebRTC and retained ZRTP components, not all their source files.
- conditional_external_glue: Find modules and possible Autotools support;
  select only when the reviewed dependency files show actual use.
- p1_android_packaging + p1_generated_java_jni + p1_non_media_runtime:
  later package stage, Java/JNI generator candidates and SIP grammar/TLS data.
  Templates with .mustache/.proto and extensionless gradlew are blocked by the
  current acquisition tool; require narrow review/allowlist changes, not a
  blanket relaxation. Never fetch gradle-wrapper.jar or auto-download media.
  Use verified local Gradle distribution and regenerate wrapper if needed.
- p2_additional_abis: repeat for armv7/x86/x86_64 only after arm64 native
  configure/build succeeds. Exact toolchain configurations differ.

## First pinned dependencies

The first review wave is Mbed TLS, SRTP, Opus, Speex, and Decaf (retain existing
ZRTP/Decaf flags). This follows enabled options, not proven link closure. The
JSON pins the precise source URL and gitlink of each. Nested submodules and
availability of commits must be verified before any source acquisition. No
recursive clone or archive. Default vendor Android preset enables LDAP, so
explicitly set it OFF for the voice-only pilot. JsonCpp and other XML/storage
adapters are conditional: inspect actual CMake target graph; do not assume
their absence. Do not disable security to get a build running.

Conservative initial configure profile (after source review/preparation, not
executed here):

    cmake --preset=android-arm64 -B build/arm64 -G Ninja \
      -DCMAKE_BUILD_TYPE=Release -DLINPHONESDK_BUILD_TYPE=Default \
      -DCMAKE_INSTALL_PREFIX="$PWD/build/install-arm64" \
      -DLINPHONESDK_VERSION=5.5.52 -DCMAKE_EXPORT_COMPILE_COMMANDS=ON \
      -DENABLE_ASSETS=OFF -DENABLE_VIDEO=OFF -DENABLE_LDAP=OFF \
      -DENABLE_GPL_THIRD_PARTIES=OFF -DENABLE_NON_FREE_FEATURES=OFF \
      -DENABLE_G729=OFF -DENABLE_G729B_CNG=OFF -DENABLE_AMRNB=OFF -DENABLE_AMRWB=OFF \
      -DENABLE_BV16=OFF -DENABLE_GSM=OFF -DENABLE_CODEC2=OFF -DENABLE_G726=OFF \
      -DENABLE_HIDAPI=OFF -DENABLE_OBOE=OFF -DENABLE_RNNOISE=OFF \
      -DENABLE_PQCRYPTO=OFF -DENABLE_UNIT_TESTS=OFF -DENABLE_TESTS_COMPONENT=OFF \
      -DENABLE_OPUS=ON -DENABLE_SPEEX=ON -DENABLE_MBEDTLS=ON -DENABLE_SRTP=ON \
      -DENABLE_DECAF=ON -DENABLE_ZRTP=ON -DENABLE_WEBRTC_AEC=ON

If SDK database/XML/IM/MKV remain enabled by this initial profile, their
gitlinks remain conditional until BCProjects/ExternalDependencies are reviewed.
A stricter minimal experiment may set ENABLE_ADVANCED_IM, DB_STORAGE, VCARD,
LIME_X3DH, XERCESC, XML2, ZLIB, SQLITE and MKV OFF **only after confirming actual
dependency flags and testing WAV recording/peer playback plus SIP semantics**.
Doxygen/genwrapper APIs may need generation even if user-facing docs disabled;
do not fetch docs/test/demo directories to mask failures.

Use isolated verified NDK/toolchain; configure first with network disabled and
capture CMake File API codemodel/cache/missing paths. Once closure is complete
and audited, run cmake --build build/arm64 --target install and inventory every
linked component. This direct arm64 build bypasses Gradle while solving native
source provenance. Note GenerateSDK uses IS_RELEASE only for CMake Release:
RelWithDebInfo can assemble/publish both debug and release plus sdkZip.
Later patch packaging to explicit offline assembleRelease, no remote publication
or unnecessary archive. Before asset stage patch share/CMakeLists' OFF fallback
which still selects ringback.wav; keep reviewed CA data and grammars, not
unknown audio. A successful native install alone is not the SDK AAR or the APK.

None of these commands have been executed against SDK sources. This manifest
provides no source package, no media download and no release permission.
