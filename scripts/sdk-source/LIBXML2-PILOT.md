# Pinned LibXML2 host pilot

The vendor GitLab commit `d6131eb375dd507006ed4d3541915cb1b3da5aa2` corresponds to the SDK's exact gitlink. Its original MIT-style Copyright and the GPL-2.0-or-later vendor CMake control are retained. Full runtime licensing, attribution and security review remains open.

111 exact source/build/notice paths, 6,325,520 bytes, selected from the reviewed production CMake source list and source headers. The isolated filtered Git protocol requested only the verified approved blob IDs and verified the complete received object set, Git SHA-1 and SHA-256. No archive, media, upstream XML test corpus or other unreviewed object was retrieved.

Reproduce acquisition (offline by default):

    python3 scripts/sdk-source/libxml2_acquire.py
    python3 scripts/sdk-source/libxml2_acquire.py --execute --destination reviewed-libxml2

Host CMake 4.5.1 / GCC 14.2.0 build:

    cmake -S reviewed-libxml2/source -B libxml-host -DBUILD_SHARED_LIBS=OFF -DENABLE_HTTP=OFF -DENABLE_FTP=OFF -DENABLE_MODULES=OFF -DENABLE_THREADS=ON -DCMAKE_BUILD_TYPE=Release
    cmake --build libxml-host --parallel
    gcc -O2 -Wall -Wextra -Werror -Ireviewed-libxml2/source/include -Ilibxml-host scripts/sdk-source/libxml2-host-smoke.c libxml-host/libxml2.a -lm -lpthread -ldl -o libxml-host/xml-smoke
    libxml-host/xml-smoke

Actual result: CMake configured, all 45 C production units compiled and static archive linked; original synthetic in-memory XML parse and malformed-data rejection passed, with NONET. Host archive and binary are not distributed. Android ABI linking and security/backport assessment of vendor version 2.9.10 remain mandatory before release. See libxml2-pilot-provenance.json.
