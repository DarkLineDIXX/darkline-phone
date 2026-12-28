# DarkLine Phone 1.1.0

## Русский

- Один компактный универсальный APK для Android 10 и новее: ARM64, ARMv7, x86 и x86_64. Размер проверенной сборки без подписи — около 28 МБ (27 937 993 байта вместо 599 179 668 байт в 1.0).
- Новый интерфейс: светлая, тёмная и AMOLED-темы, компактная клавиатура, три раздела для звонков, контактов и архивированных сообщений. Обновлены настройки и быстрые переходы.
- Удаление последней цифры и очистка номера используют нативный Android-контрол с полноценными действиями доступности; проверены два отдельных удаления, очистка и обычное касание.
- SIP-движок и его библиотеки удалены. Видеосвязь открывается через Google Meet после выбора пользователя; приложение не обещает прямой видеозвонок по произвольному номеру.
- Локальные архивированные/импортированные аудиосообщения сохраняются, доступны для чтения, экспорта и явного удаления. Добавлены статусы непрослушанных и прослушанных сообщений, совместимость со старым архивом/резервными копиями.
- Правила звонков корректно принимают время в формате 8:00 и 08:00; расширено локальное определение по меткам/маскам. Добавлены подсказки по системным ограничениям назначения звонилки.
- Диагностика: локальный отчёт, защита экрана предпросмотра, явное согласие на экспорт/передачу. Отчёт не отправляется автоматически.
- Обновление сохраняет прежнее имя `DarkLine-Phone.apk`, пакет `com.darkline.phone` и увеличивает код версии с 1 до 2. Установка подтверждается пользователем Android. Передача по действующему публичному серверу обновлений проверяется только после публикации актуального стабильного релиза.

Инженерная проверка исходного кода версии 1.1.0 прошла на Android 10 (API 29) и Android 17.2 (API 37.2) в изолированных x86_64-эмуляторах: базовые проверки, диагностика, конфиденциальность, восстановление после завершения процесса, локальные архивы и четыре визуальных варианта. Чистая автономная сборка из архива исходников воспроизвела APK байт-в-байт. Итоговые проверки подписанного обновления фиксируются отдельно в `release-build-provenance.json`. Физические смартфоны и реальные вызовы через оператора/Google Meet в этих испытаниях не проверялись. Android по-прежнему ограничивает запись обычных SIM-звонков; универсальная запись обеих сторон разговора без системных прав не обещается.

## English

- One lean universal APK for Android 10 and newer, covering ARM64, ARMv7, x86 and x86_64. The independently verified unsigned build is about 28 MB (27,937,993 bytes vs 599,179,668 bytes in 1.0).
- Redesigned light, dark and AMOLED UI, compact keypad, calls/contacts/archived messages navigation and settings.
- Native Android keypad erase and clear control with accessible named actions; two distinct erases, clear and ordinary touch are tested.
- Removed the SIP engine and its libraries. Video calling opens Google Meet through a user-selected handoff, not a direct-number calling API.
- Existing local and imported audio archives remain readable/exportable and explicitly removable, with unread/listened states and legacy backup migration.
- Improved rule time parsing, local caller labels/masks, role onboarding, and a local opt-in diagnostic report with protected preview and explicit export/share.
- The single `DarkLine-Phone.apk` filename, package `com.darkline.phone`, and increased version code 2 support the normal user-confirmed Android upgrade path. Live public-update download testing requires the genuine published stable release.

Actual 1.1 source-engineering acceptance passed on isolated x86_64 Android API 29 and API 37.2 emulators, including diagnostics, privacy, process-death recovery, local archive migration and four real UI variants. The independently rebuilt offline source-archive APK was byte-identical. Actual signed in-place upgrade results are recorded separately in `release-build-provenance.json`. Physical smartphones and real carrier/Meet calls were not exercised. Android's restrictions on ordinary SIM-call recording remain; universal two-sided recording is not claimed.

## Source / Исходный код

App source is GPL-3.0; upstream projects retain their own licenses. The matching source-only archive, selected original third-party notices, APK checksum and signed-build verification provenance accompany this release. No Linphone SDK or SIP native runtime is distributed. External library sources are tied to exact reviewed selected artifact bytes; byte-identical recompilation of every upstream binary is not claimed.

- Check `DarkLine-Phone.apk.sha256` or `SHA256SUMS` before installing.
- `DarkLine-Phone-1.1.0-corresponding-source.tar.gz` contains the app source and reviewed corresponding third-party source inputs.
- See `THIRD_PARTY_NOTICES.txt` and `release-build-provenance.json` for the exact source/build evidence.
