# DarkLine Phone 1.0.0

Ваши звонки. Ваши правила. Ваши данные.

## Русский

**Android 10+ · один APK · без root · Material 3 · RU/EN.**

- Системная звонилка, контакты, журнал, клавиатура 3×4, T9 и быстрый набор.
- Настраиваемая фильтрация звонков, локальные метки и журнал решений; доступность внешнего АОН зависит от провайдера.
- Голосовой SIP-клиент для совместимых серверов, с защищённым транспортом по умолчанию; запись и автоответчик доступны только на поддерживаемых медиаканалах.
- Зашифрованный локальный архив, настройки хранения и резервные копии с предпросмотром восстановления. Настроенная политика хранения применяется и без открытия архива; избранные записи и приветствия сохраняются.
- Уведомления о телефонных вызовах не содержат имени, номера или аккаунта звонящего; данные остаются в интерфейсе самого вызова.
- Светлая, тёмная и AMOLED-темы, голосовые объявления, настройки уведомлений и локальная персонализация. Telegram и WhatsApp открываются как внешние приложения.
- Обновления через GitHub Releases. Android запрашивает подтверждение установки.

### Установка

Скачайте **DarkLine-Phone.apk**, проверьте SHA-256 и подпись, установите через штатный установщик Android и назначьте приложением «Телефон» по умолчанию. Роль фильтрации включается отдельно. Не отключайте штатную телефонию для экстренных вызовов. Постоянный публичный отпечаток сертификата SHA-256: `4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415`.

### Проверки и ограничения

Инженерные проверки на Android 10 (API 29) и API 37.2 используют изолированные синтетические эмуляторы. На исходниках `cd900d80b9c6eaa7dfa5d683993578109c1f4867` подтверждены четыре ABI, 100 JVM-тестов и по 21 успешному выполнению инструментальных тестов (19 уникальных методов) на каждом API, включая интерфейс, локальные SIP-вызовы, восстановление после перезапуска, фоновое соблюдение срока хранения и проверку состава уведомлений без данных абонента. Повторная чистая сборка из точного архива исходников также прошла все четыре ABI и оба эмулятора; побайтовая идентичность APK/AAR не заявляется. Точный подписанный APK, результаты его проверок и контрольные суммы фиксируются в `sdk-build-provenance.json` и `SHA256SUMS`. Физические устройства, операторы, Bluetooth, датчики, акустическое шумоподавление и универсальная двусторонняя запись SIM-звонка **не подтверждены**. Поддержка зависит от Android, модели, оператора и SIP-сервера. Доступ к записи и автоответчику ограничен разрешёнными аудиоканалами. Соблюдайте местные условия уведомления/согласия при записи.

## English

**Android 10+ · one APK · no root · Material 3 · Russian/English.**

DarkLine Phone provides a system dialer, contacts, history, T9, configurable call screening, local labels, a secure-by-default SIP voice client, supported recording and answering-machine media paths, encrypted local archives and backups, background enforcement of the selected retention policy (preserving favorite entries and greetings), generic carrier-call notifications without caller identity, themes and personalization. Updates are distributed through GitHub Releases. Android phone and screening roles are separate. Real carrier calls, physical OEM/Bluetooth behavior, acoustics, universal two-sided cellular recording and arbitrary SIP providers are not verified. The engineering tests on source revision `cd900d80b9c6eaa7dfa5d683993578109c1f4867` passed 100 JVM cases and 21 successful instrumentation executions (19 unique methods) on each disposable API29/API37.2 emulator, including retention enforcement, generic carrier notification contents, UI, local test SIP calls and backup recovery after a real process restart.

A clean rebuild from the exact archived source also passed all four ABIs and both emulators; byte-identical AAR/APK reproduction is not claimed.

Install the APK only after checking the published SHA-256 and signing certificate. Do not replace the system emergency-call path. The exact build and device-test scope are described in `sdk-build-provenance.json`.

## Corresponding source / Исходный код и лицензии

The APK, corresponding-source archive **DarkLine-Phone-1.0.0-corresponding-source.tar.gz**, **THIRD_PARTY_NOTICES.txt**, build provenance and **SHA256SUMS** are available together on this GitHub Release, at no additional charge. The app's own code is GPLv3. The combined SDK preserves applicable AGPLv3/GPLv3 and other component-specific license terms. Source access and notices accompany the object code. Build independently modified versions using the included instructions and your own signing key; the project's private signing key is not required to install a separately signed modified version.

