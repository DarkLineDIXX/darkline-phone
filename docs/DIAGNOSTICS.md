# DarkLine Diagnostics (1.1)

## Privacy and behavior

- Enter via Settings > DarkLine Diagnostics; optional foreground-only accelerometer trigger needs three strong separated peaks and is off by default. It will not interrupt an active SIP/carrier call or the lock screen. No sensor is kept active when the main dialer is paused.
- A Java/Kotlin uncaught exception creates at most one bounded atomic, sanitized summary locally, delegates to Android's original fatal handler, and offers review on the next safe dialer foreground. Disable this under the report settings to stop capture. Native crashes, low-memory kills and forced stops cannot reliably be captured through the Java handler.
- Device facts: OS build-reported manufacturer/model/release, SDK, supported known ABI strings, screen dp, accelerometer capability; app version, permission booleans, number of modems/subscriptions, role/notification booleans, UUID and time. No device serial, Android ID, IMSI/ICCID, account handles, phone numbers, contact/call queries, preference dump, recording, URI, raw Logcat, exception messages, thread names, or network traffic. Crash stack components come from fixed source/module allowlists; only known lifecycle method labels and bounded source line numbers. The last 24 memory-only lifecycle/error enum breadcrumbs have timestamps. Unknown and malformed data fall back to fixed labels.
- The support recipient is locally configurable and absent by default. The developer must provide a real, authorized public DarkLine support address before a default can be added; never insert an unrelated/personal or guessed address. It is excluded from reports/backups.
- Optional user-supplied text is pattern-masked and previewed in full; arbitrary names cannot reliably be detected. Only manually selected static screenshots are read; pixels are decoded with bounded dimensions, re-encoded to remove metadata, previewed, and excluded until the author explicitly selects inclusion. The user is instructed to remove private visible content themselves. The review activity is screen-capture protected.
- No submission until the user opens the exact JSON preview and confirms export. Email opens a draft in an explicit user-chosen mailto + ZIP-capable mail app with read-only, scoped FileProvider access. The mail app controls send/delivery and attachment support. DarkLine never sends email, accesses SMTP, uploads diagnostics or grants write/broad storage access. If mail is unavailable, use the SAF Save ZIP flow, which prompts for destination.
- ZIP contains exactly report.json and optionally screenshot.png, not a raw application dump. Private temp exports are capped to five and cleaned after 24 hours opportunistically on app/start/report activity; OS cache may be cleared earlier. Explicitly saved copies remain under user control. Single crash marker is cleaned after seven days. No background network or new permissions/telemetry.
- Manual diagnostics must remain available even without default dialer role, SIP config, or a mail client.

## Integration

- Settings entry uses `com.darkline.phone.diagnostics.DiagnosticsActivity.open(context)` with `R.string.diagnostics_title`.
- For a genuine handled failure, a user-visible snackbar/action can call `DiagnosticsActivity.openAfterError(context)` with `R.string.diagnostics_report_action`. Do not provide raw error text to the runtime. Fatal next-launch and shake triggers are wired by the existing application initializer.
- No backup format, package ID/signature, updater, native SDK, or ABI packaging change here.

## Acceptance

Pure tests prove masking, exception data allowlists, corrupt marker rejection, exact bounded ZIP contents and peak/debounce logic. Emulator-only Android tests cover actual protected Activity, actual private provider and denied outside path/nonexistent mail target, crash marker round-trip/discard, collector key allowlist. Real hardware shake, native crashes, and real mail-provider behavior remain separate manual acceptance. No test sends email or accesses personal records.
