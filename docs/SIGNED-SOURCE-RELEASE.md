# Signed stable release from verified local source SDK (v2 gate)

**No approval or private key is supplied by these files.** The workflow is manual,
default-deny, and will not sign, create a release or claim license compliance until
independent required inputs exist. The historical v1 gate remains untouched.
V1 placed an exact AAR/provenance hash in an approval file inside the very
checkout SHA named by that provenance, and the release task built against the
vendor default AAR. V2 separates the reviewed source revision from the later
approval revision and derives the actual output hashes from the same runner.

## Release sequence
1. Choose an immutable source commit with successful `android.yml` and
   `emulator.yml`, plus the exact trusted source-cache run and the successful
   full-audio ARM64 pilot attestation. Its source code must be a strict ancestor
   of the approval commit. Do not alter application code in the approval commit.
2. From an exact clean checkout, verified source cache, **actual same-source engineering candidate archive**, and matching engineering-reports, prepare a candidate
   source inventory and independent resolved-runtime signature. This is **not** legal or runtime approval. No arbitrary exclusions: the final source rows must match the verified engineering archive (app-src/native-cache), which omits the standard Gradle wrapper binary with an exact Git blob ID and a documented regeneration method, and excludes two superseded native component copies. Dynamic engineering evidence remains separate from deterministic source bytes. The reviewer must verify that no Corresponding Source has been omitted. Optional independently reviewed
   supplemental source files (e.g. exact JVM dependency source/notice files)
   belong in `docs/source-supplement/` during review/materialization; the stable workflow creates them fresh from independently reviewed pinned official source inputs rather than requiring a large committed directory. See [RELEASE-SUPPLEMENT-LOCK.md](RELEASE-SUPPLEMENT-LOCK.md). Do not add sample music/media,
   private keys, binary SDKs, test fixtures of unknown provenance, or archives.
   No binary wrapper JAR is included in the source archive; regenerate it from the pinned official distribution. The only PEM exception is the exact two reviewed native-cache aliases of the upstream public Mozilla root CA certificate bundle (Git blob 23176df6b548f070a2c9fccf3d105226009519b6, SHA256 9ba805fb1a23b19c1ac490fa55aaa2f5e96a36c2275d8ca4cd48b082b6dacabe, 200090 bytes, 118 public X.509 certs). The gate independently checks exact path, hash, no private-key marker, certificate-only PEM grammar and TLS parser acceptance. All other PEMs remain forbidden; this is public trust data, not a signing secret.
   
       python3 scripts/release-source-gate-v2.py --mode inventory \
         --app /path/to/exact-checkout --cache /path/to/exact-reviewed-source-cache \
         --candidate /path/to/source-candidate --reports /path/to/engineering-reports \
         --approval /path/to/review-docs --commit SOURCE_SHA --source-run SOURCE_RUN_ID \
         --out /path/to/review-docs/RELEASE-SOURCE-INVENTORY.json

   Optional `--exclusions` may only reproduce the engineering candidate’s exact omission record. The approved inventory includes all engineering candidate app/native source rows and optional supplemental source files. It records exact SHA-256, size and archive mode. Inventory mode also generates `RELEASE-RUNTIME-SIGNATURE.json` beside the review files: exact externally selected artifact hashes, metadata/POM candidates, dependency edges, copied notice identities, and native-origin mapping. Signature schema v2 binds every Gradle variant/attribute observation and resolution occurrence count, including repeated byte-identical observations and local SDK non-binary selection metadata. Order is canonicalized but multiplicity is preserved; an older signature without the full observation multiset is not accepted. Review both. The source-built local AAR is bound to its actual same-run digest, not an assumed cross-run reproducible binary SHA. It does not assert that source acquisition
   or dependency notices are complete.
3. Audit actual native/static/JVM dependency graph, licenses and model/codec/
   patent rights, provide `THIRD_PARTY_NOTICES.txt` (actual exact versions,
   legal notices, license copies, copyright, modification and source locations),
   and verify a clean build entirely from the proposed source materials:
   
       python3 scripts/release-source-gate-v2.py --mode preview \
         --app /path/to/exact-checkout --cache /path/to/exact-reviewed-source-cache \
         --candidate /path/to/source-candidate --reports /path/to/engineering-reports \
         --approval /path/to/review-docs --commit SOURCE_SHA --source-run SOURCE_RUN_ID \
         --out /path/to/disposable-preview

   Review the preview tarball and digest. Archive names/ordering, permissions,
   ownership, timestamps and gzip timestamp are fixed; use same pinned Python/
   zlib environment for preview and release. A mismatch fails closed. The
   preview prints false release/completeness flags and creates no approval.
4. A responsible reviewer supplies `docs/RELEASE-APPROVAL.md`,
   `docs/RELEASE-NOTES-1.0.md`, and the reviewed inventory/notices.
   Only after real security, SIP, fallback/emergency-path, license, corresponding
   source and rebuild evidence has been independently reviewed, provide
   `docs/RELEASE-SOURCE-APPROVAL.json` with schema
   `darkline-release-source-approval-v2`. Required fields:
   - app_commit: exact 40-hex immutable source commit (not approval commit).
   - source_cache_run_id: numeric string, SDK coordinate
     `com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1`.
   - source_bundle_sha256, notices_sha256, inventory_sha256,
     runtime_signature_sha256, source_supplement_lock_sha256, approval_text_sha256, release_notes_sha256: reviewed exact bytes.
   - signing_certificate_sha256: SHA-256 public certificate fingerprint from
     the owner's durable release signing key, **not the private key**.
   - independent review booleans: source_package_complete, notices_complete,
     codec_rights_reviewed, rebuild_inputs_verified, sdk_runtime_bound_to_build,
     public_release_approved, security_acceptance_confirmed,
     hardware_support_unverified_acknowledged. All must be true for a release.
     The last explicitly means physical hardware remains unverified; no device
     claims are inferred. User requires first release before testing own Infinix.
   No sample approval with true values is shipped; record actual evidence and
   known limitations. Preserve the prior v1 approval concept and legal gates,
   while avoiding circular impossible digests for future freshly built binary.
