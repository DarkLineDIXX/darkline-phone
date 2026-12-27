# oRTP / Mediastreamer2 reconstructed voice-only source scope

Pinned SDK 5.5.52 monorepo commit
`40a0da77344ad3a25e2d71dd72154239ba4cb4fe`, complete official mirror
recursive tree 6633 entries. Reconstructed after cloud reset; the former
83 oRTP + 228 Mediastreamer2 path manifest was not retained. **This is a
new conservative reviewed source scope**, not a claim it is identical
to the lost batch or already sufficient to compile the SDK.

- oRTP: 84 source/build/notice paths, 889678 bytes.
- Mediastreamer2: 257 source/build/notice paths, 2737401 bytes.
- Combined: 341 paths, 340 unique Git blobs, 3627079 bytes.

Independently verified pinned root/src/include CMake control files were
read before selection. oRTP CMake unconditionally builds common RTP/RTCP,
bandwidth and FEC components (including generic video-named transport
estimators, not video media). Selected production C/C++/headers for
Android and Linux transport, CMake templates, applicable notices.
No test programs, desktop Windows-specific sources or test fixtures.

Mediastreamer2 follows the voice-only P0 profile, with VIDEO, MKV, JPEG,
PCAP, unused legacy codecs and desktop audio backends OFF; preserve
SRTP/ZRTP, Opus, Speex DSP/codec, Android audio and JNI, default Baudot,
core filters and unconditionally compiled VoIP components. The upstream
voice target contains shared SMFF and video-named conference/router
source code even when VIDEO is disabled; these are regular production
code, not media. Public ABI headers, selected private/transitive headers
and Java wrapper text are included. Six GLSL shader text inputs are
required by unconditionally generated Android header targets; those
and the four explicit AWK header-generation scripts are the narrowly
reviewed text exceptions. No media, music, images, binary grammar,
archives, Java wrapper JAR, sample PCAP file, test data or test vectors
were fetched. No disabled optional video implementations or linked
video codecs are included. Explicit JPEG and PCAP OFF is a requirement
of this conservative source scope.

The vendor Git protocol v2 advertised blob filtering. Using an isolated
Git object store, requested only the exact approved 340 unique blob SHA1s.
Object inventory exactly matched the requested set, with no commits,
trees, tags, additional blobs or checkout; each regular 100644 source
verified against pinned Git tree size, Git-framed SHA1, SHA256, strict
UTF-8 and plain-text checks. Selected control files cross-checked
independent exact raw retrieval bytes. Both component LICENSE.txt files
match AGPL v3 root blob `be3f7b28e564e7dd05eaf59d64adba1a4065ac0e`,
SHA256 `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0`.
Preserve all exact per-file copyright and third-party algorithm notices.
This is not legal approval of complete SDK distribution.

Source plan and all file hashes: `ortp-ms2-source-plan.json`,
`ortp-ms2-source-provenance.json`. Offline verifier tested exact 84+252 original batch
source files; source-only cache `.source-cache/{ortp,mediastreamer2}/source`.

```sh
python3 -B scripts/sdk-source/ortp-ms2-verify.py
python3 -B scripts/sdk-source/ortp-ms2-verify.py --verify-cache .source-cache
# Explicit online fresh source-only retrieval, never a clone/checkout:
python3 -B scripts/sdk-source/ortp-ms2-verify.py --retrieve /tmp/verified-ortp-ms2
```

This reconstructed scope has not been compiled. Native host/Android
configure, all include and CMake target closure, intended MbedTLS/Decaf
backend and complete AAR/Corresponding Source proof remain separate
gates. Use offline CMake configure/File API and review any missing exact
source paths rather than widening this allowlist automatically. Earlier
agent host evidence is not independently recoverable from this batch.

## Native compile follow-up

Engineering native CI run 52090857649 identified one missing mandatory text
shader header helper: `mediastreamer2/tools/xxd.py`, exact pinned blob
`4268f1122f903fbc6b4fc4af552852f4690752f2`, 2551 bytes, SHA256
`8f867cbb746c88c23bef09b572b57127f796d98d4716ba6af3dac9ada020587a`,
regular mode 100644. It has only local text-to-C-array/hex output and no
network/dependency installation. Reviewed and added to this source lock.
The source remains unchanged; a separate build-only C compatibility patch
includes stdbool.h for C language users of Android audio utility declarations.
No media or binary shader data was acquired.

## SMFF shared audio recorder/player source closure

Actual engineering ARM64 run 52093498440 passed prior shader and C bool fixes,
then stopped at missing OBU declaration includes in SMFF recorder/player.
These shared sources are compiled by voice-only CMake. Their AV1 includes are
unconditional; actual AV1 packer/unpacker classes and use are nested under
VIDEO_ENABLED and AV1_ENABLED. Exact pinned source-only declarations added:

- `src/videofilters/av1/obu/obu-key-frame-indicator.h`
- `src/videofilters/av1/obu/obu-packer.h`
- `src/videofilters/av1/obu/obu-unpacker.h`
- `src/videofilters/av1/obu/obuparse.h` (transitive declaration header)

All four exact regular 100644 blobs, 25640 bytes total, verified against the
complete pinned upstream tree and exact Git/SHA256 identities. Their remaining
includes are standard-library headers, existing public mediastream.h, and
existing key-frame-indicator/key-frame-indicator.h. Preserve all per-file
notices: AGPL v3-or-later for the OBU declarations, and ISC-style Derek
Buitenhuis notice for obuparse.h. The AV1 implementation translation units
remain disabled by pinned CMake ENABLE_VIDEO and codec discovery; this change
neither enables AV1/video nor modifies audio recording behavior. No media,
AV1 stream, fixture, generated artifact, or binary acquired. Actual native
compile/link again required; no compile proof asserted for this new scope.
