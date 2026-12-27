# Mbed TLS 3.6.8 full production build recovery

The previously verified cloud workspace was lost. The exact reviewed manifest was restored from fresh pinned metadata and matches its former SHA256 (`972c6db881b3c20e061d1a721777650f4459fead86bad1a82ac279a05dd3df59`). Source bytes, per-file SHA256/size records, artifact files and raw logs were lost; `mbedtls-full-provenance.json` is **historical evidence only**, not a substitute for a fresh materialized source provenance. It records only hashes/results observed before loss. The immutable source manifest identifies 324 regular C/H/build/notice paths (317 vendor, 7 framework), vendor commit `bd38a8932dd6ffb12d5916e6303115456f3346f1`, nested framework commit `ced31491c5ec907a6be533512f19dc1779230ac1`. Previously materialized 8,070,543 bytes and canonical content digest `2d8e3f7facb2dae64b9c66a7f3d2dd0adb0542c834366bdfbe057fae82853f51`.

## Reproduce safely

```sh
mkdir -p .source-cache
python scripts/sdk-source/mbedtls-full-acquire.py
python scripts/sdk-source/mbedtls-full-acquire.py --retrieve .source-cache/mbedtls-full
python scripts/sdk-source/mbedtls-component-cache.py .source-cache/mbedtls-full
base="$PWD/.source-cache/mbedtls-full"
export PYTHONDONTWRITEBYTECODE=1
cmake -S "$base/source" -B "$base/host-build" \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_INSTALL_PREFIX="$base/host-install" -DENABLE_TESTING=OFF \
  -DENABLE_PROGRAMS=OFF -DGEN_FILES=OFF -DUNSAFE_BUILD=OFF \
  -DUSE_STATIC_MBEDTLS_LIBRARY=ON -DUSE_SHARED_MBEDTLS_LIBRARY=OFF \
  -DDISABLE_PACKAGE_CONFIG_AND_INSTALL=OFF
cmake --build "$base/host-build" --parallel 3
cmake --install "$base/host-build"
python scripts/sdk-source/mbedtls-component-cache.py "$base"
mkdir -p "$base/consumer"
cp scripts/sdk-source/mbedtls-full-host-smoke.c "$base/consumer/"
cp scripts/sdk-source/mbedtls-full-smoke.CMakeLists.txt "$base/consumer/CMakeLists.txt"
cmake -S "$base/consumer" -B "$base/consumer-build" \
  -DMbedTLS_DIR="$base/host-install/lib/cmake/MbedTLS" -DCMAKE_BUILD_TYPE=Release
cmake --build "$base/consumer-build"
(cd "$base/consumer-build" && ./mbedtls_full_host_smoke)
```

Historical host CMake 4.5.1/GCC14.2 x86_64 configure/build/install all exit 0. Installed-package synthetic consumer exited zero, printed Mbed TLS 3.6.8 full static host smoke PASS. Vendor `MBEDTLS_THREADING_ALT` is required: supply proper callbacks before PSA crypto initialization; otherwise PSA init -144. Synthetic test uses real host pthread callbacks, and pinned BCToolbox separately provides its own callbacks. Use fresh CI artifacts as authoritative. No upstream tests, certificates or media retrieved. Preserve vendor and framework dual Apache-2.0/GPL-2.0-or-later notices, Everest Apache-2.0, p256-m dual license and per-file notices.
