# DarkLine Phone

Open-source native Android dialer, call screening, SIP and personalization. **Development is in progress; there is no stable release yet.** The intended v1.0 requires the acceptance gates in [SPEC-RU.md](docs/SPEC-RU.md).

- Android 10+ (API 29), one APK, no root.
- Kotlin, Jetpack Compose Material 3, Russian and English.
- Local-first privacy; call screening, caller ID, recording and voicemail are subject to Android/provider capability. No claim of universal SIM call audio capture.
- Releases: [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases). A signed 1.0 APK will be published only after verification.

## Русский

DarkLine Phone — независимая нативная звонилка Android с открытым исходным кодом. Проект в разработке: пока стабильного APK нет. Основной приоритет — надёжные вызовы на максимально возможном числе устройств.

- Поддержка Android 10+, единый APK без root.
- Локальное хранение, RU/EN, Material 3, SIP и расширенные правила фильтрации.
- Возможности SIM-записи и автоответчика зависят от прошивки и доступа к медиаканалу. Приложение не обещает универсальную двухстороннюю запись.
- [Утверждённое ТЗ и критерии приёмки](docs/SPEC-RU.md).

## Build

Install JDK 17 or 21, Android SDK platform 37.2 and build-tools 36.0.0. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` (or `gradlew.bat` on Windows). CI is for internal verification, not a public app release.

## License

Project source: GPL-3.0. Dependencies remain under their respective licenses; the combined distribution must comply with those conditions. See `NOTICE.md` and `docs/SIP.md` for SIP details.