5. Store the authorized signing key **outside the repository**. The owner
   needs a durable encrypted backup of a PKCS#12 Android signing keystore and
   a separate secure password backup; losing it prevents normal APK updates.
   GitHub Secrets Settings/environment protected by owners should contain
   only RELEASE_KEYSTORE_B64 and RELEASE_KEYSTORE_PASSWORD. The PKCS#12
   keystore must use fixed alias darkline-phone and the same key/store password;
   the signing command supplies that single password through environment references.
   Do not echo or commit these values; prefer a protected
   release environment if configured. The certificate fingerprint alone may
   enter public approval. Do not regenerate the key for every release. Key
   availability and backup were not verified by this candidate; no key created.

   Official Android signing:
   https://developer.android.com/studio/publish/app-signing
   GitHub encrypted secrets:
   https://docs.github.com/en/actions/security-for-github-actions/security-guides/using-secrets-in-github-actions
6. Merge reviewed approval as a later separate main commit. Dispatch Signed
   stable release manually with acceptance_confirmed=true, exact cache run ID
   and ARM64 pilot run ID. Gate rejects stale or wrong repo/branch/attempt,
   mismatched source SHA, missing approval/CI, or pre-existing release. Native
   and emulator build sequence copied exactly from accepted engineering flow;
   a byte-comparison preflight rejects drift between the approved source's
   engineering steps and the release workflow. If engineering changes, resync
   the shared step range before approval; don't remove the check.
   
   A single disposable build runner acquires the verified source-only cache,
   reassembles and patches it, builds four ABI installs, verifies full-audio
   native receipts and stages/assembles exact local AAR, and then builds the
   application exclusively via local Maven and expected AAR SHA. All native,
   asset and application runtime proof checks stay active. Actual API29 and
   API37.2 x86_64 synthetic suite, role/UI, backup and local SIP calls/recording
   rerun against this exact source/AAR (no genuine external calls).
   The separately approved supplement lock is checked before network use and actual same-run verified external runtime signature is rechecked before materializing its exact official source-only inputs. The resulting source-supplement is validated against final approved per-file inventory; the source lock itself accompanies the final tarball. Before signing, compare exact installed NDK r30 root NOTICE, NOTICE.toolchain, toolchain NOTICE and source.properties to actual legally reviewed source supplement text; missing required file or byte mismatch blocks. If optional AndroidVersion/clang_source_info/manifest files exist in the installed distribution, compare exact bytes; absence is explicitly recorded. This is not a claim that full LLVM/libc++ corresponding source or all legal obligations have been provided. The exact new engineering stages independently capture actual offline resolved release artifacts/notice metadata and build/re-open the verified source-only candidate archive; the release workflow repeats both on the same runner without uploading the intermediate engineering archive. The final inventory must match actual source rows and approved external runtime signature; changing an external artifact or its notices, leaving a native library unmapped, or substituting a different local AAR fails closed. The gate checks original unsigned release APK hash and exact AAR/ELF/
   asset binding, source bundle, notices and full linked runtime evidence
   before exposing secrets. It rejects vendor SDK or Firebase/GMS runtime
   resolution and unresolved dependencies. Sign with APK v2/v3, min29;
   v1/v4 disabled. Match exact approved public signing certificate and
   require zip entry payload equality before/after signing. Signed fresh install/role/UI probe on both disposable API29/37.2 then runs without key or passwords available. It must actually revoke both dialer/screening roles, launch without them, reacquire roles, change a real UI vibration setting, reinstall the **same version** using the final signed APK, prove the setting survives, attempt same-package/same-version differently signed debug APK and require Android's signature-incompatibility rejection, verify installed APK hash and setting still match, then restore the synthetic marker. An additional ordinary fictional-number keyguard visibility diagnostic explicitly records true/false; it does not test actual incoming-call UI redaction. These are not higher-version migration or full signed SIP/physical carrier tests and are explicitly described as such in the final proof.
7. Upload only final approved APK plus SHA256, exact corresponding-source
   tarball, notices, detailed derived provenance, and SHA256SUMS to a **draft**
   release. Verify API asset name/size/state/returned SHA256 before publishing
   stable release v1.0.0. Recheck approval/main has not moved and target points
   to exact audited source SHA. Never publicize incomplete assets. Draft
   left after failure requires independent diagnosis; no automated replacement.
   No cross-job APK/AAR/native artifacts; no signing secrets published.

## Scope and blockers
- Candidate code, tests, and workflow do not themselves approve source or
  the release. Real package/notice/codec/model/JVM source review and clean
  rebuild still need documentary proof. Latest actual engineering full
  emulator acceptance must pass; previous native/AAR success alone does
  not qualify. Physical Infinix, carrier call recording, OEM/BT/audio quality,
  emergency routing in real networks and future update data retention are not
  verified by these synthetic tests. Release notes must state device-dependent
  restrictions; never claim universal SIM recording.
- Current patch is based on engineering 16d798dc, including actual resolved artifact and source candidate stages. Later runtime fixes must be
  synchronized exactly; preflight prevents accidentally using stale steps.
- No source approval, release secret or APK was created by this candidate.
