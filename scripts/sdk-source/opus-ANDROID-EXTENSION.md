# Opus fixed-point ARM64 source extension

Pinned exact vendor commit `f86ad14bbbe9644efee876ebb73a5931b25c4627`. Prior generic floating-point source batch omitted the SILK fixed-point sources needed by SDK `OPUS_FIXED_POINT=ON`, producing CMake Generate failure `silk/fixed/LTP_analysis_filter_FIX.c`. Reviewed exact vendor `silk/fixed`, `silk/arm`, `celt/arm` and root CELT metadata. Selected 47 production C/H paths for all 23 fixed SILK implementation files, relevant headers, ARM64/NEON CELT/SILK and `celt/static_modes_fixed.h`. Vendor CMake selects ARMv7 assembly only for armv7, not arm64; no ARMv7 assembly, x86/MIPS, NE10, music/audio, test/demo files selected. Existing generic source `COPYING`, `LICENSE_PLEASE_READ.txt`, `AUTHORS` remain required notices. The old workspace loss interrupted the source acquisition before network approval decision, so it has no verified materialized bytes. The exact manifest was restored matching its previous SHA256; next CI must retrieve and verify bytes:

```sh
mkdir -p .source-cache
python scripts/sdk-source/opus-android-extension-acquire.py
python scripts/sdk-source/opus-android-extension-acquire.py --retrieve .source-cache/opus-android-extension
python scripts/sdk-source/mbedtls-component-cache.py .source-cache/opus-android-extension
```

Merge only these verified source paths with the existing exact Opus generic batch in a separate derived build tree. Do not overwrite generic cache receipts or include unverified files. SDK/Opus Android compile closure is not yet proven; add additional reviewed source only if actual compiler diagnostics require it.
