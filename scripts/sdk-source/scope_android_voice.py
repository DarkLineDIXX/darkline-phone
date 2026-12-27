#!/usr/bin/env python3
"""Metadata-only review seed for Linphone Android voice build controls. NOT approval."""
import json
import sys
from pathlib import Path
import materialize_sdk_source as acquisition
import verify_sdk_source as pinned

# Explicit candidates in priority groups, not a complete CMake call/link graph.
GROUPS = {
    "p0_arm64_control": """
CMakeLists.txt
CMakePresets.json
.gitmodules
LICENSE.txt
bctoolbox/cmake/BCToolboxCMakeUtils.cmake
bctoolbox/cmake/BCGitVersion.cmake
bctoolbox/cmake/gitversion.h.in
cmake/LinphoneSdkUtils.cmake
cmake/Options.cmake
cmake/CheckBuildToolsAndroid.cmake
cmake/CheckBuildToolsCommon.cmake
cmake/PlatformAndroid.cmake
cmake/PlatformCommon.cmake
cmake/TasksAndroid.cmake
cmake/ExternalDependencies.cmake
cmake/BCProjects.cmake
cmake/toolchains/toolchain-android-arm64.cmake
cmake/toolchains/toolchain-android-common.cmake
cmake/Android/gdbserver/CMakeLists.txt
cmake/Android/gdbserver/gdb.setup.in
cmake/Android/strip.sh.cmake
""",
    "p0_component_descriptors": """
bctoolbox/CMakeLists.txt
belle-sip/CMakeLists.txt
belr/CMakeLists.txt
ortp/CMakeLists.txt
mediastreamer2/CMakeLists.txt
liblinphone/CMakeLists.txt
msaaudio/CMakeLists.txt
mswebrtc/CMakeLists.txt
bzrtp/CMakeLists.txt
bctoolbox/cmake/BCToolboxConfig.cmake.in
bctoolbox/cmake/FindMbedTLS.cmake
bctoolbox/cmake/FindDecaf.cmake
""",
    "p1_android_packaging": """
cmake/Android/GradleClean.cmake
cmake/Android/CopyLibs.cmake
cmake/Android/GenerateSDK.cmake
cmake/Android/gradle/LinphoneSdkManifestNoVideo.xml.cmake
cmake/Android/gradle/build.gradle.cmake
cmake/Android/gradle/gradle.properties.cmake
cmake/Android/gradle/upload.gradle.cmake
cmake/Android/gradle/wrapper/gradle-wrapper.properties
cmake/Android/gradlew
cmake/Android/cpufeatures/CMakeLists.txt
cmake/Android/support/CMakeLists.txt
""",
    "p1_generated_java_jni": """
liblinphone/wrappers/java/CMakeLists.txt
liblinphone/wrappers/java/genwrapper.py
liblinphone/wrappers/java/java_class.mustache
liblinphone/wrappers/java/java_enum.mustache
liblinphone/wrappers/java/java_enum_old.mustache
liblinphone/wrappers/java/java_interface.mustache
liblinphone/wrappers/java/java_interface_stub.mustache
liblinphone/wrappers/java/jni.mustache
liblinphone/wrappers/java/proguard.mustache
liblinphone/wrappers/java/tombstone.proto
liblinphone/tools/abstractapi.py
liblinphone/tools/genapixml.py
liblinphone/tools/lpconfig_items.py
liblinphone/tools/metadoc.py
liblinphone/tools/metaname.py
""",
    "p1_non_media_runtime": """
liblinphone/share/CMakeLists.txt
liblinphone/share/rootca.pem
liblinphone/share/cpim_grammar.belr
liblinphone/share/ics_grammar.belr
liblinphone/share/identity_grammar.belr
liblinphone/share/mwi_grammar.belr
""",
    "p2_additional_abis": """
cmake/toolchains/toolchain-android-armv7.cmake
cmake/toolchains/toolchain-android-x86.cmake
cmake/toolchains/toolchain-android-x86_64.cmake
""",
    "conditional_external_glue": """
cmake/Modules/FindBCToolbox.cmake
cmake/Modules/FindBZRTP.cmake
cmake/Modules/FindBelleSIP.cmake
cmake/Modules/FindBelr.cmake
cmake/Modules/FindCpuFeatures.cmake
cmake/Modules/FindLibLinphone.cmake
cmake/Modules/FindMediastreamer2.cmake
cmake/Modules/FindOrtp.cmake
cmake/Modules/FindSupport.cmake
cmake/Autotools/Autotools.cmake.in
cmake/Autotools/CMakeLists.txt
cmake/Autotools/build.sh.cmake
cmake/Autotools/configure.sh.cmake
cmake/Autotools/install.sh.cmake
""",
}
FIRST = {
    "external/mbedtls": "TLS signaling: ENABLE_MBEDTLS=ON",
    "external/srtp": "SRTP media: ENABLE_SRTP=ON",
    "external/opus": "Opus voice interoperability: ENABLE_OPUS=ON",
    "external/speex": "Retain Speex DSP/codec: ENABLE_SPEEX=ON",
    "external/decaf": "Retain default Decaf crypto/ZRTP pending verification: ENABLE_DECAF=ON, ENABLE_ZRTP=ON",
}
CONDITIONAL = {
    "external/jsoncpp": "Vendor native inventory includes JsonCpp; inspect actual SDK target graph.",
    "external/libxml2": "XML parser; minimal upstream preset disables XML2, confirm SIP behavior and target graph.",
    "external/zlib": "Compression dependency; minimal preset disables ZLIB, verify actual graph.",
    "external/xerces-c": "Default XERCESC on; inspect generator/wrapper requirements.",
    "external/sqlite3": "Conditional SDK database storage; application archive separate.",
    "external/soci": "Conditional SDK storage adapter.",
    "bcmatroska2": "MKV path; proposed off only after testing WAV peer-player/mixed recording.",
}
EXCLUDED = {
    "bcg729": "G729/G729B_CNG", "external/bv16-floatingpoint": "BV16", "external/codec2": "CODEC2",
    "external/gsm": "GSM", "external/opencore-amr": "AMRNB/AMRWB", "external/vo-amrwbenc": "AMRWB",
    "external/aom": "VIDEO/AV1", "external/dav1d": "VIDEO/AV1", "external/libvpx": "VIDEO/VPX",
    "external/openh264": "VIDEO/OPENH264", "external/libjpeg-turbo": "VIDEO/JPEG",
    "external/libyuv": "VIDEO/LIBYUV", "external/zxing-cpp": "VIDEO/QRCODE",
    "external/openldap": "LDAP (override Android preset default ON)",
    "external/liboqs": "PQCRYPTO", "external/rnnoise": "RNNOISE (Android preset OFF)",
    "external/hidapi": "HIDAPI (Android preset OFF)", "msoboe/oboe": "OBOE (Android preset OFF)",
    "belle-sip/tester/cpp-httplib": "UNIT_TESTS/TESTS_COMPONENT",
}

