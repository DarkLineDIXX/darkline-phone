---
name: darkline-telecom
description: Review and implement DarkLine real-call lifecycle, notifications, screening, proximity, call controls, SMS reply and provider capabilities without platform or privacy bypasses.
---

# DarkLine Telecom safety

Read the project spec and current manifest, default dialer/screening roles, exact service and activity. Define the command's supported states, call generation and identity, and actual user action. Use official APIs: [InCallService](https://developer.android.com/reference/android/telecom/InCallService), [Call](https://developer.android.com/reference/android/telecom/Call), [CallScreeningService.CallResponse](https://developer.android.com/reference/android/telecom/CallScreeningService.CallResponse.Builder), [PowerManager](https://developer.android.com/reference/android/os/PowerManager), [full screen intents](https://developer.android.com/about/versions/14/behavior-changes-14#secure-fsi). Distinguish user-granted role, system permission, actual channel importance, DND state, and actual device/OEM delivery.

## Before edit
1. Enumerate call state transitions, simultaneous calls, role/rebind/old intents, cold start, foreground/background/lockscreen, caller end, route changes, and unsupported hardware.
2. Guard every state-changing command by current exact call ID + permission + appropriate state. Validate PendingIntent both creation and dispatch; use scoped nonexported endpoints and immutable intent when possible. No duplicate or stale effects.
3. Respect Android ringtone/DND/FSI controls. Do not fabricate direct caller capabilities or alter system policy. Treat actual full screen vs heads-up vs notification-only as different observations. Do not inject privacy-sensitive identity to bypass DND. Real masked reject should suppress only erroneous missed notification and preserve blocked call log; ALLOW/SILENCE and genuine missed unaffected.
4. Real earpiece-only audio states may use the platform proximity screen-off lock; release deterministically on every invalidation. Backstop touch gate cancels ongoing gesture, near immediately and far with controlled debounce; never blank video/speaker/headset or simulated calls.
5. Quick reply via current ringing Call.reject(true,text) only if supports response, exact user-visible text and explicit action, no SEND_SMS/READ_SMS, no claim of delivery, no silent fallback. Lock personal links default off, separately opt in; revalidate actual keyguard/recipient in dispatch. Provider call actions only verified actual behaviors; explicit Chat when call unavailable.
6. Review UI and service lifetime; simulator must never call Telecom/SMS, carrier testing only authorized safe test contact, no personal data/logs.

## Verification
Test policy JVM, actual instrumentation on supported endpoints, permission denial, no stale notification/action, independent blocked vs missed, proximity route cleanup, quick replies and contact identity. Actual emulator modem is distinct from TEST UI. Physical test: locked/off/foreground/background, both SIM, DND state, real earpiece near/far x10, speaker/wired/BT, caller end; report unverified OEM behavior. Do not announce stable without evidence.

Reference only, not install: [Google intent security](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-intent-security/SKILL.md), [permission security](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-permissions-security/SKILL.md). Preserve in-repo architecture and no hidden bypass.
