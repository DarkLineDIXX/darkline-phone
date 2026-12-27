# JsonCpp 1.9.5 – first exact native component pilot

Pinned source: [Linphone vendor fork](https://gitlab.linphone.org/BC/public/external/jsoncpp/-/tree/dadce78005ba1147c3f840167123d66e76e9707f), commit `dadce78005ba1147c3f840167123d66e76e9707f`, matching the SDK 5.5.52 gitlink. The corresponding upstream GitHub tree request failed (422), and the BelledonneCommunications GitHub repo did not resolve (404). Vendor GitLab API did resolve. A complete exact tree was enumerated, three pages of 100, 100 and 73 entries. The vendor commit HTTP endpoint was rate limited; the tree and each file HEAD/GET nevertheless returned the full pinned commit identity.

Exact `LICENSE` verified from tree and HEAD before downloading: size 2714, Git blob SHA1 `c41a1d1c77489b0f4a72e6443e530bf34751f1f3`, SHA256 `cec0db5f6d7ed6b3a72647bd50aed02e13c3377fd44382b96dc2915534c042ad`. It permits MIT use and a public-domain alternative in jurisdictions recognizing it. Retain its MIT copyright and permission notice, and AUTHORS, in eventual source/notice package.

Only 28 explicitly allowlisted regular text code/build/notice files totaling 252625 bytes were materialized. All had mode 100644 in live tree. For every file, HEAD supplied exact commit, path, blob, SHA256 and size; GET identity and decoded bytes were independently checked using SHA1 Git blob hash and SHA256; UTF-8 and no binary NUL verified. No external fixtures, test code, media or archives were fetched. See `jsoncpp-pilot-provenance.json` for all exact file hashes. Retrieval can be reproduced with:

```sh
python scripts/sdk-source/jsoncpp_pilot.py # offline dry run, only reviewed list
python scripts/sdk-source/jsoncpp_pilot.py --retrieve /tmp/reviewed-jsoncpp-new
```

## Actual host build
Host x86_64 Linux, g++ Debian 14.2.0-19, GNU ar 2.44. CMake initially absent; host static library first built directly from the three production C++ files using C++11/O2/PIC. Original local synthetic test confirmed nested parsing, malformed input rejection and write/parse roundtrip. It exited 0 and printed **JsonCpp 1.9.5 host smoke PASS**.

```sh
src=/tmp/reviewed-jsoncpp-new/source
build=/tmp/reviewed-jsoncpp-new/host-build
mkdir "$build"
for name in json_reader json_value json_writer; do
  c++ -std=c++11 -O2 -fPIC -I"$src/include" -c "$src/src/lib_json/$name.cpp" -o "$build/$name.o"
done
ar rcs "$build/libjsoncpp.a" "$build/json_reader.o" "$build/json_value.o" "$build/json_writer.o"
c++ -std=c++11 -O2 -I"$src/include" scripts/sdk-source/jsoncpp_host_smoke.cpp "$build/libjsoncpp.a" -o "$build/jsoncpp_host_smoke"
"$build/jsoncpp_host_smoke"
```

Observed SHA256 of archive: `6d7a9210e329fb81758fd4f2fa40d20d98b7a317dc4b702b1c9c38ecf2d700d8`. Observed SHA256 of ELF smoke executable: `348eac06816c1047b9ef87b234db0f52ef92de87d7e05a5907c54bc5807682ef`. These are host pilot output digests, not promised reproducible across toolchains.

## Verified follow-up CMake configure/build

The pinned production CMake controls specify CMake validated policy floor 3.8 and oldest/newest policy range through 3.13.2. Root `CMakeLists.txt` enables tests by default; `src/CMakeLists.txt` only descends into upstream test runner and tests when `JSONCPP_WITH_TESTS` enabled. Examples similarly gated. No download/FetchContent/ExternalProject invocation present in reviewed CMake controls. A later verification using the approved official CMake 4.5.1 binary configured and built this exact source set on the host using:

```sh
cmake -S "$src" -B "$build/cmake" -DCMAKE_BUILD_TYPE=Release \
  -DJSONCPP_WITH_TESTS=OFF -DJSONCPP_WITH_POST_BUILD_UNITTEST=OFF \
  -DJSONCPP_WITH_EXAMPLE=OFF -DBUILD_SHARED_LIBS=OFF \
  -DBUILD_STATIC_LIBS=ON -DBUILD_OBJECT_LIBS=OFF
cmake --build "$build/cmake"
```

The exact command completed with target `jsoncpp_static` and exit 0. Only an old-policy deprecation warning was observed. Linking the same local synthetic smoke test against the CMake-built static archive again printed `JsonCpp 1.9.5 host smoke PASS`. SHA256 static archive: `861f91ce4d2e6fb8cbe4a8bd55303cb0313aadea22b8aca21361dcc80cbaa55d`; linked smoke binary: `799a3158bfacb940c99b3abc38b9e3b4a3e482acb255f61a905d2099f4a88f40`. Android configuration, Android ABIs, Linphone SDK integration, exact AAR link provenance and complete corresponding source remain entirely unverified. The eight-component wave is not complete; JsonCpp is only the first successfully acquired and compiled host component.
