# Engineering reference skills (reviewed 2026-12-29)

The project-local files under .agents/skills are the instructions written for DarkLine. External public materials are optional technical references, not executable dependencies or blanket instructions. We do not clone/run arbitrary installers, change credentials, publish artifacts, or import unreviewed new libraries. No content from these third-party skills is vendored; use pinned references as necessary and check framework API behavior from Android's official docs.

## First-party Google Android Skills

[android/skills](https://github.com/android/skills) — approximately 11.2k stars observed on 29 Dec 2026; Apache-2.0, maintained by Google. Pinned repository revision c3391a1fd07434c7d4e4b34838cbca26e5f569d0. Reviewed specific SKILL.md paths and their declared updates on 29 Dec:
- [android-intent-security](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-intent-security/SKILL.md), Dec 2, 2026 — intent boundaries, PendingIntent, providers, caller identity. Blob ba628958365a005a34b76e94f257744eb3961bad.
- [android-permissions-security](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-permissions-security/SKILL.md), Dec 17, 2026 — least privilege, runtime flow, exported components. Blob e7553ea901d54a95171e17d8cae21a1b22edc3cf.
- [edge-to-edge](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/system/edge-to-edge/SKILL.md), Aug 24, 2026 — insets, IME, system bars. Blob 77cc0d649c0b41d64527a1c8923d2cbd853fa8e8.
- [Compose performance](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/jetpack-compose/jetpack-compose-performance/SKILL.md), Dec 2, 2026 — measured layout, state, lazy lists, graphics and lifecycle. Blob 5abc9956df1630c6d4712136c63fac967c559e87.
- [testing setup](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/testing/testing-setup/SKILL.md), Dec 22, 2026 — scope, fakes, actual runtime/screenshots; adapt to existing dependencies, do not install generic frameworks. Blob 5403c8a9cc80e59da88e399b45496adeff8aec90.
- [ANR audit](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/performance/anr-audit-and-fix/SKILL.md), Nov 10, 2026 — main-thread risks and diagnosis. Blob 8064fb5421073e8efe932a19fc6142bffc295b71.

## Community specialist reference

[skydoves/android-testing-skills](https://github.com/skydoves/android-testing-skills), Apache-2.0, 363 stars observed (29 Dec 2026), pinned [8665ed59643c90eb1056a256a6ddec161aa1cfa1](https://github.com/skydoves/android-testing-skills/tree/8665ed59643c90eb1056a256a6ddec161aa1cfa1). Useful focused Compose semantics, deterministic synchronization, test runners and ADB reference; verify actual selected files and Android APIs, do not run their installer. Existing app test suites remain authoritative.

Other researched options (not adopted as full stacks): [Drjacky/claude-android-ninja](https://github.com/Drjacky/claude-android-ninja), about 154 stars, broad modular/DI migration guidance not needed now; [GuillemRoca/agent-skills-android](https://github.com/GuillemRoca/agent-skills-android), 9 stars at check, includes general planning and review but unnecessary full framework. Prefer narrower first-party skills and maintain project requirements above.

External references do not override the user's scope, Android platform rules, existing security checks or release policy. A star count is not evidence of correctness or safety.
