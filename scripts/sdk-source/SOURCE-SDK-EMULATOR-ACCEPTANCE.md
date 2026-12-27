# Same-runner source-built SDK emulator acceptance

**Engineering proof, not signed release or physical-device acceptance.**
This candidate adds only helpers and a narrow workflow integration diff.
It deliberately does not overwrite the live all-ABI workflow while optional
audio profile changes are being integrated by a different workstream.

Apply `source-sdk-emulator-workflow.diff` from repository root to
`.github/workflows/sdk-four-abi-engineering.yml`, after the existing source-built
AAR/app release compile/inventory step and before report upload/local binary
cleanup. The diff was verified on base 2fa969f; when merging with other work,
insert the new runtime steps at the unique "Retain text receipts/test reports
only" anchor and the four text-only runtime report paths after the existing
app release runtime dependency report. Keep earlier native/audio work intact.
Also add these three path triggers to `.github/workflows/sdk-source-cache.yml`
so future helper-only edits cause a fresh exact-SHA source-cache/native chain:

    scripts/sdk-source/source-sdk-emulator-acceptance.sh
    scripts/sdk-source/source-sdk-runtime-proof.py
    scripts/sdk-source/test_source_sdk_runtime_proof.py

The source matrix already triggers on the actual workflow path. No new workflow
dispatch, signing, release upload or user-device access is required.

## Actual runtime proof

Once the same-runner all-ABI SDK and source-built application release
compile/lint/tests/unsigned inventory pass, the workflow sequentially uses the
existing verified emulator action configuration (Google APIs x86_64, 3 GiB,
KVM, no snapshots, API29 then API37.2), explicitly different fresh AVD names.
Asterisk is installed the same way as the existing emulator acceptance workflow
and the normal service stopped; existing isolated PBX fixture starts only
loopback, under dedicated synthetic UID with network isolation and cleanup.
No real telephone contacts, carrier calls or external SIP endpoints are used.
The two steps are allowed to collect independent errors; the final gate checks
both actual step outcomes and both exact per-API acceptance results.

`source-sdk-emulator-acceptance.sh 29|37.2` only runs on a verified disposable
emulator, exactly one adb device, serial emulator-*, qemu=1, ranchu/goldfish,
x86_64, expected actual SDK level. API37.2 must report the exact
ro.build.version.sdk_full=37.2 (or missing full property plus sdk_minor=2);
a different observed version fails rather than claiming the requested runtime.
It verifies checkout SHA and local AAR, POM, both sidecar digests, source proof,
derived chain and earlier app release proof. It sets:
- ORG_GRADLE_PROJECT_darklineSdkRepo to exact local Maven root
- ORG_GRADLE_PROJECT_darklineSdkAarSha256 to audited four-ABI AAR digest
- ORG_GRADLE_PROJECT_darklineRequireSourceSdk=true

These environment project properties are inherited by every nested Gradle
invocation in existing acceptance scripts, including actual SIP
connectedDebugAndroidTest. Settings already rejects missing or wrong AAR hash
and suppresses the vendor repository in source mode. No vendor fallback.
Debug and AndroidTest runtime dependency graphs must contain no vendor Linphone,
Firebase or Google Play services group; debug runtime must select the exact
local coordinate. Fresh local debug and instrumentation APKs are built, hashed
and checked; the test APK is not uploaded. Debug APK must contain all exact SDK
native entries for all four target ABIs and byte-identical runtime assets.
AAR JNI source hashes are reverified; debug APK JNI bytes must match or, if
AGP stripping changed bytes, retained ELF build ID, machine, class and
dependency inventory must match. Both individual APK hashes and exact AAR hash
are rechecked after the suites, and both APIs must test identical debug/app
test APK bytes. Build ID matching is linkage evidence, not byte equality or
a formal reproducibility proof where AGP stripped symbols.

The actual existing `scripts/emulator-acceptance.sh` runs baseline Android
instrumentation, explicit app install/visible UI/default-dialer and call
screening role verification, synthetic UI variants, durable backup restart
recovery, and actual SIP loopback instrumentation. The SIP fixture uses a
local PBX and synthesized 997 Hz non-music test signal; test verifies digest
registration, outgoing/incoming calls, recording begins/finalizes, encrypted
recording archive and actual remote fixture signal, plus stale-call-token
behavior. It does not pretend optional echo/noise/AAudio quality is accepted
merely because this suite passes.

Per-API reports are kept under engineering-reports/runtime/29 and /37.2.
The helper preserves only ordinary logs, XML, JSON, txt from fixed synthetic
test-report directories; it records synthetic UI screenshot hashes but does
not upload PNGs or audio. It never uploads APK/AAR/native archives; all binaries
remain on one runner and the existing final cleanup removes them.
The final `source-sdk-emulator-acceptance.json` is generated only when both
real same-source/same-AAR acceptance proofs pass, including baseline actual test
count, three suite status values, exact SDK/app/test APK hashes and evidence
collection success. It explicitly marks **debug x86_64 emulator runtime only**;
physical devices, signed release runtime, all other native ABIs at runtime,
carrier SIM recording, optional audio quality and final corresponding-source
release approval remain separate unverified gates.

## Validation

The proof helper is deliberately read-only with respect to input APK/AAR
binaries and operated only on synthetic fixture bytes in local unit tests.
Three synthetic tests passed: runtime graph exclusion, local Maven and source
chain hash binding including mutation, and debug APK native/asset inventory
including wrong-ABI/tampered asset/nonmatching ELF build-ID rejection.
The narrow patch applied exactly with fuzz=0 against the specified workflow
base; YAML/Bash/embedded Python syntax passed. Real emulator CI has not run
against this candidate, and must be observed before claiming acceptance.

The exact full source SDK release compile/inventory milestone and this
runtime gate should be recorded as distinct engineering proofs. The signing
workflow must later check the actual accepted SDK/source/runtime evidence,
not infer it from a merely green vendor-based emulator job.

Primary reference for Android full SDK property semantics:
https://android.googlesource.com/superprojects/androidx/+/ce32ad549fa2b038236f64012287117a8b10f45e .
The existing emulator action input descriptions are defined at
https://github.com/ReactiveCircus/android-emulator-runner/blob/v2/action.yml .
