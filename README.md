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
> **Проект в разработке. Стабильный APK ещё не опубликован.**  
> **Development in progress. No stable APK has been published.**  
> A public release requires verified native dependencies, corresponding source, signing and Android acceptance. Physical-device support is documented separately.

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

### Статус разработки и проверки

| Проверка | Подтверждённый результат |
|---|---|
| Android-сборка, unit-тесты, Lint | [CI приложения с собственным SDK](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) прошёл без возврата к SDK поставщика. |
| Четыре ABI | [Нативная сборка и локальный AAR](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) прошли для arm64-v8a, armeabi-v7a, x86 и x86_64; подтверждена связь AAR с исходниками и результатами сборки. |
| Android 10 и API 37.2 | [Приёмка с этим AAR](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) прошла на обоих эмуляторах: UI, изолированный SIP-стенд и восстановление зашифрованных резервных копий. |
| Состав и исходники | [Инженерная инвентаризация](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344): 110 компонентов графа, 73 уникальных файла артефактов зависимостей, 74 наблюдения артефактов, 40 нативных записей в неподписанном APK. Архив исходников создан и повторно проверен; полнота соответствующих исходников и лицензии ещё не утверждены. |
| Подпись | [Конфигурация стабильного ключа и ожидаемый сертификат проверены в CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52126341020). Готовый APK этим прогоном не подписан. |
| Публичный релиз | Не готов: остаются лицензионная приёмка, полный комплект соответствующих исходников и уведомлений, финальная проверка подписанного APK и обновления. Физические телефоны ещё не испытаны. |

Результаты относятся к конкретным прогонам, а не гарантируют работоспособность более поздних изменений. Текущие проверки — [GitHub Actions](https://github.com/DarkLineDIXX/darkline-phone/actions); журнал и стоп-условия — [VERIFICATION](docs/VERIFICATION.md), [RELEASE-READINESS](docs/RELEASE-READINESS.md). Эмуляторные тесты используют синтетические данные и локальную тестовую АТС, не реальную сеть оператора.

### Установка

На данный момент стабильного установочного APK нет. После завершения приёмки официальный подписанный APK и контрольные суммы будут доступны в разделе [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases). Промежуточные артефакты CI и debug-сборки не предназначены для повседневного использования.

При наличии утверждённого релиза: проверьте подпись/контрольную сумму, установите APK штатным установщиком Android, назначьте DarkLine Phone приложением «Телефон» по умолчанию и предоставьте только необходимые разрешения. Роль фильтрации включается отдельно. Не заменяйте рабочую звонилку неподтверждённой сборкой.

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

### Development and verification status

| Check | Verified outcome |
|---|---|
| Android build, unit tests, Lint | [App CI with the source-built SDK](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) passed without falling back to the supplier SDK. |
| Four native ABIs | [Offline native build and local AAR packaging](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) passed for arm64-v8a, armeabi-v7a, x86 and x86_64; the AAR was bound to reviewed sources and native-build receipts. |
| Android 10 and API 37.2 | [Acceptance using that exact AAR](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344) passed on both emulators: UI, isolated SIP and encrypted backup recovery. |
| Inventory and source | [Engineering inventory](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344): 110 graph components, 73 unique dependency artifact files, 74 artifact observations and 40 native entries in the unsigned APK. A source-only engineering archive was built and reopened successfully. Corresponding-source completeness and licensing have not yet been approved. |
| Signing | [Stable signing-key configuration and expected certificate checked in CI](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52126341020). This run did not sign a finished APK. |
| Public release | Not ready: license acceptance, complete corresponding source/notices and final signed-APK/update checks remain. Physical handsets have not yet been tested. |

Results apply to specific runs, not all later changes. Follow [GitHub Actions](https://github.com/DarkLineDIXX/darkline-phone/actions); see [VERIFICATION](docs/VERIFICATION.md) and [RELEASE-READINESS](docs/RELEASE-READINESS.md) for evidence and gates. Emulator acceptance uses synthetic data and a local test PBX, not real carrier networks.

### Installation

There is no stable installation APK today. Once acceptance is complete, the official signed APK and checksums will be published in [GitHub Releases](https://github.com/DarkLineDIXX/darkline-phone/releases). Intermediate CI artifacts and debug builds are for engineering only.

When an approved release becomes available: verify its signature/checksum, use the Android package installer, choose DarkLine Phone as the default Phone app and grant only required permissions. Enable screening separately. Do not replace a working dialer with an unverified build.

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
