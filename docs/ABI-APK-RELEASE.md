# Standalone ABI APKs (1.1.0 onward)

Android 1.1.0 (version code 2) keeps the application ID `com.darkline.phone` and its existing release signing certificate. Public releases consist of exactly four standalone, complete APKs (not installer splits, and not a universal APK):

- `DarkLine-Phone-arm64-v8a.apk` for 64-bit ARM
- `DarkLine-Phone-armeabi-v7a.apk` for 32-bit ARM
- `DarkLine-Phone-x86.apk` for 32-bit x86
- `DarkLine-Phone-x86_64.apk` for 64-bit x86

Build the four ABI-specific unsigned release APKs using `./gradlew :app:assembleRelease -PdarklineSplitApks=true` with the existing audited source-built SDK properties. Only these four standalone outputs are release candidates. The default unsplit APK is retained for internal test/acceptance workflows, never as a public 1.1+ asset. All four APKs carry the same version code and name for this GitHub distribution. Sign using the existing permanently configured release certificate, never a different key.

The release gate must verify exactly one expected native ABI per APK, package ID, version name/code, same signature, official source SDK inventory and aligned native loading, exact SHA-256, and the 220 MiB per-file updater bound. Per-ABI SHA-256 text and release inventory must name the exact public assets; no alias or universal APK should be published.

The 1.0 updater recognizes only a generic APK filename. To upgrade to 1.1, download the correct 1.1 architecture manually and open it with Android's installer without uninstalling 1.0, keeping the same signing identity and existing data. From 1.1, the built-in updater selects the first exact ABI-compatible standalone asset in Android's `Build.SUPPORTED_ABIS` order. It will not select a universal, incompatible, ambiguous, over-limit, mismatched-version, wrong-signature, or mismatched-native-inventory APK. A fresh hash and package inspection precede launching Android's installer.

Physical-device validation, signed 1.0→1.1 in-place upgrade and actual ABI-aware higher-version installer acceptance are separate release checks, not implied by merely building or running JVM tests.
