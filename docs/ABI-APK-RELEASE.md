# Universal APK distribution (1.1 and subsequent releases)

DarkLine Phone 1.1.0 (version code 2) removes the SIP engine and its native SDK.
The user selected a single lightweight universal standalone APK with the original
application ID, signing certificate and exact update asset name:

- DarkLine-Phone.apk
- DarkLine-Phone.apk.sha256 and SHA256SUMS

Build the complete unsigned release normally with ./gradlew :app:assembleRelease.
Retired source-SIP-SDK and ABI split flags are rejected. The signed file must be
at most 220 MiB (the published 1.0 updater's bound). Actual packaging checks must
verify package ID, version, signature, size, checksum, and native library closure:
either no native code or complete equal library-name coverage for arm64-v8a,
armeabi-v7a, x86 and x86_64. Do not publish another APK alias or architecture split.

The already published 1.0 updater recognizes this exact generic asset name.
Pre-publication, test actual signed over-install on the published 1.0 without
uninstalling or clearing data, wrong-signer rejection and same-version reinstall.
After a genuine stable 1.1 release exists, test the actual 1.0 updater download,
SHA/certificate/version verification and user-confirmed Android installation
against the public release endpoint. A simulated response or an adb install
is not evidence of that live updater flow.

Historical encrypted recording archives, settings and backup-format compatibility
are retained. Existing legacy SIP credentials are never read or used; deletion
is optional and explicit only. No active auto-answering, call recording or SIP
transport is present. Google Meet is an external user-initiated app handoff.
