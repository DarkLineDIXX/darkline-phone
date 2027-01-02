# DarkLine Diagnostics (1.2.10)

## Privacy and behavior

- Enter via Settings > DarkLine Diagnostics; optional foreground-only accelerometer trigger needs three strong separated peaks and is off by default. It will not interrupt an active SIP/carrier call or the lock screen. No sensor is kept active when the main dialer is paused.
- An opted-in Java/Kotlin uncaught exception creates at most one bounded atomic, sanitized summary locally, delegates to Android's original fatal handler, and offers review on the next safe dialer foreground. Disable this under the report settings to stop capture. Native crashes, low-memory kills and forced stops cannot reliably be captured through the Java handler. On Android 11+ the next process may show a coarse OS-provided exit category only; never its trace/description/PID.
- Device facts: OS build-reported manufacturer/model/release, SDK, supported known ABI strings, screen dp, accelerometer capability; app version, permission booleans, number of modems/subscriptions, role/notification booleans, UUID and time. No device serial, Android ID, IMSI/ICCID, account handles, phone numbers, contact/call queries, preference dump, recording, URI, raw Logcat, exception messages, thread names, or network traffic. Crash stack components come from fixed source/module allowlists; only known lifecycle method labels and bounded source line numbers. The most recent 128 typed technical events (up to 48 copied to a crash marker; the 96 KiB exact reviewed report is byte bounded and drops older events before discarding useful recent evidence) are fixed enum labels, with wall timestamps and local sequence numbers. An operation may additionally carry a process-local sequential identifier, elapsed monotonic milliseconds (bounded to ten minutes), stage, outcome, known reason, coarse audio route/type and muted/nonzero/unknown volume, public synthetic/reference source category, count capped at 4096, and one boolean capability, and a single sanitized exception class and allowlisted code frame where a caught error exists. Fatal errors include up to six cause levels and twenty allowlisted frames each, including VerifyError and common provider/Android failures. The ring never records contact ids, call ids, numbers, dialled or DTMF digits, filenames, microphone samples, routes’ addresses/device names, or user text. Unknown fields and malformed persisted values are dropped; older simple lifecycle breadcrumbs remain supported. Device capability snapshot only adds microphone/effect/proximity availability, media volume state, audio mode, screen lock/interactive flags, interruption filter and font-scale percent. No new Android permissions or network transport.
- The owner-approved public DarkLine support recipient defaults to `report_darklinedixx@outlook.com` only when no local override exists. The user may edit or clear it; invalid overrides fail closed. The exact recipient is shown before the user chooses a mail composer. The configured recipient is excluded from reports/backups; DarkLine never sends automatically.
- Optional user-supplied text is pattern-masked and previewed in full; arbitrary names cannot reliably be detected. Only manually selected static screenshots are read, never other apps, their screens, or clipboard; pixels are decoded with bounded dimensions, re-encoded to remove metadata, previewed, and excluded until the author explicitly selects inclusion. The user is instructed to remove private visible content themselves. The review activity is screen-capture protected.
- No submission until the user opens the exact JSON preview and confirms export. Email opens a draft in an explicit user-chosen mailto + ZIP-capable mail app with read-only, scoped FileProvider access. The mail app controls send/delivery and attachment support. DarkLine never sends email, accesses SMTP, uploads diagnostics or grants write/broad storage access. If mail is unavailable, use the SAF Save ZIP flow, which prompts for destination.
- ZIP contains exactly report.json and optionally screenshot.png, not a raw application dump. The private cache admits at most five ZIPs including any active stage, with a hard per-archive byte limit and aggregate cap. Stages are outside the share provider and abandoned stages (including early `temp-*` files) must be deleted before new exports. Required deletion failure or unexpected files/paths block further exports. Final ZIPs are cleaned after 24 hours opportunistically on app/start/report activity; OS cache may be cleared earlier. Explicitly saved copies remain under user control. Single crash marker is cleaned opportunistically after seven days. When extended crash diagnostics is enabled (still off by default), a private no-backup atomic rolling checkpoint retains up to 128 typed events, asynchronously coalesced at approximately 750 ms. The prior process's latest 48 events may accompany a manually reviewed report without a crash marker. Both the checkpoint and crash marker are cleared on opt-out; expiry is seven days opportunistically. Sudden termination can lose the last unflushed interval. No per-tap or per-frame trace, no external logs or process identifiers are collected. Existing explicit preview/export consent remains necessary. No background network or new permissions/telemetry.
- Manual diagnostics must remain available even without default dialer role, SIP config, or a mail client.

## Integration

- Settings entry uses `com.darkline.phone.diagnostics.DiagnosticsActivity.open(context)` with `R.string.diagnostics_title`.
- For a genuine handled failure, a user-visible snackbar/action can call `DiagnosticsActivity.openAfterError(context)` with `R.string.diagnostics_report_action`. Do not provide raw error text to the runtime. Fatal next-launch and shake triggers are wired by the existing application initializer.
- No backup format, package ID/signature, updater, native SDK, or ABI packaging change here.

## Acceptance

Pure tests prove masking, exception data allowlists, corrupt marker rejection, exact bounded ZIP contents, failed-deletion/orphan/size/count/safe-path cache controls, and peak/debounce logic. Emulator-only Android tests cover actual protected Activity, actual private provider and denied outside path/nonexistent mail target, crash marker round-trip/discard, collector key allowlist. Real hardware shake, native crashes, and real mail-provider behavior remain separate manual acceptance. No test sends email or accesses personal records.

## Typed operation trace

Use `DiagnosticRuntime.event(DiagnosticEvent.HOME)` for a coarse event or
`val step = DiagnosticRuntime.operation(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticSource.LOCAL_ARCHIVE)`
and `step.mark(DiagnosticStage.OPEN, DiagnosticOutcome.OK)` for a staged operation.
Report `FAILED`, `BLOCKED`, `CANCELLED` / known enum reasons rather than passing
exception strings, provider values or contact/recording identifiers. Optional
`route`, `volume`, `sourceOverride`, `count` and `capability` accept only
the fixed types defined in DiagnosticModel. The operation number is not a phone,
recording, or OS audio-session ID. Use low-frequency state transitions only; do
not log individual taps, typing, audio samples or every frame.

Audio previews track authorization, source, static buffer opening/writing,
start, actual playback-head advance, completion/timeout and release. Archive
tracks opening, prepare/start, pause, resume, playback progress, completion,
interruption and failure/retry. These are statements about the app and the
framework; a completed trace does not confirm audible sound from a physical
speaker. Report collection still requires exact preview and independent
per-report export consent; test diagnostic mail is never automatic. Update
public privacy/legal disclosure as required before distribution.

## 1.2.10 scope

Exact startup stages, foreground lifecycle, observed role/permission changes, handled UI error category at occurrence and report action, provider write/readback phases with safe caught exception context, NFC session cancellation/timeout and reader interaction (not proof of delivery) are now traced. Private owner test only; no public distribution or legal certification.
