---
name: darkline-verification
description: Scope tests, review exact source and CI evidence, test Android safely and independently, distinguish engineering verification from release publication.
---

# Evidence, not green-colored status

1. Write acceptance cases before coding. Read exact base, file ownership and user-approved spec. Keep module edits separate; use detached Git objects until independent root integration. Test narrow behavior for small fixes; regression expands only with impacted dependencies. No unrelated framework migrations to satisfy a generic skill.
2. Build one exact candidate, run compile and lint, focused JVM policy and targeted instrumentation actual entry. Check API29 and a current OS; exact class and method counts, no skips or missing tests. Do not conceal failed tests, weaken assertions, repeat blind retries or take screenshots of mockups as proof. Use testTags, deterministic synchronization, bounded retry only actual known infra issue with clear evidence.
3. Use disposable synthetic emulator fixtures. Validate actual emulator hardware/role before modem commands, no real calls/SMS or personal contacts during tests, no physical device changes without explicit permission. No raw PII, logs, credentials, private data or APK artifacts. Separate synthetic visual, real emulator Telecom ingress, and physical hardware outcomes.
4. Verify actual manifest permissions/exports, version, source commit and APK/test byte hashes; no hidden installs, root, notification access or other broad privileges. Collect bounded signed-free evidence, fail closed on inconsistency. Preserve old exact publication gate. No release/key/secrets in engineering CI.
5. Physical P0 acceptance and Play Protect status are independent from CI. Do not disable protection, repack or obscure the same APK to evade classification, publicly distribute a flagged candidate, or claim safety from VirusTotal. Actual stable release requires explicit authorization, provenance, real device acceptance and security clearance. Document limitations and blockers.
6. Every reviewer independently check correctness, races/lifecycle, security/privacy, data integrity, accessibility, performance and release scope. Report actual tests and what still needs verification; fix reversible findings. Record policy update with tested code.

Reference only: [Google testing setup](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/testing/testing-setup/SKILL.md), [Google ANR audit](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/performance/anr-audit-and-fix/SKILL.md), [Skydoves Android testing skills](https://github.com/skydoves/android-testing-skills/tree/8665ed59643c90eb1056a256a6ddec161aa1cfa1) (Compose semantics and ADB). Use existing test stack. Do not install Hilt/JaCoCo or scripts merely because a generic recipe suggests it.
