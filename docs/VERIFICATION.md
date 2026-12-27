# Verification record (development)

These are verified results for specific source revisions, not a declaration of release readiness. Later changes require their own CI and device validation.

| Date (UTC) | Revision / run | Evidence | Outcome |
|---|---|---|---|
| 2026-12-27 | `7b7a2476d1935a3630b99aecaaaec7d9e42f62db`, [Android verification](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52075397890) | Gradle Android 37.2 build, debug APK, instrumentation APK, JVM suite, Lint | Passed; 59/59 JVM tests. |
| 2026-12-27 | same revision, [API 37.2 emulator](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52075724473) | Installation, initial activity, 3 Android instrumentation tests, actual system roles and UI smoke | Passed; no physical SIM, audio or Bluetooth verification. |
| 2026-12-27 | same revision, [API 29 emulator](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52075724473) | Installation and 3 Android instrumentation tests | 3/3 passed; shell role assignment timed out after 5 seconds, so overall smoke failed. Bounded role-confirmation retry is under verification. |

| 2026-12-27 | `e128f17a186605d2f3f7335c55fab82ec39ee448`, [CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52076488085) | Bounded role-smoke retry and isolated SIP instrumentation fixture compile, full CI | Passed; emulator/SIP integration not yet established by this CI. |

The subsequent isolated SIP loopback harness is development test code. It must report an actual passing instrumentation result, not a skipped test; it does not replace a physical-device/real-carrier test. A valid signed release additionally requires backup recovery and media/credential tests, dependency licensing, packaging, and all other applicable acceptance criteria in SPEC-RU.md / RELEASE-READINESS.md. No public 1.0 APK is published yet.

### Integrated archive, recovery and package checks
- `e128f17a186605d2f3f7335c55fab82ec39ee448`, [emulator run](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52076615536): API 29 and API 37.2 both passed the ordinary instrumentation, startup and system-role verification. The separate SIP test was blocked before Android test execution by the Asterisk fixture's missing packaged Stasis documentation. It is not a SIP pass.
- `1ec75b56baf65d102b48bd8348d8b046b74edf3f`, [CI run](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52077107454): 79 JVM tests, zero failures/skips, successful build, Android Lint and APK metadata/assets scan. This is not physical-device or SIP end-to-end acceptance.
- `bba071157101de04755aa206dddb2345d716202f`: isolated Asterisk fixture repair; new CI is pending.
- The supplier's exact native corresponding source, build inputs and third-party notices remain a release stop-condition; see LICENSE-RELEASE.md.

### 27 December: functional and visual acceptance
- `f37d631fe16f22dbafbbaca5f0fad43324f1ebbb`, [Android build](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52079081856): 94 JVM tests, 0 failures or skips, Lint and debug package scan successful.
- `c45db27c3438f1964c5c8b6407a1a0bff38bc079`, [Android 10/17.2](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52079470385): 13 ordinary instrumentation passes per platform, no failures; 3 intentionally gated SIP/restart tests per platform not claimed as passes. Separate restart instrumentation was not installed after the baseline runner removed it.
- `1df541f4a660c196bf0efdefb2c32907ac982632`, [CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52081082440) passed; [independent emulator acceptance](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52081270858) verified real durable journal recovery across force-stop and separate process on both Android versions. Android 17.2 synthetic contact/T9/day/night/compact UI tests and screenshots passed. API 29 day UI passed; night-mode fixture did not switch the system mode, so its full UI acceptance remains open. SIP test remains open: API 29 established local SIP and received actual RTP; recorder file validation reported truncated WAV; API 37.2 had a fixture-side SIGPIPE. No physical SIM or production carrier test claimed. No public APK.
- `8dde2d2565d799ae828c463356be19622b2b5bc7`, [CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52082981322) green. [Separate Android acceptance](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52083244645): both Android 10 and 17.2 **passed the explicitly enabled SIP loopback test** `digestRegistrationOutgoingAndIncomingCallsWithRemoteTone` (real digest registration, incoming/outgoing local-Asterisk calls, remote RTP tone recovered from authenticated encrypted recording); both passed process restart backup. UI is still open: its newly stricter answering-machine accessibility-node assertion failed on both API levels before the remaining assertions. No physical carrier test or final source-licensed APK claim.

### Source-built SDK integration and signing configuration — 27 December 2026

The vendor-AAR findings above remain historical evidence for their own builds. Later revision `dfc568f69dd6a2a2261558453c9dbe0f492287b0`, [CI 52123827344](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344): both gate and assemble jobs passed. Reviewed source validation, offline builds for **arm64-v8a, armeabi-v7a, x86, x86_64**, actual local AAR assembly, source/build receipt binding and app compilation/tests against that exact AAR (no vendor repository) passed. Actual source-built SDK emulator acceptance on **API 29 and API 37.2** passed UI, isolated SIP and encrypted backup/restart checks.

The same engineering run captured 110 resolved graph components, 73 unique dependency artifact files, 74 artifact observations and 40 native APK entries in the unsigned APK. It constructed and reopened a verified source-only engineering archive (not an approved release Corresponding Source or THIRD_PARTY_NOTICES package). Engineering binaries and the local Maven repository were deleted by the workflow.

[Signing configuration check 52126341020](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52126341020) succeeded without disclosure of secrets, verifying configured signing inputs and the expected public certificate. It did not sign an APK, publish a release or test installed updates.

**Still open:** license/source completeness and notices approval, verification of the signed APK on the release revision, installed update acceptance, and documented physical handset limitations. No public 1.0 APK has been published.
