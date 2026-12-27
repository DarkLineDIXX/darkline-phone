# Mbed TLS 3.6.8 ARM64 Android build recovery

The earlier target source/package and logs were lost when the workspace reset. Exact reviewed input manifest restored byte-for-byte; `mbedtls-android-arm64-provenance.json` records historical observed archive hashes and target checks only, not current materialized artifacts. Repeat source acquisition and offline verification as in `mbedtls-FULL-BUILD.md`.

```sh
base="$PWD/.source-cache/mbedtls-full"
ndk=/path/to/verified/android-ndk-r30
prefix="$PWD/.source-cache/tooling/android-arm64-mbedtls"
export PYTHONDONTWRITEBYTECODE=1
cmake -G Ninja -S "$base/source" -B "$base/android-arm64-build" \
 -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
 -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-21 -DANDROID_STL=c++_shared \
 -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
 -DCMAKE_INSTALL_PREFIX="$prefix" -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF \
 -DGEN_FILES=OFF -DUNSAFE_BUILD=OFF -DUSE_STATIC_MBEDTLS_LIBRARY=ON \
 -DUSE_SHARED_MBEDTLS_LIBRARY=OFF -DDISABLE_PACKAGE_CONFIG_AND_INSTALL=OFF
cmake --build "$base/android-arm64-build" --parallel 3
cmake --install "$base/android-arm64-build"
mkdir -p "$base/consumer"
cp scripts/sdk-source/mbedtls-full-host-smoke.c "$base/consumer/"
cp scripts/sdk-source/mbedtls-full-smoke.CMakeLists.txt "$base/consumer/CMakeLists.txt"
cmake -G Ninja -S "$base/consumer" -B "$base/android-link-consumer" \
 -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
 -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-21 \
 -DANDROID_STL=c++_shared -DMbedTLS_DIR="$prefix/lib/cmake/MbedTLS"
cmake --build "$base/android-link-consumer"
```

Historical exact NDK r30 `30.0.16248370`, Clang21/CMake4.5.1/Ninja1.13.2 build passed 118/118 steps, all five installed target static libraries (113 members) ELF64/AArch64. Imported package linked a synthetic consumer, interpreter `/system/bin/linker64`, only Android system NEEDED libraries `libm.so`, `libdl.so`, `libc.so`, LOAD 0x4000 (16 KiB), not executed. Native API21 matched actual previous SDK compiler target; app min29 stays unchanged. CI must regenerate metadata, hashes and proof; no Android runtime/SDK final/APK claims.
