---
name: darkline-prism
description: Implement the approved Prism design, stable dialpad geometry, responsive glass surfaces, accessible Compose UI and performance without visual regressions.
---

# Prism design and Compose QA

Use the approved project spec and existing UI data/behavior, do not introduce new screens or arbitrary styling. Real underlying content must remain behind floating glass dock; one centered capsule with four equal actions. Render actual local backdrop where supported, use a visually coherent safe fallback when not, preserve AMOLED and dynamic palette. Never render content unreadable merely to imitate glass.

- For dialpad, record key and SIM bounds before changing UI. Reserve bounded scrolling contact suggestions; no conditional layout changes from matching, disabled actions or async result counts. Match geometry for empty, 1 or many T9 matches; no separate paste icon, same provider row. Avoid expensive computation or contact lookup in layout/draw. Use stable item keys, explicit state, cancellation/latest-result semantics, and bounded lazy layout.
- System bars and keyboard/insets: no double application of padding; maintain last item accessible under floating dock; keep layout stable across rotating, 320/393dp, large font, RTL/locales, IME. Preserve platform gestures and high-contrast system icons.
- Buttons and large text: stable labels, ≥48dp target, semantic role, disabled reason, do not intercept TalkBack. Do not use color alone to convey state. In real call UI, current capability-backed actions only, thumb reach, destructive actions separated; privacy controls always win over portrait/media.
- Review date grouping, account filter, sort, duplicate hide, no-match and error/permission states. Compact high-signal rows, no repeated verbose metadata. Preserve call identity while expanding.
- Avoid per-frame bitmap alloc/repeated expensive blur, measure on weak hardware, bound image decoding. No broad library/architecture changes without independent decision.
- Check screenshots with synthetic data, actual entry point with real semantics, no PII. Add deterministic testTags for important controls, do not rely on localized text where duplicate, use idle/explicit state checks. Be honest when performance/physical touch is unverified.

Reference only: [Google edge-to-edge](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/system/edge-to-edge/SKILL.md), [Compose performance](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/jetpack-compose/jetpack-compose-performance/SKILL.md), [testing](https://github.com/skydoves/android-testing-skills/tree/8665ed59643c90eb1056a256a6ddec161aa1cfa1). No third-party assets or unreviewed install scripts.
