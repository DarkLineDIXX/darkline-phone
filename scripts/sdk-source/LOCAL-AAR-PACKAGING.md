# Source-built local AAR packaging — engineering gate

This is a candidate pipeline, not a completed AAR, APK, or release-source approval.
It uses only locally generated native install outputs and reviewed SDK sources.
The current ARM64 native CI still has to finish the complete SDK; no missing
JNI library, Java wrapper, grammar or ABI may be substituted with a vendor AAR.

## Required inputs and upstream contract

Pinned Linphone SDK 5.5.52 commit 40a0da77344ad3a25e2d71dd72154239ba4cb4fe:
upstream wrappers/java/CMakeLists.txt generates Java and linphone_jni.cc from
Doxygen XML and templates, installing share/linphonej/java and proguard.txt.
Upstream Android/gradle/build.gradle.cmake uses handwritten
mediastreamer2/java/src and liblinphone/wrappers/java/classes, generated
linphonej Java, no-video manifest, JNI libs and assets under org.linphone.core.
The current reviewed native manifests include those handwritten Java source trees
and templates. No external SDK AAR or upstream wrapper JAR is needed.

Build actual per-ABI CMake install trees, each with its CMakeCache.txt and
install_manifest.txt. Keep exact same source assembly and generated grammar
proof. Four ABI names: arm64-v8a, armeabi-v7a, x86 and x86_64. The SDK pilot has
only addressed ARM64 so far; ARMv7-specific fixed-point/assembly and x86 SIMD
production source closure still needs review/build proof. Do not label an
ARM64-only AAR as full ABI or fill missing ABI with a different SDK.

The staging helper prepare-local-aar.py validates exact handwritten Java roots
from darkline-assembly-provenance.json, generated Java/proguard parity across
ABIs, API classes and method presence for SipService, native install manifests,
SDK cache flags, JNI symbols, NDK architecture, 64-bit 16KiB segment alignment,
SONAME and shared library dependency closure. It copies exactly six locally
generated grammars (SIP, SDP, CPIM, ICS, identity, MWI), the reviewed root CA,
and the voice-only XML manifest. It excludes all image/audio/video/cert fixture
assets. Actual NDK libc++_shared is copied only if needed, matching NDK r30.
Generated code and native output receipt must be tied to the same source
assembly and build job; presence alone is not proof of build provenance.

Example (ABI=prefix, ABI=CMake install_manifest, ABI=CMakeCache; actual paths
must be supplied from the real CI). Add --engineering-arm64 only for explicit
one-ABI diagnostic staging, which cannot occupy the full Maven coordinate.

    python3 scripts/sdk-source/prepare-local-aar.py \
      --source sdk-pilot-source --ndk "$ANDROID_NDK_HOME" --output local-aar-stage \
      --install arm64-v8a=sdk-arm64-install --install-manifest arm64-v8a=sdk-arm64-build/install_manifest.txt --build-cache arm64-v8a=sdk-arm64-build/CMakeCache.txt \
      --install armeabi-v7a=sdk-armv7-install --install-manifest armeabi-v7a=sdk-armv7-build/install_manifest.txt --build-cache armeabi-v7a=sdk-armv7-build/CMakeCache.txt \
      --install x86=sdk-x86-install --install-manifest x86=sdk-x86-build/install_manifest.txt --build-cache x86=sdk-x86-build/CMakeCache.txt \
      --install x86_64=sdk-x86_64-install --install-manifest x86_64=sdk-x86_64-build/install_manifest.txt --build-cache x86_64=sdk-x86_64-build/CMakeCache.txt

This creates standalone Android library project using upstream AGP 8.0.0 and
compile SDK 34, JDK17 source compatibility. Upstream wrapper properties specify
Gradle 8.11.1. Obtain an official Gradle distribution separately with verified
SHA256, never a source vendor wrapper jar; separately pin/verify official
Android SDK platform 34 and build tools. Preseed an isolated Gradle user home
with verified Maven dependencies and dependency checksums, then use offline
assembly (no signing, no sdkZip, no Maven publication):

    "$DARKLINE_VERIFIED_GRADLE_EXECUTABLE" --offline --no-daemon \
      -p local-aar-stage assembleRelease

The project has no media source sets. The BuildConfig plugin array is derived
from actual installed plugin names, not fabricated. Preserve consumer ProGuard
rules and JNI bytes without Gradle stripping. Check actual output path under
local-aar-stage/build/outputs/aar and pass it explicitly to verification.

    python3 scripts/sdk-source/verify-local-aar.py \
      --aar local-aar-stage/build/outputs/aar/linphone-sdk-android-dlp-release.aar \
      --stage-provenance local-aar-stage/darkline-aar-stage-provenance.json \
      --proof local-aar-proof.json --local-maven local-sdk-maven

The verifier checks ZIP path safety, exact staged native and asset byte hashes,
ABI inventories, required compiled API classes, no-video manifest and rules.
The optional Maven folder is fresh, local only, uses
com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1, and refuses a one-ABI
AAR. No remote publishing. The generated proof is NOT final corresponding source
and explicitly leaves runtime/release false.

## Link app to exact local artifact

Settings accept optional verified local Maven source SDK mode. Pass the
verified AAR SHA256 and repository path, and explicitly require source SDK:

    ./gradlew --offline --no-daemon \
      -PdarklineSdkRepo="$PWD/local-sdk-maven" \
      -PdarklineSdkAarSha256="<actual verifier aar_sha256>" \
      -PdarklineRequireSourceSdk=true \
      :app:compileReleaseKotlin :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease

In source mode the vendor repository and org.linphone dependency are excluded,
and a requested dependency from org.linphone fails. Existing baseline
engineering builds remain unchanged when no local SDK property supplied. Before
signing workflow changes, require source mode unconditionally and stage exact
approved local Maven repository plus full release-source files; never permit
baseline vendor fallback in signed release CI. Keep native/AAR/App build in
same verified job or controlled handoff with precise source and toolchain
provenance; do not upload incomplete binaries publicly.

Runtime dependency review: upstream uses AndroidX media/core directly in
AudioHelper/CoreService, annotation, commons-compress and optional tombstone
protobuf / Firebase push. This candidate includes media, core, annotation,
commons-compress and protobuf in the local runtime POM: app has SIP push
disabled, Firebase remains compileOnly. Older upstream dependencies are only an
engineering compatibility starting point: review/update security-vulnerable
commons-compress and other versions, verify dependency graph and licenses, and
test absence of Firebase linkage failures before any release. No production
network calls are performed by this staging or verification.

## Remaining acceptance gates

- Actual complete SDK builds and generated JNI wrapper output for all four
  ABIs plus successful packed AAR local checksum/API compile.
- Source mode app compile/lint/tests and emulator/device native load, Android
  Telecom coexistence, SIP register/dial/accept/hold/DTMF/SRTP/TLS peer checks,
  local greeting/answer/recording paths and audio routing. Native output
  architecture and JNI symbols alone are not runtime tests.
- Current engineering configure disables RNNoise, WebRTC AEC/VAD, AAudio,
  DB storage and MKV. Validate noise suppression, echo, audio routing and
  recording feature behavior in final chosen configuration; do not silently
  treat disabled features as implemented just because Java API exists.
- Final signed APK ZIP ABI and native dependency inventory, 16KiB alignment,
  exact SDK digest and complete reviewed corresponding-source/notice package.
  No protected music or unreviewed embedded resource; maintain release gate.

The candidate staging/verification scripts have synthetic negative-case tests
but cannot be validated on actual SDK outputs until native CI produces them.
