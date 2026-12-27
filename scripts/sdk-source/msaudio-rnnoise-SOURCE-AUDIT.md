# AAudio, WebRTC and RNNoise production source-only audit (SDK 5.5.52)

Scope: source acquisition pilot and host model initialization, **not** independently
built Android AAR or complete corresponding-source package. No upstream recordings,
test assets, music, demos, binaries, model checkpoints, or archive blobs are staged.

## SDK audio plug-ins

SDK git commit 40a0da77344ad3a25e2d71dd72154239ba4cb4fe, regular-tree paths
msaaudio and mswebrtc (8 and 2023 tree entries respectively; no nested gitlinks).
`msaudio-source-plan.json` is the exact explicit source/control/notice manifest:
576 regular text files, 4,811,871 bytes. Six AAudio files; 108 named WebRTC
CMake translation units across Android ABI branches; 160 production WebRTC
headers; 288 conservative Abseil production headers (no random/flags/test/mock
headers); eight WebRTC vendor/legal notices and six controls/patches.
An exact finite Git v2 filtered fetch requested only the manifest blob IDs;
actual Git object set matched and every path was checked against SHA-1 object
identity, byte length, SHA-256, UTF-8 and absence of NUL/LFS pointers. All blobs
mode 100644. Literal include closure from 3 AAudio units visited 4 local source
files; from 108 WebRTC units visited 307, with no internal omitted blob. The
upstream `common_audio/wav_file.h` include is absent in this vendor snapshot
but only reachable when `WEBRTC_APM_DEBUG_DUMP==1`; upstream CMake sets zero.
This does not imply complete compilation or imported third-party type closure.
Vendor WebRTC x86/x86_64 enables AVX2/FMA on the whole target; verify Android
device compatibility before claiming broad support.

AAudio vendor LICENSE GPLv3+, CMake GPLv2+; WebRTC vendor source GPLv2+,
WebRTC upstream BSD-style license plus patent grant; Abseil Apache 2.0;
Ooura FFT notice in vendor tree. Vendor README explicitly pins upstream WebRTC
ca932cbe20e11eca8f29b48ba4e4967a9c4d556a, from which the only three legal
notices LICENSE, AUTHORS and PATENTS (10,068 total bytes) were fetched as text
and their Git object identity independently checked against exact Gitiles tree
metadata. `msaudio-upstream-notices.json` records identities and SHA-256.
`msaudio-upstream-notices.py` retrieves these exact notices only.

## RNNoise source and generated model

SDK external/rnnoise gitlink d107462bff3bcda43d8115487959d1e66da905dc, vendor
GitLab BC/public/external/rnnoise. Tree: 100 entries, no nested gitlinks.
`rnnoise-source-plan.json`: 42 explicitly reviewed production regular
Git blobs (generic C, optional x86, headers, control and notices),
286,394 bytes. Source Git contains no generated rnnoise_data C/H. Its exact
CMakeLists.txt (Git blob b3b197efaedfc708520be0328a82fc72bd9e7dbe) reads
model_version, downloads a hash-pinned artifact and extracts the entire archive;
do not use that acquisition mechanism.

Vendor's pin is 0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37.
Both official URLs returned HTTP 200, 58,603,099 bytes, gzip, 30 Jan 2025:
- https://download.linphone.org/files/rnnoise_data-0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37.tar.gz
- https://media.xiph.org/rnnoise/models/rnnoise_data-0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37.tar.gz

Only the exact vendor artifact was downloaded. Full SHA-256 matched. Its
metadata-only six-member inventory is recorded in `rnnoise-model-plan.json`.
The initial strict whitelist rejected the archive because of two extra generated
little-model C/H files and two .pth binary model checkpoints. Under revised
explicit approval, extracted exactly the full-size C/H production pair using
regular-member streaming, strict size/SHA checks, UTF-8 validation, no NUL.
The four remaining members were neither inspected as content nor extracted.
Archive and binary weights are **not** corresponding-source build inputs.
Model C contains float and signed-int8 static coefficient arrays, not audio.
Upstream BSD-3-Clause library COPYING: Git blob
59d7d09c80c17e60a972bf730caf6a3e005b17b1, SHA-256
45d37ca1cdb278c088e1aa85e0e65ca3a534ed86a28dcc96ca16810248a61d35.
README discusses generated model C/H explicitly, distinct from training data.
Upstream Xiph collaborator tdaede, after consulting jmvalin, confirms that
this exact model data may be distributed under CC0 or BSD-3-Clause and
recommends BSD-3-Clause for the library including weights. Confirmation:
https://github.com/xiph/rnnoise/issues/284#issuecomment-7873150126
(2026-12-19 19:15:44 UTC; GitHub API author_association=COLLABORATOR).
Use library COPYING and preserve model-origin attribution/licensing evidence.
No guarantee of legal completeness for arbitrary broader model/training artifacts.

`rnnoise-model-acquire.py` defaults to offline plan output. Explicit
`--archive FILE --output DIR` or `--download --output DIR` verifies full
archive checksum and all six exact regular member names/sizes before
streaming only the two production source files. A fresh output directory
is mandatory. Temporary archive is discarded after acquisition; no network
at configure/build. Independently re-executed against the authorized archive:
both exact production output files compared byte-for-byte to the source staging.

For derived SDK builds copy verified model-source/src/rnnoise_data.{c,h}
to external/rnnoise/src (do not alter audited vendor source snapshot), then
apply `rnnoise-offline-model.patch` from the SDK root. Patch replaces vendor
automatic download/extract with exact C/H SHA-256 checks. Dry-run against
pinned vendor CMake source passed. Model data is a separate locked input,
not a Git blob; embeds exact source SHA-256 and sizes.

Host smoke passed, with no media being created or processed:
```
cc -O1 -std=c99 -DRNNOISE_BUILD -I source/include -I source/src \
   -I model-source/src rnnoise-host-smoke.c \
   source/src/{denoise,celt_lpc,kiss_fft,nnet,nnet_default,parse_lpcnet_weights,pitch,rnn,rnnoise_tables}.c \
   model-source/src/rnnoise_data.c -o smoke -lm
./smoke
```
Smoke verifies 480-sample frame size, model initialization, cleanup; GCC
baseline SSE/SSE2 performance warning was nonfatal. No audio quality claim,
no Android compile/device validation. No training data required.

MediaStreamer2 must enable RNNoise, build/link its production noise
suppressor filter, and enable its feature in audio-stream config (48kHz
capture required). AEC3 echo cancellation plus VAD alone is not general
noise suppression. Existing SIP setting invokes setNoiseSuppressionEnabled
before core initialization and before calls; end-to-end behavior needs real
native build and device validation. The source-only build plan does not
change the app or give rootless access to cellular audio.

## Reproduction

Run offline plan checks:
```
python3 msaudio-rnnoise-source-acquire.py msaudio
python3 msaudio-rnnoise-source-acquire.py rnnoise
python3 msaudio-upstream-notices.py
python3 rnnoise-model-acquire.py
```
Each source acquisition uses the committed exact manifest and rejects unapproved
Git object identities. Network acquisition is explicit `--retrieve NEW_DIR` (or
`--download --output NEW_DIR` for the precisely pinned model). Build/staging
may combine the separately verified source folders; never add opaque weights,
audio samples or the mixed archive to the source package.
