# DarkLine Phone engineering instructions

Read the user-approved [1.2.1 scope](docs/DESIGN-1.2.1-PRISM.md) first. Use the matching project-local Agent Skill below. These are original, project-specific procedures, not automatically installed external executables or a substitute for Android documentation.

| Task | Skill |
|---|---|
| Telecom, screening, notifications, SIM, audio route, proximity, SMS | [.agents/skills/darkline-telecom/SKILL.md](.agents/skills/darkline-telecom/SKILL.md) |
| Compose, Prism/Liquid Glass, layouts, navigation, keypad | [.agents/skills/darkline-prism/SKILL.md](.agents/skills/darkline-prism/SKILL.md) |
| Contacts, card, templates, data permissions and retention | [.agents/skills/darkline-privacy/SKILL.md](.agents/skills/darkline-privacy/SKILL.md) |
| Static/runtime checks, test evidence and candidate release | [.agents/skills/darkline-verification/SKILL.md](.agents/skills/darkline-verification/SKILL.md) |

For every change: confirm expected user-visible behavior and ownership; inspect current APIs and exact source; define failure and regression cases before editing; implement the smallest coherent solution; review the changed code including races, Android versions, permission denial, lifecycle and data integrity; test relevant actual entry points. Report facts, unknowns and scope separately. Prefer scoped tests for small changes; never weaken or bypass required checks. No automated contact to real people, secret uploads, APK release, tag or main mutation without explicit authorization. Existing source, GPLv3 and user-approved scope are authoritative. Do not auto-install third-party skills/scripts, add unrelated dependencies or replace architecture because a generic example says so.

[Reference catalog and exact upstream snapshots](docs/AGENT-SKILL-REFERENCES.md).
