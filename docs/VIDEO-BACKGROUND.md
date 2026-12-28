# Incoming call video background

From **Settings → Incoming video**, choose a local video document. The global
background applies by default; a valid telephone-number override takes precedence.
A number without an override inherits the default. The app validates that the chosen
document contains video and retains Android's document read grant before saving the
selection. Unsupported, inaccessible or deleted video falls back to the normal
call background. Files are not copied, uploaded, or opened by filename/URL.

**Preview incoming call** is a full-screen, silent simulation. Its local answer/reject
buttons only change preview text and stop playback; they do not call a number, query
contacts, activate a camera/microphone, use Telecom, or send any data. The debug lab
can also show the global local video only through its explicitly enabled backdrop
preview. Preview playback can be used while battery saver is enabled to inspect the
selected file; actual unlocked incoming calls omit video in that mode. The locked
call screen does not show the selected video.

Choose **Fill screen** for aspect-preserving center crop, or turn it off to fit the
whole frame with unfilled areas. Playback uses only the selected content URI, is
muted, and is paused/released when the screen/activity is no longer active. There
are no new permissions or media libraries.

Acceptance tests use a tiny silent synthetic H.264 fixture (rectangle on a solid
background, no real footage, user information or audio). The JVM checks cover
aspect ratio/number/reference policy; Android checks the same production preview
entry, decoded-frame readiness, background/resume behavior, local answer/reject,
an unavailable file fallback, and rejection of a missing persistable grant. Actual
user-document picker/provider behavior, codecs and physical-device calling behavior
must still be checked on real phones.
