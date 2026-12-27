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

This creates a standalone Android library project aligned with the app: AGP
9.5.3, Gradle 9.6.0, compile SDK 37.2, minimum API 29, and Java 17 source
compatibility. AGP 9.5 documents Gradle 9.6.0 and JDK 17 as the minimum;
project CI uses JDK 21. The existing project wrapper pins the official Gradle
9.6.0 distribution SHA256 (see gradle/wrapper/gradle-wrapper.properties);
never use the vendor wrapper jar. Verify Android SDK platform 37.2 and build
tools 36.0.0 by the exact checks already used in Android verification CI. Preseed an isolated Gradle user home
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
disabled, Firebase and Google Play services base remain compileOnly. Pinned stable upstream versions as reviewed on 2026-12-27 are Commons Compress
1.28.0, AndroidX annotation 1.11.0, core 1.20.0 and media 1.8.0,
protobuf-javalite 4.37.1, and compile-only Firebase Messaging 26.0.1 plus Google
Play services base 18.11.1. Verify the
resolved dependency graph, licenses and byte checksums; test absence of Firebase linkage failures before release. The observed full four-ABI
engineering run 52099008311 reached verified real native AAR staging, then the
Java compiler reported only three errors, all the missing GoogleApiAvailability
class in FirebasePushHelper. This direct official compileOnly dependency resolves
that missing API without shipping Google services or removing upstream code.
The actual official Google Maven artifact was verified against its published
SHA-1 29b1e08811bde7ecd13e351800918a9193df07c6, observed SHA-256
07f3a7cc24ecaed8b59b5f9ee909a7d7ced547984554ef31e84ac6efeb26b3ad,
630,345 bytes. Its actual class-file method descriptors contain the required
public static getInstance() and public isGooglePlayServicesAvailable(Context).
No Java compiler was installed on the local review machine, so the actual Gradle
probe and SDK compilation must be confirmed in CI, not inferred from class metadata.
The exact upstream PushNotificationUtils uses Class.forName on FirebaseApp and
FirebaseMessaging first; if absent it catches ClassNotFoundException and returns
before FirebaseApp.initializeApp or instantiating the optional helper. Google API
presence and gcm_defaultSenderId resource are additional checks. The Android SDK
platform helper may call PushNotificationUtils.init even before application SIP
settings are applied; absence of the compile-only runtime classes is therefore
important. DarkLine disables core/account/remote SIP push. The AAR verifier now
rejects embedded Firebase/GMS implementation classes, local Maven POM excludes
both compileOnly dependencies, and engineering CI checks the actual application's
releaseRuntimeClasspath for Firebase/GMS absence. Device startup/incoming SIP
runtime verification remains required. AndroidX media is superseded by Media3, but
upstream wrapper still uses the old MediaMetadataCompat API; migration requires
source changes and testing. Protobuf Java runtime 4.x supports 3.x generated code
under its major-version compatibility window, but actual tombstone linkage and
parsing still require validation. No external SDK download or vendor fallback. No production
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

The synthetic packaging workflow runs the Python contract tests on push/PR
changes scoped to these files (and on demand), and builds a tiny synthetic Java
library with the actual Gradle template and verified platform/build tools.
It publishes no binaries. The 14 Python tests passed from the candidate source
strings with isolated temporary files and no checkout changes. Synthetic fake
class/ELF bytes only test ZIP and proof checks, not executability. Actual SDK
output checks still await complete native CI; the template Gradle task is not
claimed successful until its CI logs confirm it.

### Primary verification references

- AGP compatibility / 9.5.3: https://developer.android.com/build/releases/agp-9-5-0-release-notes
- Official Apache current stable release: https://commons.apache.org/ ; security fixes: https://commons.apache.org/proper/commons-compress/security.html
- AndroidX annotation/core/media: https://developer.android.com/jetpack/androidx/releases/annotation ; https://developer.android.com/jetpack/androidx/releases/core ; https://developer.android.com/jetpack/androidx/releases/media
- Protobuf v37.1 stable and Java 4.x runtime: https://github.com/protocolbuffers/protobuf/releases/tag/v37.1 ; https://protobuf.dev/support/version-support/ ; https://protobuf.dev/support/cross-version-runtime-guarantee/
- Firebase Android release notes: https://firebase.google.com/support/release-notes/android
- Google Play services base 18.11.1 and GoogleApiAvailability: https://developers.google.com/android/guides/setup ; https://developers.google.com/android/reference/com/google/android/gms/common/GoogleApiAvailability
- Pinned CMake presets, JNI templates, no-video manifest and installation source: https://github.com/BelledonneCommunications/linphone-sdk/tree/40a0da77344ad3a25e2d71dd72154239ba4cb4fe

Exact repository-source review confirmed: native cache assembly receipt stores
path→{size,git_blob_sha,sha256,component}; grammar proof contains two Belle-SIP
and four Liblinphone assets; SDK Android preset sets ENABLE_JAVA_WRAPPER=ON;
upstream source install rules place root CA in share/linphone and grammars in
share/belr/grammars; wrappers/java/CMakeLists.txt installs share/linphonej/java
and proguard.txt; JNI template defines all three checked export names. The
native pilot script explicitly sets Release, Default, SDK 5.5.52, disabled
video/assets/tests. Staging additionally binds the actual cache to the exact
source and install prefix and records SHA256 of both cache and install manifest.
No shader resources are staged by the AAR helper, which includes only exact
source Java/AIDL, generated Java, verified voice-only manifest, JNI, grammars
and root CA. This does not prove any native shader build fix. Verify actual
native cache, generated outputs, and Android Gradle packaging before accepting.