**Примечание / Note:** В файле THIRD_PARTY_NOTICES.txt сохранены исторические пометки инженерной проверки для подтверждения точных байтов; фактический объём выпуска определяется итоговой проверкой и sdk-build-provenance.json, без утверждения всеобщей юридической или патентной чистоты. The notice file retains historical engineering-review labels for byte-level provenance; the final preflight and sdk-build-provenance.json establish the actual release scope, not blanket legal or patent clearance.

Additional exact source access, including preferred source forms and general-purpose tools:

- **RNNoise:** [vendor source checkout](https://gitlab.linphone.org/BC/public/external/rnnoise/-/tree/d107462bff3bcda43d8115487959d1e66da905dc), [README](https://gitlab.linphone.org/BC/public/external/rnnoise/-/blob/d107462bff3bcda43d8115487959d1e66da905dc/README), [exact conversion script](https://gitlab.linphone.org/BC/public/external/rnnoise/-/blob/d107462bff3bcda43d8115487959d1e66da905dc/torch/rnnoise/dump_rnnoise_weights.py) and [model/generator source tree](https://gitlab.linphone.org/BC/public/external/rnnoise/-/tree/d107462bff3bcda43d8115487959d1e66da905dc/torch). Included C/H build inputs are supplied. Exact original model archive SHA-256 `0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37` (preferred checkpoint and generated sources): [Linphone](https://download.linphone.org/files/rnnoise_data-0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37.tar.gz), [Xiph](https://media.xiph.org/rnnoise/models/rnnoise_data-0a8755f8e2d834eff6a54714ecc7d75f9932e845df35f8b59bc52a7cfe6e8b37.tar.gz), [upstream BSD-3-Clause/CC0 grant](https://github.com/xiph/rnnoise/issues/284#issuecomment-7873150126). BSD-3-Clause is selected for the included model. No rights claim is made for unrelated training data.
- **Android NDK r30 (30.0.16248370):** [official distribution](https://developer.android.com/ndk/downloads), [exact prebuilt notices and source manifests](https://android.googlesource.com/toolchain/prebuilts/ndk/r30/+/92537cd408ece74f1a3d0fe608932c14221e796e), [exact LLVM tree including libc++, libc++abi, libunwind, compiler-rt](https://android.googlesource.com/toolchain/llvm-project/+/9f872551d3c681d06fd303b36f16ed5c274735eb), [Android LLVM build controls and patches](https://android.googlesource.com/toolchain/llvm_android/+/9e20ac0b949feedcfe3da791189310f6ebcbc7a8). Original notices and pinned manifests are included.
- **[libphonenumber 9.0.46](https://github.com/google/libphonenumber/tree/15ae408750dccae67aad8a4ecae13a014da7d3d2):** exact source and metadata XML/generator controls. Generated serialized databases may be regenerated; they are not a substitute for source.
- **[AndroidX graphics-path 1.1.0](https://android.googlesource.com/platform/frameworks/support/+/1c44f0be720ff16cd30357ad2375239bf97a1da8/graphics/graphics-path)** and [matching AndroidX build tree](https://android.googlesource.com/platform/frameworks/support/+/1c44f0be720ff16cd30357ad2375239bf97a1da8/). Exact Kotlin and native C++/CMake inputs are included.
- **SQLite 3.55.0:** [official amalgamation](https://sqlite.org/2026/sqlite-amalgamation-3550000.zip), [exact official source check-in](https://sqlite.org/src/info/c63252be05c68d554991a6c822b67595ea358916c16f2c27d1c611000e56a985), [source tree](https://sqlite.org/src/dir?ci=c63252be05c68d554991a6c822b67595ea358916c16f2c27d1c611000e56a985). Original public-domain core and vendor build-wrapper notices are preserved.
- A pinned Gradle wrapper distribution and standard tooling are described in the source project. The verified external source lock records exact source identities and relevant artifact versions.

Source access is available under [GPLv3 §6(d)](https://www.gnu.org/licenses/gpl-3.0.html#section6) and applicable [AGPLv3](https://www.gnu.org/licenses/agpl-3.0.html) terms. The distributor is responsible for maintaining required equivalent no-charge access, including the exact source directions above. Retain component-specific copyright, patent grants, conditions and disclaimers; no worldwide patent freedom-to-operate guarantee is made.

Report bugs using synthetic numbers or data only. Never publish real numbers, recordings, keys, passwords or SIP credentials in issues.
