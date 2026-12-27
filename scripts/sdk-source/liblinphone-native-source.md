# Pinned liblinphone production source and local SDK assembly (5.5.52)

The SDK tree is pinned to commit `40a0da77344ad3a25e2d71dd72154239ba4cb4fe`; the tree metadata has been independently recovered from the official mirror's recursive API, 6,633 entries, not truncated. No SDK commit checkout, media files or binary vendor SDK are required by this source acquisition.

**Status after cloud reconstruction:** original previously materialized/verified 1,057-path, 1,054-blob, 16,321,391-byte source-only cache and per-file proof were lost with the workspace. The current conservative reconstructed explicit inventory includes 1,068 regular liblinphone production candidate paths, 1,065 unique blobs, 16,408,424 bytes; it is deliberately labelled as a new inventory, not claimed identical to the lost one. The exact individual paths, mode, Git blob SHA1 and byte counts are in the plan. Extra optional production control/wrapper sources, notices and schemas are retained; none are test fixtures, media or executable artifacts. Source retrieval checks exact selected blob object IDs and sizes and additionally verifies SHA1 and UTF-8/no NUL/no LFS pointer, then constructs independent SHA256 provenance. It rejects every unexpected blob, ignoring only commit/tree metadata should the vendor return it. The separate Belr identity grammar input (456 bytes) is reviewed as exact regular production text.

```sh
python scripts/sdk-source/liblinphone-native-source-acquire.py
python scripts/sdk-source/liblinphone-native-source-acquire.py --retrieve .source-cache/liblinphone
python scripts/sdk-source/liblinphone-native-source-acquire.py --verify-cache .source-cache/liblinphone
```

Actual reconstructed materialization verified: 1,069 text files including identity grammar input, 1,066 unique approved objects, 16,408,880 bytes; object inventory had no other blobs, commits, or trees. Per-file proof retained in `liblinphone-native-source-provenance.json` as well as cache provenance.

Source-only scope includes native src/coreapi/include, conditional libxsd headers and original license notices, Java/JNI/C++ wrappers, two Swift shared-library module control text files (not Swift wrappers), production build controls and CA PEM, and original ABNF rules. Excludes all upstream tester/WrapTests, sample/demo code trees, ObjC, daemon/console/plugins, media/audio, binary JARs, archives, bundled ringback, binary grammars. The upstream production `coreapi/tester_utils.cpp` is present in actual core build list, not a fixture. Keep the listed feature options disabled for the voice-only profile; disable XERCESC if configure and SIP parity allow, but retain corresponding conditional libxsd notices. AGPLv3 `LICENSE.txt` verified SHA256 `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0`, libxsd LICENSE `beb332b704475a2def75cf109b566d1e47456092f25d5c45cd47b1688aaed172`, FLOSSE `2512f0047c514b9543bb97fc5ca3799130d520a958228483c0c4109ff90cef87` and GPLv2 `e6d6a009505e345fe949e1310334fcb0747f28dae2856759de102ab66b722cb4`. Full linked closure and notice obligations still need verification.

## Build-copy patches and generation

Both patches recovered byte-for-byte and `git apply --check` re-passed against freshly retrieved exact original source controls (four explicit reviewed regular raw text files with exact Git SHA1 and size).

* `liblinphone-asset-free-ringback.patch` SHA256 `8c335b45cfbbc1b625ee1d110577c2c847b99f64dce8782ec619b74ee25d63fd`: in upstream share/CMakeLists OFF branch use empty SOUND_FILES instead of absent ringback.wav. This removes bundled audio reference; no new audio. Original SHA256 `d231ede3df7408a90248083b8e6440edb88a50a30f3fdad944b827f7a366b1c6`; previously verified patched file SHA256 `a1cad2cb354faadcb012efc0446f3a78ce5e661b12d487761557924f31f0d4a1`.
* `liblinphone-local-aar-packaging.patch` SHA256 `aa3870b8ecdfa9efa05d3db2800768b8cc37649e7e2ea21ef046f932245fe18e`: replaces upstream Gradle assemble + Maven publish + SDK ZIP path with explicit verified absolute local Gradle executable, Release-only `--offline --no-daemon --stacktrace assembleRelease`; removes upload-script generation/signing and SDK/debug ZIP hooks; asset packaging accepts only PEM plus locally generated grammars; no Javadoc/archive dependency from copyProguard. Upstream local Gradle version is 8.11.1 (wrapper properties), Java17, AGP8.0.0, Android compileSdk/target34 min23; this is independent of the application's latest toolchain. Required audited offline dependency cache includes commons-compress 1.16.1 buildscript, AndroidX media 1.2.0 and annotation 1.1.0 compile-only, Firebase messaging 23.0.6 and protobuf-javalite 3.22.3 compile-only. Use `DARKLINE_VERIFIED_GRADLE_EXECUTABLE` absolute local install; no vendor wrapper JAR.
* API Doxygen is required by Java/CXX generation even with ENABLE_DOC=OFF; Doxyfile XML generation uses API headers, no input filters/tag files. Python3 local `pystache`+`six`, `awk`/`tail` requirements. Java CMake calls `wrappers/java/genwrapper.py <binary/coreapi/help/doc/doxygen/xml> -o <binary/wrappers/java> -v <stripped-version> -d <state> -P android` (or bundled-android). CXX wrapper generation same family. Source generators audited previously (local modules/std lib, no network invocation on that path). The upstream XML schema generation helper is not an ordinary CMake build target and invokes shell/subprocess; do not invoke without separate audit, use already tracked text C++ production schemas.
* Use locally built Belr compiler, not upstream binary `.belr`. The four local generation commands successfully executed in the lost prior workspace and sizes matched upstream metadata. Prior compiler SHA256 `f7e19e6773dbdb1beab46ec62b374bd39e25e4c8795ae36f788fbab08e98036e`; prior generated outputs:

|File|Bytes|Observed SHA256 before workspace loss|
|---|---:|---|
|cpim_grammar.belr|5437|f0a0193bf52225e03daffb87cf2493510cc066cbf3248ea30276291c51ef925e|
|ics_grammar.belr|20296|27f89e06a2566caf9189a6e5583cfdd82366f1f6942cc502f9cf88e1b67c3d8f|
|identity_grammar.belr|843|125cceee56d15ac3edc75bb3d696ec2f9207963ae967739a16a5360e55791a06|
|mwi_grammar.belr|1480|86cb24f4e26cc01965e4a893dd49a7e8247248c23cf965c82a3192b2b3274883|

Previous exact identity input SHA1 `eb4a0a1e5558a5750150c66dfd10de608c563415` SHA256 `2a31e273074f57d49b1570c7e9a4178525a590d3cf82c0a8bafaed7664004d00`, 456 bytes. Reproduction script now verifies actual generated Git blob SHA1 and size against the official pinned metadata in addition to computing independent SHA256; prior generated files are not recovered, so re-execution is still needed.

```sh
python scripts/sdk-source/liblinphone-generate-grammars.py \
  --compiler /absolute/path/to/locally-built/belr-compiler \
  --source .source-cache/liblinphone --dest .source-cache/derived/liblinphone
```

Copy only regenerated grammar outputs into isolated SDK build-copy `liblinphone/share`, keeping pristine source caches unchanged. Apply both patches in the SDK build copy root. Then configure/build native chosen ABIs, inspect linked closure, assemble local AAR and revalidate genuine SIP loopback. No app edit nor native Android build, AAR packaging or release certification has been performed by this inventory/staging audit.
