# Native SIP dependency maintenance candidate (2026-12-27)

This is a release safety gate, not security certification or an approval to publish. Compared exact candidate commit `54d690f` source evidence against the official upstream v2.9.10 Git objects. The old vendor LibXML2 commit `d6131eb375dd507006ed4d3541915cb1b3da5aa2` has byte-for-byte matching Git blobs for all ten examined sources: buf.c, tree.c, parser.c, parserInternals.c, SAX2.c, dict.c, entities.c, HTMLparser.c, xmlIO.c, xpath.c. Thus the affected buf.c/tree.c and parser files are not newer patched upstream sources. The upstream 2.9.14 notes include [CVE-2022-29824](https://download.gnome.org/sources/libxml2/2.9/libxml2-2.9.14.news); [2.10.3 notes](https://download.gnome.org/sources/libxml2/2.10/libxml2-2.10.3.news) include CVE-2022-40303 and CVE-2022-40304. The exact app exposure of these specific issues is conditional and not established by this source comparison.

The SDK XML parser has network-facing use in the pinned source: presence NOTIFY bodies parsed by [SalPresenceOp](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/liblinphone/src/sal/presence-op.cpp) and [PresenceModel](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/liblinphone/src/presence/presence-model.cpp) pass through [XmlParsingContext](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/liblinphone/src/xml/xml-parsing-context.cpp) and xmlReadDoc with default flags. This does not establish that DarkLine actively subscribes or that any particular CVE can be exploited by a remote party; it rules out assuming that XML is only trusted local configuration. Review actual call/SIP/provisioning/presence surfaces and ensure strict resource limits and no external resource loading.

## Official replacement, source-only

Official [2.15.4 release notes](https://download.gnome.org/sources/libxml2/2.15/libxml2-2.15.4.news), pinned Git tag v2.15.4 commit [96498992efa48d52b0e8b83058bd88dbdaf153c1](https://github.com/GNOME/libxml2/commit/96498992efa48d52b0e8b83058bd88dbdaf153c1) from the official GNOME read-only mirror. Full recursive Git tree metadata 3,986 entries and nontruncated; explicit production plan includes 123 regular paths, 5,061,955 bytes, and 36 C compilation units. Include all public/private headers declared by pinned upstream CMake, required templates, runtime generated text tables (not binary assets), license and the text generators/definition source. No test corpus, media, archive, tool binaries, Python bindings, or unrelated files fetched. Generator inputs from external standards sources are not fetched or executed; corresponding-source review for regeneration remains distinct.

```sh
python scripts/sdk-source/libxml2-2.15.4-acquire.py
mkdir -p .source-cache
python scripts/sdk-source/libxml2-2.15.4-acquire.py --retrieve .source-cache/libxml2-2.15.4
python scripts/sdk-source/libxml2-2.15.4-acquire.py --verify-cache .source-cache/libxml2-2.15.4
```

For root lock integration replace the old `libxml2-batch` row (do not merge both upstream trees) with the new proof `libxml2-2.15.4-source-provenance.json` and explicit source origin/commit rather than treating the replacement as original vendor gitlink. Keep prefix `external/libxml2`, actual replacement source trace, original SDK gitlink evidence and separate derived build-only patch. Regenerate lock and materialized cache; verify both native ABIs and no duplicate/host library. The new source proof is independently verified; this engineering candidate replaces only the libxml2 row of the current source lock while preserving every other input. The old full 2,923-path lock was reproduced exactly before replacement (SHA256 `7289c6967653ea6bfa423af76963ca977e0b6fda9d5e66c6ea73a93820f5a662`); the resulting 2,935-path lock SHA256 is `d7d723c599ce32e7b531c9f0f9248239828f835b12017b911a1367f7ae1894c1`. Actual explicit-object-only retrieval and independent offline inventory recheck completed, all 123 text blobs verified against reviewed Git SHA1, exact size and SHA256. All quoted C/H/runtime table include paths scanned: no missing paths except normal CMake-generated config.h/xmlversion.h. This does not replace a real configure/build.

## Source/CMake compatibility assessment and proposed next steps

The old SDK [ExternalDependencies.cmake](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/ExternalDependencies.cmake#L972-L979) adds dependency on actual legacy target `xml2`; [liblinphone CMake](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/liblinphone/CMakeLists.txt#L172-L174) looks up `xml2` via bc_find_package. New pinned [CMakeLists.txt](https://github.com/GNOME/libxml2/blob/v2.15.4/CMakeLists.txt) creates actual target `LibXml2` and official `LibXml2::LibXml2` alias with current include paths and output `xml2`. The supplied derived patch `libxml2-2.15.4-sdk-target.patch` uses the scoped real alias `add_library(xml2 ALIAS LibXml2)` for legacy discovery after add_subdirectory and add_dependencies(sdk LibXml2) on the actual target. No fake target or stale system find_package. Apply only to a derived SDK tree assembled with the 2.15.4 replacement; keep original controls pristine.

Recommended first candidate profile:
```text
BUILD_LIBXML2_SHARED_LIBS=OFF (SDK); BUILD_SHARED_LIBS=OFF (independent host)
LIBXML2_WITH_PROGRAMS=OFF
LIBXML2_WITH_TESTS=OFF
LIBXML2_WITH_DOCS=OFF
LIBXML2_WITH_PYTHON=OFF
LIBXML2_WITH_MODULES=OFF
LIBXML2_WITH_HTTP=OFF
LIBXML2_WITH_ICU=OFF
LIBXML2_WITH_ICONV=OFF
LIBXML2_WITH_ISO8859X=OFF
LIBXML2_WITH_LEGACY=OFF
LIBXML2_WITH_SCHEMATRON=OFF
LIBXML2_WITH_ZLIB=OFF
LIBXML2_WITH_THREADS=ON
LIBXML2_WITH_C14N=OFF
LIBXML2_WITH_CATALOG=OFF
LIBXML2_WITH_DEBUG=OFF
LIBXML2_WITH_HTML=OFF
LIBXML2_WITH_XINCLUDE=OFF
LIBXML2_WITH_XPTR=OFF
```
The *exact* old vendor CMake control blob f23ce81c118772c7b01ddf27f06ad5247359c6af was re-read and Git SHA verified: C14N/catalog/debug/HTML/HTTP/FTP/iconv/ICU/ISO8859X/legacy/XInclude/XPointer/modules/Schematron default OFF; WITH_ZLIB is explicitly 0. Reader/writer/regexps/schemas/DTD/push/SAX1/XPath are enabled, retained; Linphone xml2lpc uses schema/read APIs and XMLRPC/presence use writer/XPath. Threads ON is deliberate concurrency hardening (upstream default, previous host smoke used threads ON) and requires normal concurrency verification. Disabling iconv is existing vendor behavior, avoiding host linkage; verify UTF-8/non-ASCII and consider target-provided iconv only if a documented actual requirement. No new optional XML surface is enabled. The 36-C reviewed source set includes production optional units (HTML/etc.) not built in this narrower feature-parity profile. Any feature requiring unlisted source needs renewed review/manifest update.

Upstream [2.14 release notes](https://download.gnome.org/sources/libxml2/2.14/libxml2-2.14.0.news) document ABI break/ELF soname change, FTP and legacy API removals; [2.15 notes](https://download.gnome.org/sources/libxml2/2.15/libxml2-2.15.0.news) document HTTP and LZMA removal and defaults. Full SDK recompilation mandatory, not binary swap. Review affected API use against 2.15.4 headers, notably structured-error callback const xmlError signature and deprecated internal fields. Do not blanket suppress diagnostics. Verify actual production configure/link for both ABIs, native SDK app start, legitimate SIP call/registration and ordinary synthetic XML parse/serialize including non-ASCII, schema, XPath and presence/provisioning flows if enabled. Actual independent host CMake 4.5.1 static configure/build with the feature-parity profile and GCC succeeded; existing project ordinary synthetic XML smoke PASS (2.15.4), exit 0. Host archive SHA256 `f6ec071c8d5eff8b1e421a050f76efd81b75be3a36e3d62eb5209c0e7633d851`; smoke executable `c3384a85adc1bc702b0e33bf754d20c32a84c8ffd117b18944eb1ebc7b950dc2`. All 123 exact original source files reverified after the build. This is not Android or full SDK integration validation, and no exploit tests were performed.

## Other pins and release gates

- SQLite 3.46.0: [official CVE table](https://www.sqlite.org/cves.html) confirms fixes CVE-2025-3277/29087 and 29088/52099 in 3.49.1, CVE-2025-6965 in 3.50.2, FTS5 CVE-2025-7709 in 3.50.3, 2026-11822/11824 in 3.53.2. Exposure depends on hostile SQL, DB inputs, and exact compiled optional extensions. [3.55.0 Dec 7](https://www.sqlite.org/changes.html) is current release candidate upgrade; run native DB migration and query-binding review, reject raw untrusted database/WAL and apply appropriate [official defense settings](https://www.sqlite.org/security.html). Exact vendor backports not established.
- Opus 1.3.1 (2019) predates many fixes. [Official 1.6.1](https://opus-codec.org/downloads/) stable Jan 2026, no exact affected 1.3.1 version range established in [upstream advisory view](https://github.com/xiph/opus/security/advisories) and release history. Network-facing decoder reason to plan upgrade; do not infer vulnerability absence or conflate separate opusfile/libopusenc.
- MbedTLS 3.6.8 includes [Nov 2026 security fixes](https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.8); 3.6.x support stops 28 March 2027. Plan upstream/vendor-supported MbedTLS 4.1.x LTS migration; do not swap incompatible crypto providers without testing.
- SRTP 2.7 vendor fork: Cisco [GHSA-6m4c-fvfp-623v](https://github.com/cisco/libsrtp/security/advisories/GHSA-6m4c-fvfp-623v) is upstream 2.8.0-specific, earlier releases explicitly unaffected because feature absent. Confirm no vendor backport of implicated feature; review safe upgrade to [2.8.3](https://github.com/cisco/libsrtp/releases/tag/v2.8.3) which also includes bounds checks. Reverify target MbedTLS and package linkage.
- SDK 5.5.52 is after fixed 5.5.42 [mediastreamer2 advisory](https://github.com/BelledonneCommunications/linphone-sdk/security/advisories/GHSA-xw78-wmhr-gww5) and 5.5.7 [bZRTP advisory](https://github.com/BelledonneCommunications/linphone-sdk/security/advisories/GHSA-7gjm-4676-rhrj). Verify these exact fixes retained in assembled source and do not substitute experimental 5.6 alpha. Version does not establish general security.

Remaining gates: actual patched native XML integration, ABI/feature tests, review dependency maintenance/backports across all network-exposed components, complete corresponding-source and licenses, final platform and device checks. No claim of release security based on successful previous host smoke.
