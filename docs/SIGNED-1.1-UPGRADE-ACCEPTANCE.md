# Actual signed upgrade acceptance (1.0 → 1.1)

This check is a **non-publishing Android runtime test** of the exact official
1.0 APK and exact already statically verified signed 1.1 universal APK. It may run
only on a fresh, disposable GitHub Actions Android 10/API29 or API37.2 x86_64
emulator; run separately for both APIs. It requires no private signing key or
credentials. Use the previously built same package/version but different
signer debug APK only as a negative control; it may never be installed
successfully or executed.

```sh
python3 -B scripts/release11/test_signed_upgrade_acceptance.py
python3 -B scripts/release11/signed_upgrade_acceptance.py \
  --api 29 \
  --old-apk "$RUNNER_TEMP/dlp-1.0/DarkLine-Phone.apk" \
  --new-apk "$RUNNER_TEMP/dlp-1.1-signed/DarkLine-Phone.apk" \
  --wrong-apk app/build/outputs/apk/debug/app-debug.apk \
  --abi-proof "$RUNNER_TEMP/dlp-1.1-static-proof.json" \
  --source-commit "$SOURCE_SHA" \
  --checkout "$PWD" \
  --tools "$ANDROID_HOME/build-tools/36.0.0" \
  --output "$RUNNER_TEMP/dlp-1.1-upgrade-29.json"
```

The old APK must be the genuine public asset from v1.0.0: exactly 599179668
bytes and SHA-256
`ae9e7dff4e08a99864d3c21420b242930fdd1e41fa1b65aed1962db009950edb`.
The expected owner certificate is fixed to the original release. The
project's independent universal proof binds the new APK bytes, v2 and v3
signatures, and ZIP alignment before this runtime check begins.

The script refuses an AVD with an installed DarkLine package, installs the
actual 1.0 APK, verifies its installed base.apk SHA, and assigns both roles
only once. It seeds a vibration preference (opposite the original setting),
a fictional exact-number rejection rule, a private fictional local label,
and a fictional speed dial through actual signed-app UI. All four markers
are read back before the first replacement, then after higher-version
`adb install -r`, after same-version signed reinstallation, and after a
same-version wrong-signer replacement attempt rejected by Android. At
each phase, the verified base.apk hash, unchanged app UID, and existing
DIALER/CALL_SCREENING role holders are positively observed. The test never
uninstalls, clears app data, directly reads private storage, starts a real
call, looks up a number online, or re-grants roles following an upgrade.

The fresh output JSON is written only after all checks succeed. Only text
evidence, never either APK, should be retained as a verification artifact.
A failure is not an upgrade pass and must not be converted into a claim.

This pre-publication check demonstrates actual same-signer replacement 1.0→1.1, not the live built-in updater download (which must be tested after the public 1.1 release), not physical
Infinix acceptance, not SIP recording/credential/backup archive migration,
and not a claim that every device or application preference is verified.
The local fixture tests check the parser and proof gates, not real Android
runtime.
