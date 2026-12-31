# 1.2.4 candidate — call UX and reliability acceptance

Private engineering candidate only. Base: verified 1.2.3 production source `e9b396c41c039faed0aa1f4ebca5546877eb810f`. No public release, tag or stable approval. No additional broad permissions, system overlays, notification listeners, root, external servers or SMS permissions.

## P0 behavior and acceptance

- **Caller identity:** for allowed Telecom presentation, show a valid supplied telephone address when no saved contact exists; show the permitted known contact name when available. Real call state and ID must not be lost if `Call.Details` arrives late. Never guess/reconstruct restricted or unavailable identities. No number/name in diagnostic records.
- **Notifications:** visible private caller identification only under safe unlocked policy; public notification/version is generic. Preserve all prior ringing/active call-scoped actions, DND/screening behavior, role/capability checks and stale-command rejection. Known-lock policy remains explicit, privacy-safe; test states and public extras. Display must be checked independent of successful NotificationManager submission.
- **Incoming appearance:** provide persisted full-screen vs compact choice. Full screen depends on actual Android permission, notification importance, DND and OS behavior; compact requests native heads-up, whose size/placement and swipe gesture are platform-owned. A supported quiet action must silence ringtone/vibration without answering or rejecting, preserve ringing and later answer/reject. Do not pretend system notification's swipe-up is observable if it is not, and do not implement unauthorized overlays.
- **Active call after lock/unlock:** keep valid scoped call controls reachable from ongoing call surface; restore appropriate real call activity on wake/resume where Android permits, without dismissing/bypassing keyguard, forcing screen on unnecessarily or opening stale calls. Test true emulator Telecom states, active then lock/wake/resume, remote cancel/end cleanup, DND and FSI allowed/denied. OEM screen behavior remains a physical acceptance item.

## P1 behavior and acceptance

- **Reject with SMS:** make template selector wide, reachable and scrollable on 393×886 dp, compact 320×640 dp and enlarged fonts. All original templates, preview content, social links, cancel and action guards remain. Only explicit confirmation of the exact visible message may invoke existing scoped reject-with-text, never real transmission in tests. Stale/locked/proximity invalidation remains.

- **Audio output:** use typed platform endpoints, label earpiece «Телефон», speaker «Громкая связь», wired «Гарнитура» and Bluetooth by available device name. Toggle directly only with exactly two confirmed local routes, no pending/proximity protection. With any extra or unknown route show the actual chooser, using Prism selected tint/border and accessible selection instead of checkmarks. Confirm both directions and no implicit dispatch on unconfirmed state.

## Verification order

1. Review actual changes and permission/manifest diff against 1.2.3. No modifications to prior signed build or release controls.
2. Compile/lint and relevant JVM policies; retain exact named methods and no skipped expected methods.
3. Run targeted native instrumentation on API 29 and API 36. Test synthetic contacts/identities, mode/presentation/lock privacy, real action scope, geometry and templates. Actual emulator modem calls are separate from simulation and never use a carrier. All expected outcomes must be proven by results, no blind retries or weakened criteria.
4. Retain bounded synthetic before/after screenshots and reports, exact source and digests. Explicitly distinguish real emulator Telecom/FSI from mock UI; physical XOS not verified until the owner checks it. Device-wide gesture ownership and native notification visual rendering remain subject to Android/OEM behavior.
5. Rebuild/sign only the exact verified private version through owner workflow and encrypted transfer; no plaintext APK artifact or public release. Preserve installed settings and signature. Verify update compatibility actual package/version/certificate; physical upgrade is not assumed.
