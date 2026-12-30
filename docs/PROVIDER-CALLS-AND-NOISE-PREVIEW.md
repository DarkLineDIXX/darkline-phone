# Provider calls and microphone preview (1.1.2)

## External calls are capability-based

DarkLine Phone does not emulate taps in other apps, use private components, generate
contact data IDs, create third-party sessions, or claim that opening a chat is a call.

- **Telegram:** its official Android client currently publishes voice/video call
  Contacts Provider data types and an exported call handler. DarkLine checks the
  actual registered voice-call data row, its Telegram account owner, and its exact
  full number, including the international digits in the provider's own synced
  raw-contact record. It checks the exported activity and its declared permission
  before offering the native handoff.
- **WhatsApp:** the official click-to-chat link is a chat, not a call. A native voice
  option is offered only if the installed client has published a real call-purpose
  Android Contacts data row for the exact number and the corresponding handler
  resolves. WhatsApp Business is checked separately. This is a runtime-dependent
  capability, not a supported public number-to-call URL or a guarantee of service.
- **Google Meet:** public Meet help describes placing calls inside Meet. A native
  video option is offered only if a corresponding local video-call Contacts action
  exists for exactly the selected number and the actual Meet handler resolves.
  An old ambiguous phone data type is not interpreted as a call without its local
  action label explicitly identifying video calling. Otherwise the user may choose
  to open Meet; opening the app or canonical website is not a direct call.

The provider action is explicit and rechecked after user confirmation. No fuzzy
suffix matching, cross-contact assumption, incorrect number, arbitrary application,
or silent downgrade from a call to a profile is accepted. If multiple accounts or
rows are ambiguous, no native call option is advertised. Even for a valid native
handoff the receiving application controls sign-in, privacy, its confirmation UI,
call availability, and the final call result.

Only Contacts already available with the existing Android READ_CONTACTS grant are
consulted. No contacts permission is silently requested. No external requests are
made while checking capability. Only the selected number is disclosed to the chosen
provider when the user actually launches a profile/chat or native contact action.
A Meet app/web fallback does not transmit the person's number. Plans are ephemeral,
not logged or persisted.

Primary references:

- Android [Contacts Provider](https://developer.android.com/identity/providers/contacts-provider)
  and [contacts intents](https://developer.android.com/guide/components/intents-common#Contacts).
- Telegram [contact structure](https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/res/xml/contacts.xml),
  [manifest](https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/AndroidManifest.xml),
  [contact implementation](https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/java/org/telegram/messenger/ContactsController.java)
  and [deep links](https://core.telegram.org/api/links).
- WhatsApp [click to chat](https://faq.whatsapp.com/5913398998672934) and
  [1:1 voice calls](https://faq.whatsapp.com/1153602608602452?cms_platform=android).
- [Google Meet direct calls](https://support.google.com/meet/answer/14160292?co=GENIE.Platform%3DAndroid).

Actual provider compatibility depends on the installed app version, sync status,
permissions, and accounts. The automated tests intentionally never initiate calls
or install/login to any external service.

## Microphone test only; no SIM/other-app suppression

Android [NoiseSuppressor](https://developer.android.com/reference/android/media/audiofx/NoiseSuppressor)
is a binary on/off effect for this application's own AudioRecord session. The
platform does not give a normal default dialer the carrier-call audio session or
the ability to control another calling app's microphone. The screen reports whether
the effect is available and whether the actual local session accepted its state.

The optional adjustable **software preview** is a bounded soft amplitude gate,
not a system intensity setting, a modem feature, voice isolation, or an AI noise
canceller. It operates only on the user's local sample, with a distinct comparison
between captured and software-filtered audio.

The new RECORD_AUDIO permission is requested only by tapping the microphone test.
The user explicitly taps Start again after the grant. The test is visibly active
for up to three seconds (four-second hard acquisition timeout). No file or cloud
storage is used, no sample enters the call archive, and no sample is sent in logs,
diagnostics or network requests. Leaving the foreground, locking, revoking access,
or observing a call/communication audio mode cancels acquisition/playback and
discards the local in-memory sample. No background microphone service is declared.
There is no automatic recording or live audio tap. Devices where call state cannot
be checked safely cannot run the preview.

The software gate's numerical tests use synthetic PCM; Android provider tests
check that invalid/absent contacts never produce a native call plan. Physical-device
microphone effect compatibility and provider handoff require voluntary user testing.

## Local playback verification

The static PCM preview initializes an `AudioTrack` in `MODE_STATIC`. Before
PCM is written, a correctly created static track has `STATE_NO_STATIC_DATA`;
after all PCM is accepted, require `STATE_INITIALIZED`. Start only with
foreground, unlocked, confirmed-idle phone state and transient media audio
focus. Focus loss, real communication mode, lock or leaving the screen aborts
the operation; it never automatically resumes. Missing or partial data and
playback-head timeout fail explicitly and can be retried. No system route or
volume is changed. Device route and muted/nonzero/unknown volume are coarse
framework facts, not evidence that sound was audible.

The archive mini-player uses an encrypted local source with a fresh source on
retry, playback focus, actual decoder progress and pause/resume/repeat. Archive
privacy flags, authentication and real-call priority remain in force. The
disposable emulator tests exercise the actual laboratory entry and archive
mini-player with known synthetic/reference audio; physical audibility,
Bluetooth and OEM-specific behavior must still be tested on a real device.
