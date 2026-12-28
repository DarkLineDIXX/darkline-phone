<p align="center">
  <img src="docs/assets/darkline-phone-banner.svg" alt="DarkLine Phone — native, local-first Android dialer" width="100%" />
</p>

<h1 align="center">DarkLine Phone</h1>

<p align="center">
  <strong>Ваши звонки. Ваши правила. Ваши данные.</strong><br/>
  Your calls. Your rules. Your data.
</p>

<p align="center">
  <a href="#русский">Русский</a> · <a href="#english">English</a> ·
  <a href="https://github.com/DarkLineDIXX/darkline-phone/actions">CI / Actions</a> ·
  <a href="https://github.com/DarkLineDIXX/darkline-phone/releases">Releases</a>
</p>

> [!IMPORTANT]
> **Стабильная версия 1.0.0 опубликована.** [Скачать APK](https://github.com/DarkLineDIXX/darkline-phone/releases/download/v1.0.0/DarkLine-Phone.apk) · [Релиз, исходники и SHA-256](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0)  
> **Stable version 1.0.0 is published.** [Download APK](https://github.com/DarkLineDIXX/darkline-phone/releases/download/v1.0.0/DarkLine-Phone.apk) · [Release, source and checksums](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0)  
> Verified on Android 10 and API 37.2 emulators; physical handsets and carrier-specific behavior have not yet been verified.

---

## Русский

DarkLine Phone — независимая звонилка Android с открытым кодом: от обычного набора номера и истории вызовов до расширенных правил фильтрации, SIP-телефонии и безопасного локального архива. Цель проекта — заменить штатную звонилку там, где Android разрешает это, сохраняя надёжность вызовов и контроль пользователя.

**Один APK · Android 10+ (API 29) · без root · Material 3 · RU/EN · GPL-3.0**

### Возможности

| Раздел | Что предусмотрено в приложении |
|---|---|
| Телефония | Системная роль звонилки, входящие и исходящие вызовы, журнал, контакты, классическая клавиатура 3×4, T9 и быстрый набор; две SIM, если доступны телефонные аккаунты. |
| Антиспам и АОН | Настраиваемые правила номера и префикса, условия и исключения, локальные метки, журнал решений, проверка правил на примере. Стороннее АОН зависит от доступных ролей и интеграций. |
| SIP-телефония | Собственный голосовой SIP-клиент для совместимого сервера: регистрация, входящие и исходящие, DTMF, удержание и аудиомаршруты; TLS/SRTP по умолчанию. |
| Записи и автоответчик | Локальный архив, настройки автозаписи, приветствия и правила автоответчика для доступных аудиоканалов. Обычная SIM-запись обеих сторон не гарантируется. |
| Персонализация | Material 3, светлая, тёмная и AMOLED-темы, голосовые объявления, локальная видеозаставка и доступные жесты. Telegram/WhatsApp — переходы в установленные приложения, а не перехват их звонков. |
| Данные и обновления | Зашифрованные резервные копии с предпросмотром восстановления и опциональным архивом записей; проверка обновлений GitHub Releases и установка по подтверждению пользователя. |

Это обзор направления и текущего кода, а не гарантия доступности всех функций на любом устройстве. Полный перечень требований и критерии приёмки: [ТЗ 1.0](docs/SPEC-RU.md).

### Совместимость и приватность

- Минимальная версия — Android 10; роли телефона и фильтрации назначаются отдельно через Android. SIM, Bluetooth, операторские функции и датчики зависят от конкретного устройства.
- Контакты и системный журнал остаются в Android. Правила, метки, чувствительные настройки, записи и SIP-данные хранятся локально; SIP-пароли не включаются в переносимые резервные копии.
- Нет обязательного аккаунта DarkLine, рекламы или обязательной телеметрии. Интернет нужен для SIP, выбранных сетевых интеграций и обновлений. Используемый SIP-сервер обрабатывает данные звонков по своим правилам.
- Android не даёт обычной сторонней звонилке универсального доступа к медиаканалу SIM. При отсутствии поддерживаемого аудиопути запись и собственный автоответчик недоступны. Записывайте разговоры только с соблюдением применимых требований и уведомлением/согласием, когда они необходимы.
- SIP — клиент, не оператор связи. Поддержимость проверяется с конкретным сервером. Экстренные вызовы должны идти через системную телефонию.

### Подтверждённые результаты версии 1.0.0

| Проверка | Подтверждённый результат |
|---|---|
| Сборка, unit-тесты, Lint | [Выпускной CI 1.0.0](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52218230211) прошёл с собственным SDK, без возврата к SDK поставщика. |
| Четыре ABI | Проверены нативные сборки arm64-v8a, armeabi-v7a, x86 и x86_64, происхождение локального AAR и содержимое APK. |
| Android 10 и API 37.2 | Приёмка работающего интерфейса, восстановления резервных копий, локального SIP-стенда и приватности на экране блокировки; финальная подписанная сборка устанавливалась на обоих эмуляторах. |
| Состав и исходники | 110 компонентов графа, 73 уникальных артефакта, 74 наблюдения артефактов и 40 нативных записей; опубликованы точный архив соответствующих исходников, уведомления и происхождение сборки. Это не заявление о всеобщем лицензионном заключении. |
| Подпись | Проверены v2/v3, сертификат, целостность APK и установка; повторная установка сохранила тестовую настройку, APK с другой подписью был отклонён. |
| Публичный релиз | [v1.0.0](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0): шесть опубликованных файлов сверены с проверенными байтами. Обновление до более высокой версии и физические телефоны ещё не проверены. |

Результаты относятся к конкретным прогонам, а не гарантируют работоспособность более поздних изменений. Текущие проверки — [GitHub Actions](https://github.com/DarkLineDIXX/darkline-phone/actions); журнал и стоп-условия — [VERIFICATION](docs/VERIFICATION.md), [RELEASE-READINESS](docs/RELEASE-READINESS.md). Эмуляторные тесты используют синтетические данные и локальную тестовую АТС, не реальную сеть оператора.

### Установка

Скачайте [официальный APK версии 1.0.0](https://github.com/DarkLineDIXX/darkline-phone/releases/download/v1.0.0/DarkLine-Phone.apk) (около 571 МиБ). Контрольные суммы, архив соответствующих исходников и уведомления находятся на [странице релиза](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0). Промежуточные артефакты CI и debug-сборки не предназначены для повседневного использования.

Установите APK штатным установщиком Android, назначьте DarkLine Phone приложением «Телефон» по умолчанию и предоставьте необходимые разрешения. Роль фильтрации включается отдельно. Установленный 1.0 имеет предел загрузки обновления 220 МиБ; переход на будущую 1.1 планируется ручной установкой подходящего APK поверх 1.0 без удаления данных. Не устанавливайте файлы из непроверенных источников.

### Сборка для разработчиков

Используется JDK 21 (как в CI), Android SDK **37.2**, Build Tools **36.0.0** и Gradle Wrapper из репозитория. Точные версии закреплены в [конфигурации проекта](build.gradle.kts) и [модуле приложения](app/build.gradle.kts).

```bash
git clone https://github.com/DarkLineDIXX/darkline-phone.git
cd darkline-phone
./gradlew --no-daemon --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

На Windows используйте `gradlew.bat`. Debug APK создаётся в `app/build/outputs/apk/debug/` только для разработки. Базовая проверка разрешает закреплённую зависимость SDK поставщика. Отдельный [инженерный CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) собрал собственный SIP SDK и проверил приложение с ним на обоих эмуляторах. Для локального source-SDK режима нужны соответствующие AAR, SHA-256, POM и доказательство происхождения. Этот инженерный результат сам по себе не разрешает публикацию. Подробности: [SIP Source Build](docs/SIP-SOURCE-BUILD.md), [тестирование](docs/TESTING.md).

### Документация и участие

| Документ | Назначение |
|---|---|
| [SPEC-RU](docs/SPEC-RU.md) | Требования и критерии приёмки 1.0 |
| [SIP](docs/SIP.md) | Настройка SIP, условия безопасности, ограничения |
| [TESTING](docs/TESTING.md) · [VERIFICATION](docs/VERIFICATION.md) | Валидация и подтверждённые результаты |
| [RELEASE-READINESS](docs/RELEASE-READINESS.md) · [LICENSE-RELEASE](docs/LICENSE-RELEASE.md) | Условия допуска к выпуску |
| [SECURITY](SECURITY.md) · [CHANGELOG](CHANGELOG.md) | Сообщения об уязвимостях, история изменений |

Предложения и исправления приветствуются через [Issues](https://github.com/DarkLineDIXX/darkline-phone/issues) и [Pull Requests](https://github.com/DarkLineDIXX/darkline-phone/pulls). Указывайте модель, версию Android, ревизию и безопасный способ воспроизведения. Для тестов используйте вымышленные номера, записи и тестовые SIP-аккаунты; не публикуйте реальные номера, пароли, ключи или записи разговоров.

---

## English

DarkLine Phone is an independent, open-source Android dialer covering everyday calling, call history, advanced screening, SIP voice and secure local archives. Its goal is to replace the stock dialer where Android permits, with user control and reliable calling as priorities.

**One APK · Android 10+ (API 29) · no root · Material 3 · RU/EN · GPL-3.0**

### Features

| Area | What the application provides or targets |
|---|---|
| Telephony | System dialer role, incoming and outgoing calls, history, contacts, classic 3×4 keypad, T9 and speed dial; dual SIM where phone accounts are available. |
| Screening and caller ID | Configurable number/prefix rules, conditions and exceptions, local labels, decision log and rule preview. External caller databases depend on available Android roles and supported integrations. |
| SIP voice | A voice SIP client for a compatible server: registration, incoming/outgoing calls, DTMF, hold and audio routing; TLS/SRTP by default. |
| Recording and voicemail | Local archive, automatic recording preferences, greetings and answering-machine rules for supported media paths. Universal two-sided SIM recording is not guaranteed. |
| Personalization | Material 3, light, dark and AMOLED themes, caller announcements, local video background and supported gestures. Telegram/WhatsApp links open installed apps; they do not intercept calls. |
| Data and updates | Encrypted backups with restore preview and an optional recording archive; GitHub Releases update checks and user-confirmed installation. |

This describes the product direction and current code, not a promise that every feature works on every handset. The complete requirements and acceptance criteria are in the [1.0 specification (RU)](docs/SPEC-RU.md).

### Compatibility and privacy

- Minimum Android version is 10. Dialer and call-screening roles are granted separately by Android; SIM, Bluetooth, carrier services and sensors depend on the device.
- Contacts and call history remain in the Android system stores. Rules, labels, sensitive preferences, recordings and SIP data are stored locally; SIP passwords are excluded from portable backups.
- No mandatory DarkLine account, advertising or required telemetry. Network access is needed for SIP, enabled network integrations and update checks. Your configured SIP server handles call data according to its own policies.
- A third-party Android dialer does not have universal access to cellular call audio. SIM recording and a local answering machine are unavailable without a supported media path. Observe applicable recording requirements and provide notice or obtain consent where required.
- DarkLine is a SIP **client**, not a phone service provider. Verify compatibility with your server. Emergency calls must use system telephony.

### Verified 1.0.0 release

| Check | Verified outcome |
|---|---|
| Build, unit tests, Lint | [The 1.0.0 release CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52218230211) passed with the source-built SDK and no supplier fallback. |
| Four native ABIs | Native builds for arm64-v8a, armeabi-v7a, x86 and x86_64, local AAR provenance and APK contents were verified. |
| Android 10 and API 37.2 | UI, backup recovery, isolated SIP and lock-screen privacy acceptance; the final signed build installed on both emulators. |
| Inventory and source | 110 graph components, 73 unique artifacts, 74 artifact observations and 40 native entries; exact corresponding-source archive, notices and build provenance are published. This is not a blanket legal clearance claim. |
| Signing | V2/v3 certificate and APK integrity verified; same-version reinstall retained a test setting and a wrong-signer APK was rejected. |
| Public release | [v1.0.0](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0): all six published assets matched the tested bytes. A higher-version update and physical handsets have not yet been verified. |

Results apply to specific runs, not all later changes. Follow [GitHub Actions](https://github.com/DarkLineDIXX/darkline-phone/actions); see [VERIFICATION](docs/VERIFICATION.md) and [RELEASE-READINESS](docs/RELEASE-READINESS.md) for evidence and gates. Emulator acceptance uses synthetic data and a local test PBX, not real carrier networks.

### Installation

Download the [official version 1.0.0 APK](https://github.com/DarkLineDIXX/darkline-phone/releases/download/v1.0.0/DarkLine-Phone.apk) (about 571 MiB). Checksums, corresponding source and notices are on the [release page](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.0.0). Intermediate CI artifacts and debug builds are for engineering only.

Use the Android package installer, choose DarkLine Phone as the default Phone app and grant required permissions. Enable screening separately. Version 1.0 has a 220 MiB update download limit; the planned first upgrade to 1.1 will use manual installation of the correct compatible APK over 1.0 without uninstalling. Never install unverified files.

### Developer build

Use JDK 21 (the CI version), Android SDK **37.2**, Build Tools **36.0.0** and the checked-in Gradle Wrapper. Exact versions are pinned in [project configuration](build.gradle.kts) and [the app module](app/build.gradle.kts).

```bash
git clone https://github.com/DarkLineDIXX/darkline-phone.git
cd darkline-phone
./gradlew --no-daemon --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

On Windows use `gradlew.bat`. The debug APK under `app/build/outputs/apk/debug/` is for development only. Baseline checks resolve the pinned supplier SDK. A separate [engineering CI run](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) has built the source SDK and tested the app with it on both emulators. The local source-SDK mode requires the matching AAR, SHA-256, POM and provenance. Engineering success is not release approval. See [SIP Source Build](docs/SIP-SOURCE-BUILD.md) and [testing](docs/TESTING.md).

### Documentation and contributions

See the [1.0 specification](docs/SPEC-RU.md), [SIP guide](docs/SIP.md), [verification history](docs/VERIFICATION.md), [release acceptance](docs/RELEASE-READINESS.md), [license release gates](docs/LICENSE-RELEASE.md), [security policy](SECURITY.md) and [changelog](CHANGELOG.md).

Suggestions and changes are welcome through [Issues](https://github.com/DarkLineDIXX/darkline-phone/issues) and [Pull Requests](https://github.com/DarkLineDIXX/darkline-phone/pulls). Include the device model, Android version, revision and safe reproduction steps. Use synthetic numbers, recordings and test SIP accounts; never disclose real numbers, passwords, keys or call recordings. Report vulnerabilities privately when the repository supports it.

---

## License / Лицензия

[GPL-3.0](LICENSE) applies to DarkLine Phone's own source. Third-party components retain their respective copyright and licenses, including applicable GPLv3/AGPLv3 conditions for the SIP stack. Distribution requires complete notices and corresponding source for the exact native build. See [NOTICE](NOTICE.md), [SIP](docs/SIP.md) and [LICENSE-RELEASE](docs/LICENSE-RELEASE.md).

DarkLine Phone распространяет собственный код под GPL-3.0. Сторонние компоненты сохраняют свои лицензии и уведомления, включая применимые условия GPLv3/AGPLv3. Перед распространением единого APK необходимо подтвердить соответствующие исходники и лицензионные обязательства точной сборки.

<p align="center"><img src="docs/assets/darkline-phone-logo.svg" alt="DarkLine Phone brand mark" width="54" /></p>
