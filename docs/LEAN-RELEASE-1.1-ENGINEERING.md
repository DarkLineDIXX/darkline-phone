# DarkLine Phone 1.1 — lean release engineering

The product removes the SIP/VoIP engine in 1.1. Google Meet is an external
user-initiated handoff, not a bundled video protocol or an ability to call an
arbitrary phone number using a Meet API. The app cannot intercept/rewrite
another app's audio, guarantee two-sided SIM recording on Android, or claim
a physical carrier/Meet call was tested in CI. Existing user archive data
must remain readable/exportable/deletable, with encrypted unread/listened state and old-backup migration; legacy SIP preferences and
recordings are migrated without deleting historical recordings.

## Verified build path

- One standalone universal APK (same package and versionName 1.1.0/code 2,
  minSDK 29, same permanent signing certificate). Hard 220 MiB updater bound.
- No Linphone SDK AAR, SIP/PBX fixture, NDK toolchain build, cached native SDK
  or vendor SIP dependency in the new pipeline. Existing 1.0 public release
  and historical source remain unchanged. Retired workflows cannot start
  a new SIP build on current app changes.
- Actual release runtime Gradle artifact bytes are hashed locally. Each
  current artifact must match a previously reviewed exact public 1.0
  external artifact byte identity; new/unmatched dependency requires new
  source and license review. This is NOT a reuse of old SIP runtime.
- Compose retains AndroidX graphics-path native code. Actual APK inspection
  requires four ABI instances of only this graphics library, exact resolved
  artifact origin SHA/size, correct ELF architecture and 64-bit PT_LOAD
  alignment. If the dependency set truly changes, verify again rather than
  silently weaken the gate.
- Fresh own app baseline instrumentation requires the diagnostics and
  privacy cases to actually pass (no missing, skipped or duplicate
  required methods); actual UI four theme/viewport variants plus
  process-death archive/backup tests run on API 29 and exact API 37.2
  disposable x86_64 AVDs. Do not infer a pass from a continued-on-error
  Actions step conclusion; both actual outcomes and proof receipts are
  mandatory. No real call.
- Archive source review includes exact current Git app source and verified
  source-only subset for the actual selected external artifact IDs: official
  classifier text, alternate libphonenumber source inputs, exact graphics
  C/C++/build files, and selected original upstream legal texts. Historical
  Linphone source inputs, binary SDK, NDK/SIP native component code and
  irrelevant legal payloads are not included in the selected runtime
  source supplement. Existing tracked historical build/control files may
  remain in the repository source tree for history. The original legal
  payloads are copied byte-for-byte, selected by the current artifact IDs.
  Seven AndroidX metadata-only aliases and source-bearing counterpart
  archive/graph/class correlations are actually re-inspected.
- Build two deterministic source-only archives and independently reopen all
  members. Then build from that exact archive alone, in a separate
  directory, offline using verified selected dependencies and exact
  official Gradle wrapper bytes. Require all ZIP entry payloads and exact
  runtime artifact graph to match; report full APK byte equivalence only
  if observed. The official external libraries have source text provenance
  but this does not imply upstream vendor byte-identical recompilation.
- The workflow has read-only repository permissions. It uploads only
  bounded text proofs and source archive/review metadata, never unsigned
  or signed APKs, SDK AARs or private key data.

After actual successful independent engineering review, a separate
verification-only signing/held run must repeat the current real gates,
verify the exact same certificate v2 and v3 signatures, ZIP alignment,
and signed ZIP payload, and exercise genuine 1.0-to-1.1 higher-version
in-place installation preserving data, role and UID, same-version signed
reinstall and wrong-signer rejection on both AVDs. Public release is not
authorized by an engineering request; the existing exact-byte post-test
authorization procedure is a separate final decision.

The 1.0 public updater can recognize the restored generic APK filename and
smaller size; actual network download through the public app can be tested
only after its genuine stable release metadata exists. A pre-release test
may verify synthetic response parsing and actual signed upgrade but must
not claim the official public network update was executed.
