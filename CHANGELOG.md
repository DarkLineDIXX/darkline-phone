# Changelog

## 1.2.1 — проверочная разработка / engineering candidate

- Approved Prism call, contact, journal, navigation, fixed dialpad, search and settings design; focus on real incoming-call lifecycle, proximity and correct blocked notifications.
- Plan includes native Android Contacts editor with optional system Google sync; local configurable quick-SMS templates and extensible social card fields; retain chosen NFC/QR share fields. No hidden SMS access, no separate contact server. No AON database or universal SIM call recording.
- Improved archive/media/debug experience and actual capability checks; candidate/runtime verification and physical acceptance are separate. See [approved technical scope](docs/DESIGN-1.2.1-PRISM.md).
- Google Play Protect warning for 1.2.0 requires independent clearance. **No public 1.2.1 release, physical acceptance, or legal clearance asserted here.**


## 1.2.0 — проверяемая тестовая сборка / candidate verification

- Reworked call lifecycle, notification capability state, explicit system-only ringtone route, private lockscreen option and actual call controls; physical background incoming acceptance pending.
- Native adaptive system color palette (Android 12+), DarkLine fallback, compact call, keypad and history UI, separate archive title, unified settings/status/search.
- Separate foreground/background lab test notification; synthetic calls never initiate Telecom. Local RU/EN human voice reference and adjustable local comparison, separate Android microphone effect test.
- Local encrypted SIM preferences and ordered favorites, expanded screening explanation and bounded pause, optional encrypted speed-dial backup. No centralized AON, no SIM recording or greeting injection, no external account requirement.
- Review-only release-note changes, legal acknowledgement revision 3; DP-DIAG-6 unchanged. No release publication or real phone acceptance is asserted here.

Release-specific notes, checksums and corresponding source: [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases).

## 1.1.2 — 2026-12-28

- Integrated debug lab with 21 synthetic call scenarios, editable contact fixtures, 0–300-second timer, local video and microphone previews.
- Compact dialer, recents by date and context actions, contact alphabet index, dark/AMOLED updater improvements.
- Encrypted editable business card, selected-field QR/vCard and compatible NFC; capability-aware third-party contact call handoffs.
- About screen, developer/build/signing metadata, revised technical information and unchanged DP-DIAG-6.
- See release-specific verification notes; physical NFC, microphone and third-party calling behavior are not guaranteed.

## 1.1.1 — 2026-12-28

- Separate first-launch and post-upgrade legal information acknowledgement and Settings links to GitHub-hosted documents.
- Voluntary test diagnostic report handoff with separate no-third-party-data confirmation and explicit per-report DP-DIAG-6 consent; local ZIP export independent.
- Targeted tests on Android 10 and API 37.2, signed update from 1.1.0 on API 37.2, exact public APK verified.
- [Release](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.1).

## 1.1.0 — 2026-12-28

- Lean universal APK; retired bundled SIP engine.
- Local archives, diagnostics, updated filtering and dialer integration.
- Signed upgrade from 1.0 and focused compatibility evidence in [release](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.0).

## 1.0.0 — 2026-12-28

- Initial public APK. Historical capabilities and test evidence are recorded in that specific [release](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0).
