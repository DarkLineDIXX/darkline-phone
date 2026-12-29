---
name: darkline-privacy
description: Design safe local ContactsProvider edits, business-card social links, NFC, quick-response templates, scoped permissions and privacy policy changes.
---

# Local data integrity and privacy

Before implementation, trace actual data sources, recipient, lifecycle, local persistence, backup inclusion and permission at action. Use local Android Contacts Provider/Google sync only by user choice, no own server/Google credentials or hidden contact uploads. [Contacts Provider](https://developer.android.com/identity/providers/contacts-provider), [Google Contacts sync](https://support.google.com/contacts/answer/2753077).

- Contact edit: explicitly identify correct writable raw contact and account, preserve unknown/unchanged fields and other raw accounts; atomic provider batch with version checks, no silent move/merge/dedup/delete. Prompt WRITE_CONTACTS only on add/edit. For denied permission/read-only account, keep safe view. Truthful stored/synced status; local option. Separate native system-star and app favorites. A local pin does not change system DND.
- Call history: default blocked hidden in main, reversible local hides scoped to blocked number/event only. Confirm exact deletion + ID/count/role/permission at execution. Never delete unrelated records or change rule. Only WRITE_CALL_LOG at explicit deletion.
- Own card and templates: encrypted local storage, bounded structures, no raw personal data in logs/diagnostics or synthetic fixtures. Canonical validated HTTPS social links, explicit custom label, no fetching/lookup; distinguish personal own card vs contact's fields. Keep selection persistent and independently selectable, share only selected fields; no background/locked NFC, user-visible enabled state, recheck foreground/unlocked/active transfer every APDU; receiver compatibility fake-free. QR visible risks and vCard explicit handoff.
- SMS constructor: body + selected own social/email links, exact preview, missing required link unavailable, locked personal links separate opt-in default off. Do not silently send or read SMS. Actual response through Telecom, explicit selection. Existing tests never send real SMS.
- Never request broad privilege for convenience; no network dependency without justification. Retain app's existing no mandatory account and no external AON central database. Update policy RU/UZ to observed code; distinguish Android/Google sync and third-party receipt, local reports with explicit DP-DIAG-6 before send. Security/territorial assessment must be truthful and independently reviewed. No public privacy or legal compliance guarantee.

Reference only: [Google permissions](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-permissions-security/SKILL.md), [Google intent security](https://github.com/android/skills/blob/c3391a1fd07434c7d4e4b34838cbca26e5f569d0/security/android-intent-security/SKILL.md). No automatic external scripts or dependencies.
