# DarkLine Phone 1.1.2

## Русский

### Новый тестовый стенд
- В локальном наборе номера введите **123456789**. Это зарезервированный код отладочной лаборатории; реальный звонок не создаётся.
- 21 сценарий интерфейса вызова, ручные поля вымышленного контакта и второго абонента, предзаполненные примеры, таймер 0–300 секунд и отмена. Входящий, исходящий, удержание, второй вызов, DTMF, маршруты, состояния без SIM/роли и другие сценарии используют общий экран звонка с изолированными тестовыми действиями. Реальный вызов имеет приоритет; таймер отменяется при уходе приложения с экрана. Это не эмуляция реальной сети оператора.
- Видеозаставка: выбор локального видео, глобальный фон и переопределение по номеру, fit/fill, полноэкранный беззвучный предпросмотр с локальными кнопками, безопасная замена недоступного файла обычным фоном. Видео на заблокированном экране не показывается.
- Шумоподавление: отдельный добровольный тест локального микрофона до трёх секунд, системный эффект доступен только при поддержке аудиосессии; регулируемая программная обработка сравнивает локальный образец, не меняя SIM-разговор и не затрагивая другие приложения. Запись не сохраняется и не передаётся.

### Интерфейс и обмен
- Более компактная клавиатура, размещение кнопок и выбор SIM, контекстные действия журнала, группировка вызовов по дате с точным временем, компактная навигация по алфавиту контактов.
- Переработанный экран обновлений и визуальная читаемость тёмной/AMOLED-темы.
- Выбираемые действия Telegram, WhatsApp и Google Meet проверяют реальные зарегистрированные Android-контактные действия для выбранного номера. Если подходящего обработчика нет, переход в профиль/приложение обозначен отдельно; прямой вызов, наличие аккаунта и результат не гарантируются.
- Личная визитка: вручную заполняемые собственные поля, зашифрованное локальное хранение Android Keystore, предпросмотр выбранных полей, QR, vCard и совместимый NFC-обмен между устройствами с DarkLine. NFC включается отдельно на срок до 60 секунд; передача не шифруется и не аутентифицирует получателя. На несовместимых устройствах используются QR/vCard.
- Раздел «О приложении»: версия, код сборки, разработчик, лицензия, идентификатор пакета, отпечаток фактического сертификата и официальные ссылки. Технические правовые документы обновлены; ознакомление с редакцией 2 не означает согласие на отправку данных. Отдельная форма DP-DIAG-6 для добровольных тест-отчётов без данных третьих лиц остаётся той же.

### Совместимость и проверка
Один APK, Android 10+, без root. Приложение использует Android Telecom для обычных SIM-вызовов. Автоматическая двусторонняя запись SIM и голосовой автоответчик с передачей приветствия не реализованы. Имя пакета com.darkline.phone и ранее используемый сертификат сохранены; код версии 4.

Объём проверок этого выпуска целевой: компиляция, JVM-тесты, lint, точные исходники и зависимости, выбранные новые функции на Android 10 и API 37.2, подписанное обновление с публичной 1.1.1 на API 37.2. Не заявляются полный повтор всех предыдущих тестов, отдельная автономная пересборка, реальные вызовы/передача отчётов, физический NFC/микрофон, реальные сторонние аккаунты и совместимость с каждым телефоном. Подробности проверенных байтов и тестов — в приложенных материалах выпуска.

При интеграции согласован тип DTMF с системным API; тест отладочной лаборатории проверяет, что внешний ACTION_DIAL не открывает её, а локальный ввод открывает.

В тесте визитки устранён лишний импорт Compose; проверка исключённых полей сохранена.

Локаль теста микрофона теперь читается из конфигурации Compose; при ошибке Lint сборка выводит только идентификаторы и расположение замечаний, сохраняя остановку проверки.

Лаборатория ожидает подтверждённого отсутствия реального вызова до запуска симуляции; ненаблюдаемое состояние не открывает тестовый звонок.

Проверка упакованных NFC/HCE-возможностей учитывает официальный формат вывода AAPT2 с отступами; требования к необязательности NFC и разрешениям не изменены.

При тестировании журнала настоящий компонент интерфейса получает синтетические события в памяти, без записи в системный CallLog; клавиатура, контакты и обновления проверяются в штатном приложении. Остальные независимые проверки выполняются по одному разу при безопасной чистоте тестовой среды; при любой ошибке выпуск не разрешается.

## English

- Local reserved keypad code **123456789** opens the debug lab, never a real call; 21 synthetic call UI scenarios, editable default test contacts, 0–300s foreground countdown, isolated local controls and priority for real calls.
- Local incoming video selection and silent full-screen preview with fit/fill and safe fallback; no video on the locked-call UI. Separate opt-in three-second microphone test with supported binary platform noise suppressor and a local adjustable software preview, not cellular or third-party app audio.
- Revised keypad, SIM controls, date-grouped call history, long-press actions, contact alphabet index, dark/AMOLED updater readability.
- Capability-aware native contact actions for Telegram, WhatsApp and Google Meet where the installed app exposes the exact action; profile/app fallback is labeled separately, no universal direct-call guarantee.
- Editable encrypted local business card, selected-field preview, QR/vCard, compatible foreground NFC exchange for up to 60 seconds (not authenticated/encrypted; no universal receiving-phone promise).
- About screen and app metadata, updated technical RU/UZ information and renewed local acknowledgement; the pinned per-report DP-DIAG-6 remains unchanged.

Android 10+, one APK, no root, same application ID and signing certificate, version code 4. Focused verification covers compile/JVM/lint, source/dependencies, selected changed-function Android tests and signed upgrade from 1.1.1. No physical NFC/microphone, external calls/mail delivery, full prior regression or independent offline rebuild is claimed. Cellular recording and in-call answering-machine greeting injection remain unavailable.
