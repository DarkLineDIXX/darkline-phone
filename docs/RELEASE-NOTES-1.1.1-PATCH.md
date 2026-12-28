# DarkLine Phone 1.1.1

## Русский

- При первом обычном запуске и первом запуске после перехода на эту редакцию показывается отдельный экран ознакомления с условиями использования, ограничениями ранней версии, конфиденциальностью и лицензией. Ознакомление сохраняется локально и не является согласием на отправку данных. Обычные вызовы и системные действия набора не требуют прохождения этого экрана.
- В настройках появился раздел правовой информации с отдельными ссылками на документы GitHub; полные тексты не входят в APK. Информационная редакция для ограниченного тестирования не объявляет подтвержденной правомерность трансграничного хранения данных.
- Отправка добровольного тестового отчета через почтовое приложение требует отдельного подтверждения отсутствия данных третьих лиц и явного согласия DP-DIAG-6 для конкретного проверенного отчета. Отправки в фоне нет. Локальное сохранение ZIP доступно отдельно, без согласия на отправку.
- Добавлены подсказки о причинах недоступности отправки, повторная подготовка при ошибке, фиксация принятой редакции и объема диагностического отчета в черновике письма.
- Сохранены имя APK DarkLine-Phone.apk, пакет com.darkline.phone и прежний сертификат подписи. Код версии увеличен до 3.

Проверки этого небольшого обновления целевые: компиляция, JVM-тесты и lint, исходники и зависимости, проверка правового экрана и диагностики на Android 10 и Android 17.2, подписанное обновление с публичной 1.1.0 на Android 17.2. Воспроизводимая автономная пересборка и полный повтор всех функций не входят в объем этой проверки. Физические устройства, фактическая доставка почты, звонки операторов и сторонних сервисов в рамках данного выпуска не проверяются.

При проверке исправлена очистка тестового сценария при изменении Android Intent; поведение приложения и обязательные утверждения проверки не изменены.

## English

- Separate legal-information cards on first ordinary launch after installation/update, with locally stored acknowledgement that is not diagnostic consent. System dial and call paths are not gated.
- Settings provides links to separate online GitHub documents rather than packing full legal texts into the APK.
- User-initiated voluntary test report handoff requires separate confirmation of no third-party data and explicit per-report DP-DIAG-6 consent. The app opens a draft only; local ZIP export remains independent.
- Clear review/send status, retry on collection failure, and versioned consent evidence in the draft.
- Same APK filename, application ID and owner certificate; version code 3.

This patch verification targets the changed functionality and the signed upgrade from 1.1.0. The exact corresponding source and selected third-party notices are provided. A separate independent offline rebuild and a full repeat of all application functionality are not claimed. Physical-device testing and actual external calls or mail delivery are not claimed for this patch.