def make_scope(tree, manifest):
    indexed = acquisition.checked_tree(tree, manifest)
    groups = {}
    seen = set()
    deny_dirs = {"ios", "macos", "windows", "desktop", "test", "tests", "tester", "wrappertests", "docs", "demo", "samples", "assets", "rings"}
    for group, path_list in GROUPS.items():
        entries = []
        for path in path_list.split():
            pinned.require(path in indexed and path not in seen, "Missing or duplicate exact-tree candidate")
            seen.add(path)
            item = indexed[path]
            pinned.require(item["type"] == "blob" and item["mode"] in {"100644", "100755"}, "Non-regular candidate")
            pinned.require(not any(part.casefold() in deny_dirs for part in Path(path).parts), "Out-of-scope directory")
            pinned.require(not any(s.casefold() in acquisition.DENIED_SUFFIXES for s in Path(path).suffixes), "Blocked asset path")
            entries.append({"path": path, "git_blob_sha": item["sha"], "size": item["size"],
                            "eligible_under_current_path_policy": acquisition.eligible(item),
                            "reviewed": False, "required_for_build_proven": False})
        groups[group] = entries
    links = pinned.validate_manifest(manifest)
    pinned.require(set(links) == set(FIRST) | set(CONDITIONAL) | set(EXCLUDED), "Incomplete exact gitlink classification")
    phases = {}
    for name, choices in (("first_review", FIRST), ("conditional_review", CONDITIONAL), ("exclude_under_proposed_profile", EXCLUDED)):
        phases[name] = [{"path": path, "commit": links[path]["commit"], "source_git_url": links[path]["source_git_url"],
                         "reason": why if choices is not EXCLUDED else "Keep " + why + " OFF; validate target closure.",
                         "reviewed": False, "submodule_tree_verified": False, "link_requirement_verified": False}
                        for path, why in sorted(choices.items())]
    rows = [row for group in groups.values() for row in group]
    return {"schema": 1, "kind": "android-voice-build-control-candidates-not-approval", "upstream_commit": pinned.COMMIT,
            "evidence": "Exact upstream Git tree metadata plus previously reviewed configuration; no new source blob fetched.",
            "scope_note": "Control-plane review seed only; native source closure and indirect dependencies not proven.",
            "candidate_file_count": len(rows), "candidate_bytes": sum(row["size"] for row in rows),
            "currently_path_eligible_count": sum(row["eligible_under_current_path_policy"] for row in rows),
            "groups": groups, "gitlink_candidates": phases,
            "blocked_artifacts": [{"path": "cmake/Android/gradle/wrapper/gradle-wrapper.jar",
                                   "reason": "Unreviewed binary; do not fetch. Replace with verified Gradle or generate wrapper locally."}],
            "source_files_materialized": False, "source_package_complete": False, "public_release_approved": False}

if __name__ == "__main__":
    try:
        manifest = pinned.parse_json((Path(__file__).resolve().parents[2] / "docs/linphone-5.5.52-source-manifest.json").read_bytes())
        data = sys.stdin.buffer.read(pinned.MAX_TREE + 1)
        pinned.require(len(data) <= pinned.MAX_TREE, "Tree exceeds metadata limit")
        print(json.dumps(make_scope(pinned.parse_json(data), manifest), indent=2, sort_keys=True))
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        print("SDK scope generation failed: " + str(error), file=sys.stderr)
        raise SystemExit(1)
