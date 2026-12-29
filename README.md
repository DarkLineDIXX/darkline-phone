<p align="center">
  <img src="docs/assets/darkline-phone-banner.svg" alt="DarkLine Phone — native, local-first Android dialer" width="100%" />
</p>

<h1 align="center">DarkLine Phone</h1>

<p align="center"><strong>Ваши звонки. Ваши правила. Ваши данные.</strong><br/>Your calls. Your rules. Your data.</p>

<p align="center">
  <a href="#русский">Русский</a> · <a href="#english">English</a> ·
  <a href="https://github.com/DarkLineDIXX/darkline-phone/releases/latest">Latest release</a> ·
  <a href="docs/legal/README.md">Legal / Документы</a> ·
  <a href="https://github.com/DarkLineDIXX/darkline-phone/actions">CI</a>
</p>

> **[Скачать последнюю опубликованную версию / Download the latest published version](https://github.com/DarkLineDIXX/darkline-phone/releases/latest/download/DarkLine-Phone.apk)**  
> Android 10+ · Один универсальный APK / One universal APK · GPLv3 · Без root / No root  
> [Файлы релиза, SHA-256, исходники / Release assets, SHA-256, source](https://github.com/DarkLineDIXX/darkline-phone/releases/latest)

> **Разработка 1.2.1 / 1.2.1 development:** [ТЗ Призма / Prism engineering scope](docs/DESIGN-1.2.1-PRISM.md). Ветка проверки предназначена только для инженерных тестов; не считать её опубликованным стабильным выпуском. Реальные входящие вызовы, датчик приближения, маски, SMS и Google-синхронизация требуют отдельного аппаратного испытания. Публичный выпуск приостановлен до разрешения проблемы Play Protect и отдельного подтверждения. / Verification is for engineering only, not a stable release. Physical acceptance is required; public distribution is paused pending the Play Protect issue and separate release approval.

> [Локализация и голосовые эталоны / Localization and voice references](docs/LOCALIZATION.md) · [RU/EN voice references](docs/VOICE-REFERENCE.md)

---

## Русский

DarkLine Phone — бесплатная звонилка Android с открытым исходным кодом без рекламы и обязательного аккаунта. Звонки идут через Android Telecom и вашего оператора.

| Раздел | Возможности ветки 1.1 |
|---|---|
| Телефония | Системная роль звонилки; входящие/исходящие, журнал, контакты, набор номера, T9 и быстрый набор, две SIM при поддержке устройства. |
| Фильтрация | Правила и маски номеров, локальные списки, журнал решений, ручная проверка. Ручной Twilio CNAM для подходящих номеров США при собственных реквизитах. Центральной базы номеров нет. |
| Медиа | Локальные импортированные записи и архив, параметры хранения, видеозаставка и голосовые объявления при поддержке системы. |
| Оформление | Material 3, светлая, тёмная и AMOLED-темы. |
| Новое в 1.1.2 | Группы вызовов по датам, редактор личной визитки (QR/vCard/совместимый NFC), отладочная лаборатория с 21 сценарием и таймером. Локальный тест микрофона и беззвучный предпросмотр видеозаставки. |
| Данные | Локальные настройки и резервные копии, обновления через GitHub, диагностика с предпросмотром и отдельным добровольным согласием. |

**Ограничения:** автоматическая двухсторонняя запись SIM-звонков и голосовой автоответчик с передачей приветствия не реализованы. Встроенный SIP-движок из 1.0 удалён в 1.1. Возможности сторонних приложений, видеовызовов и операторов зависят от их собственных API и устройства; внешние приложения не контролируются DarkLine Phone. Не полагайтесь на приложение как на единственный способ экстренной связи.

### Установка

1. Скачайте [официальный APK](https://github.com/DarkLineDIXX/darkline-phone/releases/latest/download/DarkLine-Phone.apk).
2. Установите штатным установщиком Android. Для обновления официальной версии используйте APK с прежней подписью, не удаляя приложение.
3. Назначьте DarkLine Phone системным приложением «Телефон», а при необходимости отдельно включите роль фильтрации. Разрешения выдаются по назначению функций.

Контрольные суммы, соответствующие исходники и уведомления сторонних компонентов доступны на странице каждого релиза. Промежуточные debug APK не предназначены для повседневной установки.

### Проверки и документы

- [1.1.0](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.0): универсальный APK без SIP, [результаты выпуска](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.0).
- [1.1.1](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.1): правовой экран/диагностика, [целевые проверки и подписанное обновление](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52292003787). Полный повтор старых тестов и физическое тестирование каждого выпуска не заявлены.
- **1.1.2:** при наличии этой версии локальный код набора `123456789` открывает лабораторию, а не реальный вызов. [Видеофон](docs/VIDEO-BACKGROUND.md) и [внешние звонки / локальный микрофон](docs/PROVIDER-CALLS-AND-NOISE-PREVIEW.md). Физические NFC, микрофон и внешние звонки зависят от устройства и сервиса.
- Для каждого следующего выпуска смотрите его собственные release notes и происхождение сборки; результаты старой версии не переносятся автоматически.
- [Правовые документы (RU/UZ)](docs/legal/README.md) · [Политика конфиденциальности](docs/legal/privacy.md) · [Условия](docs/legal/terms.md) · [История изменений](CHANGELOG.md) · [Безопасность](SECURITY.md).

### Разработка

JDK 21, Android SDK 37.2, Build Tools 36.0.0, Gradle Wrapper из проекта. Точные версии — в [модуле приложения](app/build.gradle.kts).

```bash
git clone https://github.com/DarkLineDIXX/darkline-phone.git
cd darkline-phone
./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Для Windows используйте `gradlew.bat`. [Тестирование](docs/TESTING.md) и [историческое ТЗ 1.0](docs/SPEC-RU.md) — для разработчиков, не описание всех актуальных функций. Предложения можно вносить через [Issues](https://github.com/DarkLineDIXX/darkline-phone/issues). Используйте только синтетические тестовые данные; не публикуйте реальные номера, контакты, записи или ключи.

---

## English

DarkLine Phone is a free, open-source Android dialer with no ads or mandatory account. Cellular calls use Android Telecom and the user's carrier.

| Area | Features in the 1.1 line |
|---|---|
| Telephony | Default dialer; incoming/outgoing calls, history, contacts, keypad, T9, speed dial, dual SIM where supported. |
| Screening | Number rules and masks, local lists and decision log, manual test. Optional manual Twilio CNAM for supported US numbers using the user's own credentials. No central number database. |
| Media | Local imported recordings and archive, retention settings, call video background and caller announcements where supported. |
| Appearance | Material 3, light, dark and AMOLED themes. |
| New in 1.1.2 | Date-grouped calls, editable personal card (QR/vCard/compatible NFC), debug lab with 21 scenarios and timer, local microphone test and silent incoming-video preview. |
| Data | Local settings and backups, GitHub updates, diagnostics with exact preview and separate voluntary report consent. |

**Limits:** automatic two-sided cellular recording and in-call answering-machine greeting injection are not implemented. The bundled SIP engine from 1.0 was removed in 1.1. Third-party calling apps, video calls and carrier capabilities depend on their own APIs and the device; DarkLine Phone does not control other apps. Do not rely on the app as your sole emergency communication method.

### Install

Download the [official APK](https://github.com/DarkLineDIXX/darkline-phone/releases/latest/download/DarkLine-Phone.apk). Install through Android's package installer. Update the official app in place without uninstalling, using the same signing certificate. Set DarkLine Phone as the default Phone app; enable call screening separately if needed. Checksums, corresponding source, notices and release-specific verification evidence are on each release page.

### Verification and development

- [1.1.0](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.0): universal package without the SIP engine.
- [1.1.1](https://github.com/DarkLineDIXX/darkline-phone/releases/tag/v1.1.1): legal screens/diagnostic consent; [focused CI and signed upgrade](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52292003787). Full prior regression and physical-device testing are not claimed for each release.
- **1.1.2:** local dial code `123456789` opens the lab, never a real call. See [video background](docs/VIDEO-BACKGROUND.md) and [provider calls / microphone preview](docs/PROVIDER-CALLS-AND-NOISE-PREVIEW.md); physical NFC, microphone and external call behavior depend on device and service.
- Use each release's own evidence; older results are not guarantees for new versions.
- [Legal documents (RU/UZ)](docs/legal/README.md) · [Privacy](docs/legal/privacy.md) · [Terms](docs/legal/terms.md) · [Changelog](CHANGELOG.md) · [Security](SECURITY.md).

JDK 21, Android SDK 37.2, Build Tools 36.0.0 and the checked-in Gradle Wrapper. Use the build commands above; `gradlew.bat` on Windows. [Testing](docs/TESTING.md) and the [historical 1.0 specification](docs/SPEC-RU.md) are engineering references, not a current feature guarantee. Submit reproducible reports using synthetic data only.

---

## License / Лицензия

[GPL-3.0](LICENSE) applies to the project's own code. Third-party components retain their respective licenses; the exact release source and notices are distributed alongside the APK. / Собственный код проекта распространяется по GPL-3.0, сторонние компоненты — по своим лицензиям. Соответствующие исходники и уведомления публикуются вместе с APK.

<p align="center"><img src="docs/assets/darkline-phone-logo.svg" alt="DarkLine Phone brand mark" width="54" /></p>
