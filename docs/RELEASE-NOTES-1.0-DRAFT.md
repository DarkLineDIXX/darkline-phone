# DarkLine Phone 1.0 — DRAFT / ЧЕРНОВИК

> **Не публичный релиз, не разрешение на выпуск. / Not a public release or release approval.**
>
> APK ещё не подписан и не опубликован. Этот текст подлежит обновлению после приёмки точной релизной сборки.

## Русский

DarkLine Phone — независимая звонилка Android с открытым кодом, рассчитанная на Android 10+ без root.

- Системная телефония, контакты, журнал, T9 и быстрый набор; доступные телефонные аккаунты и роли Android.
- Правила фильтрации, локальные метки, журнал решений и поддерживаемые интеграции АОН.
- Голосовой SIP-клиент с защищённым транспортом по умолчанию; запись и автоответчик на поддерживаемом медиаканале.
- Material 3, RU/EN, темы, озвучивание и персонализация.
- Зашифрованный локальный архив, резервные копии с предпросмотром восстановления и проверка обновлений через GitHub Releases.

**Проверено:** [инженерный CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) с собственным SIP SDK для четырёх ABI и приёмкой UI, SIP-стенда и резервных копий на Android 10/API 37.2. Физические SIM-звонки, Bluetooth, OEM-прошивки и произвольные SIP-провайдеры не проверены. Двусторонняя SIM-запись зависит от доступного аудиоканала.

**До выпуска:** утвердить лицензии и соответствующие исходники, подписать и проверить точный APK, пройти релизную приёмку и подтвердить обновление. Публикация только через [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases).

## English

DarkLine Phone is an independent, open-source dialer for Android 10+ without root.

- System telephony, contacts, history, T9 and speed dial; available Android phone accounts and roles.
- Screening rules, local labels, decision history and supported caller-ID integrations.
- SIP voice client with secure transport by default, recording and answering machine on supported media paths.
- Material 3, Russian/English, themes, announcements and personalization.
- Encrypted local archive, backups with restore preview and GitHub Releases update checks.

**Verified:** [engineering CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) with the source-built SIP SDK for four ABIs and UI, isolated SIP and backup acceptance on Android 10/API 37.2. Physical cellular calls, Bluetooth, different OEM firmware and arbitrary SIP-provider compatibility remain unverified. Two-sided SIM recording requires supported device/audio access.

**Before release:** approve licensing and corresponding source, sign and verify the exact APK, complete release acceptance and test the update path. Publication planned only via [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases).

## References / Ссылки

- [Release readiness](RELEASE-READINESS.md)
- [Verification record](VERIFICATION.md)
- [Licensing gates](LICENSE-RELEASE.md)
- [Signing configuration check](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52126341020) — configuration only, no signed APK.
