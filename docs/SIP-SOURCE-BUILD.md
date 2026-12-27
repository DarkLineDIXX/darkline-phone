# SIP SDK: практический путь к выпуску из проверенных исходников

**Проект плана, не выполненная сборка и не лицензионное разрешение.** Цель: один Android APK с реальной SIP-телефонией и голосовым автоответчиком, без чужой музыки, с полным соответствующим исходным комплектом. Начальная точка: [проверенный source manifest](linphone-5.5.52-source-manifest.json), [лицензионные стоп-условия](LICENSE-RELEASE.md).

## 1. Выбрать способ получения соответствующих исходников

Предпочтительный кратчайший путь — точный комплект от производителя AAR, если он доступен:

- Maven: `org.linphone:linphone-sdk-android:5.5.52`, опубликованный SHA-256 `1bee87c68e4fc96b86f4d23ffe362bf37b3ea5c7a9defc56c87303f591855512`.
- Попросить/найти у производителя: Corresponding Source для именно этого SHA-256, полные native-компоненты, рекурсивные gitlinks, патчи и генераторы, actual CMake cache/flags и CI build provenance, полный набор licenses/notices для встроенных библиотек/кодеков, перечень включённых media/assets и разрешения. Запрос производителю отправлять только после согласия владельца проекта; здесь такого контакта не было.
- Java `sources.jar` из Maven **не** является полным комплектом. Если производитель не предоставляет подтверждённые данные либо AAR содержит неподтверждённые кодеки/медиа, перейти к своей сборке ниже. Не скачивать архивы, содержащие непроверенные защищённые звуковые материалы.

## 2. Собственная сборка: закрепить источники, не получить чужую музыку случайно

Весь upstream 5.5.52 — commit `40a0da77344ad3a25e2d71dd72154239ba4cb4fe`; metadata tree содержит 31 gitlink в основном дереве. Из дерева основного репозитория обнаружены 79 файлов с расширениями аудио/видео (включая демо-звонки и тестовые материалы). Нельзя делать обычный `git clone --recursive` или скачивать GitHub source ZIP: эти действия принесут не только код.

Алгоритм для будущего CI-job **prepare-source**:

1. Считать JSON manifest, проверить, что каждый gitlink исходного дерева совпадает с закреплённым commit и URL и что результат обращения к дереву не truncated. Для каждого реально необходимого submodule проверить аналогичное дерево, включая вложенные gitlinks. Несовпадение или недоступность exact revision прекращает сборку; не брать другой branch/tag.
2. До загрузки blobs построить список **разрешённых** путей/хешей: собственно исходный код, build scripts, генераторы, тексты лицензий, необходимые явно проверенные сертификаты/грамматики и разрешённые данные. Запретить неизвестные бинарные/архивные ресурсы, аудио/видео и примеры. Просмотреть список файлов без расширения и ненужные media fixture directories; проверка расширения здесь только первый барьер. Сохранить машиночитаемый manifest `path + blob SHA + provenance/permission + inclusion reason`. Не загружать исключённые blobs.
3. Материализовать разрешённые файлы из Git blob API, сверяя Git blob hash; для больших деревьев удобнее blobless Git + выборочный checkout. **Перед частичным fetch** выполнить только `git -c protocol.version=2 ls-remote` с `GIT_TRACE_PACKET=1` и убедиться, что сервер объявляет capability `filter`. Если нет, остановиться: обычный Git может проигнорировать `--filter` и скачать все blobs. Не выполнять checkout, submodule update, git archive или автоматическую гидратацию без явного списка разрешённых путей. Для серверов без filter использовать адресный blob API или получить проверенный исходный комплект от upstream. Не использовать polled full-tree ZIP как обход.
4. Применить только ревьюируемые патчи, сохранить их в source package. Не включать `.git` (могут быть исключённые объекты и metadata credentials). Восстановление из пакета затем выполняется без Git и без загрузки ресурсов из upstream; если генерация версии требует Git, установить явную проверенную `LINPHONESDK_VERSION` либо подготовить локальный tracked snapshot только разрешённых файлов. Не выдавать commit локального snapshot за upstream commit.
5. В CI запретить сеть для native-компиляции после этапа проверенного получения источников/инструментов; разрешить только заранее закреплённые Maven/SDK инструменты на отдельном подготовительном этапе. Если CMake/Gradle пытается дотянуть новый ресурс или отсутствующий компонент, нарушает source manifest, — fail job и проверить потребность. Не разрешать произвольное автоскачивание кодеков.

Точная процедура materialization требует реализации и теста для каждого нужного submodule. Пока её нет, не запускать clone с потенциальными media assets.

## 3. Конфигурация SDK: уменьшить scope до уже реализованных функций

DarkLine использует собственный SIP-аудиоканал: обычные voice calls, TLS/SRTP, опциональные noise suppression/recording/peer file playback. Видео мобильного оператора работает через Android Telecom, не требует SIP-видеокодеков. Поэтому для первого собственного SDK рекомендую начать voice-only и оставить PCMU/PCMA (G.711) плюс Opus после компонентного лицензионного ревью; совместимость с конкретными АТС проверить заново. Не включать лишние возможности ради маркетинга.

Точный тег определяет флаги в [cmake/Options.cmake](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/Options.cmake). Vendor build job использует [android-sdk preset](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/CMakePresets.json), Ninja, RelWithDebInfo и [образ NDK r30](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/docker-files/bc-dev-android-r30). Закрепить **digest** проверенного build container или воспроизвести его из Dockerfile с закреплёнными базовым образом, пакетом NDK/SDK/JDK и toolchain hashes. Внутри контейнера SDK требует JDK 17 и Android SDK platform 34 (это отдельная сборка native-библиотеки; приложению остаются его текущие JDK/SDK).

**Важное исключение:** `-DENABLE_ASSETS=OFF` не гарантирует отсутствие аудиофайлов. В [liblinphone/share/CMakeLists.txt:34–47](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/liblinphone/share/CMakeLists.txt#L34-L47) ветка OFF всё равно добавляет `ringback.wav`. [Упаковка AAR](https://github.com/BelledonneCommunications/linphone-sdk/blob/40a0da77344ad3a25e2d71dd72154239ba4cb4fe/cmake/Android/gradle/build.gradle.cmake#L195-L205) включает WAV/MKV по шаблону. До сборки:

- патч ветки OFF на `set(SOUND_FILES "" PARENT_SCOPE)`; сохранить diff, отметить изменение upstream;
- патч `copyAssets`, исключающий все audio/video extensions, а необходимые non-media assets выбирать по проверенному списку; не менять доставку корневых сертификатов и грамматик SIP;
- проверить, что отсутствие встроенного ringback не останавливает SDK и что DarkLine использует системные звуки вызова. Если нужен служебный сигнал, создать оригинальный базовый тон (не музыку и не чужую запись), опубликовать его генератор, явно утвердить права и запись в manifest. По умолчанию не добавлять медиа.

Пример конфигурации после подготовки safe-source дерева и патчей (кандидат для проверки, НЕ готовая процедура):

```bash
set -euo pipefail
# SDK_DIR — проверенное дерево, подготовленное по manifest (без неизвестных assets).
cd "$SDK_DIR"
cmake --preset=android-sdk -B build/android -G Ninja \
  -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DLINPHONESDK_ANDROID_ARCHS=arm64,armv7,x86,x86_64 \
  -DLINPHONESDK_VERSION=5.5.52 \
  -DCMAKE_EXPORT_COMPILE_COMMANDS=ON \
  -DENABLE_ASSETS=OFF -DENABLE_VIDEO=OFF \
  -DENABLE_UNIT_TESTS=OFF -DENABLE_TESTS_COMPONENT=OFF \
  -DENABLE_GPL_THIRD_PARTIES=OFF -DENABLE_NON_FREE_FEATURES=OFF \
  -DENABLE_AMRNB=OFF -DENABLE_AMRWB=OFF \
  -DENABLE_G729=OFF -DENABLE_G729B_CNG=OFF \
  -DENABLE_BV16=OFF -DENABLE_GSM=OFF -DENABLE_CODEC2=OFF -DENABLE_G726=OFF \
  -DENABLE_OPENH264=OFF -DENABLE_AV1=OFF -DENABLE_FFMPEG=OFF \
  -DENABLE_OPUS=ON -DENABLE_WEBRTC_AEC=ON \
  -DENABLE_MBEDTLS=ON -DENABLE_SRTP=ON
cmake --build build/android --parallel 4
find build/android/linphone-sdk/bin/outputs/aar -name '*release*.aar'
```

Включённые Opus, WebRTC AEC, Mbed TLS, SRTP, а также остальные фактические зависимости всё равно требуют собственных licenses/notices; выключенные флаги не доказывают отсутствие статически связанного компонента. Проверить каждый ABI cache и link dependencies, включая реальный WAV peer-player и mixed recording. Не выключать MKV, Speex DSP, криптографические механизмы и другую необходимую функцию без тестирования и анализа её связанности. При несовместимости voice-only Java/JNI API с приложением не подменять видеозвонки или потерю телефонии фиктивной реализацией. Обновить scope только после тестов; операторский видеоэкран остаётся отдельно.

## 4. Подготовить точный APK build и пакет соответствующих исходников

Разделить proposed pipeline на 3 jobs (без публичной раздачи промежуточных APK):

| Job | Доказательство | Условие перехода |
|---|---|---|
| `prepare-source` | source manifest всех реально полученных blobs/submodule revisions, патчи, безопасный исходный snapshot, SHA-256, лицензии каждого компонента | ни одного неразрешённого файла, отсутствует незакреплённый submodule |
| `build-sdk` | release AAR, SHA-256; все `CMakeCache.txt`, compile commands/linker maps/Ninja commands, install manifests; NDK/SDK версии и digest; фактические `.so`/ABI и asset names | никакого сетевого скачивания контента во время сборки; complete inventory; 16 KiB ELF сегменты; отклонить неизвестные медиа |
| `build-dialer` | APK того же AAR, runtime dependency graph, SBOM/notice package, соответствующий исходный архив; SIP loopback/DTMF/hold/auto-answer/recording tests и реальная телефония | всё проверено на той же версии; sign/release только отдельной одобренной процедурой |

Собственный AAR не обозначать как неизменённый vendor. Поместить собранный artefact во временный local Maven repo под **новой** координатой `com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1` с честным POM AGPLv3/GPLv3 components/SCM provenance. В build-dialer изменить Gradle на этот артефакт, сделать exclusiveContent для этой группы из локального репозитория, checksum AAR обязательным; для release не допускать fallback на vendor AAR из сети. CI хранит source package + AAR только внутри pipeline до одобрения выпуска; публичный релиз получает единый пользовательский APK, а исходники — отдельным обязательным комплектом.

Сформировать полный **Corresponding Source** для фактического SDK: materialized source tree + реально включённые static/shared transitive компоненты + генераторы, интерфейсы, CMake/Gradle scripts, все патчи и файлы конфигурации. Подтвердить воспроизводимость на чистом CI из этого дерева (не требовать Git submodule downloads/неизвестных assets). Сохранить исходный комплект отдельным публично доступным артефактом рядом с финальным APK, а не просто ссылкой на ветку. Содержимое архива проверить по manifest на отсутствие секретов/закрытых записей/чужих медиа. Для лицензий собрать `THIRD_PARTY_NOTICES` с полными текстами, авторами и ссылками из фактического дерева; включить в APK как доступный из «О приложении» текст и в комплект исходников. Проверить LGPL-компоненты, статические зависимости и возможные права на кодеки. SBOM/список компонентов не заменяет полный исходный код.

При публикации добавить `DarkLine-Phone-1.0.0-corresponding-source.tar.gz`, отдельный документ `THIRD_PARTY_NOTICES` и общий `SHA256SUMS`, включающий APK и source assets. Ссылка на точный source package и лицензии должна быть на странице того же релиза. Блокировка сохраняется, если такой комплект не проверен и не доступен для скачивания.

## 5. Что реально проверено сейчас и что блокирует продолжение

- Метаданные exact source commit, gitlinks, CI build templates и опубликованный AAR checksum проверены. Voice-only флаги существуют; **ringback fallback подтверждён исходным кодом**.
- Не выполнено: safe-source materialization/rebuild, полный аудит файлов каждого submodule, точная публичная доступность vendor container по digest, подтверждение всех лицензий, SIP/E2E hardware tests собственного AAR, reusable source archive и интеграция Gradle. Нет доказательств, что voice-only SDK соберётся с текущими Java-вызовами; это эксперимент в закрытом CI, не обещание. Проверка без загрузки blobs через GitHub mirror `ls-remote` подтвердила annotated tag `c36a91683e41aa32f053e0f334f33e9bd8549cc7` и peeled commit `40a0da77344ad3a25e2d71dd72154239ba4cb4fe`; сервер объявляет Git protocol v2 capability `filter`. Vendor container registry на HEAD ответил HTTP 401 challenge, запрос анонимного read-only bearer token истёк по таймауту. Digest образа не получен, image не скачивался.
- Официальный GitLab pipeline metadata для исходного SHA недоступен (403/таймаут); точные vendor build flags неизвестны. При невозможности безопасно получить материалы из exact source — остановиться, а не скачивать полный архив или подписывать неизвестный SDK.

### Машинная блокировка выпуска

`scripts/release-source-gate.py` проверяет отдельный подтверждённый аудит `docs/RELEASE-SOURCE-APPROVAL.json` (схема `darkline-release-source-approval-v1`) и полный набор материалов `release-source/`. Этот файл подтверждения намеренно отсутствует до завершения аудита. Схема требует положительных результатов проверки исходников, уведомлений, прав на кодеки, входов пересборки и связи фактического SDK с APK, а также SHA-256 исходного архива, уведомлений, AAR и манифеста.

Полный манифест сборки имеет схему `darkline-sdk-build-provenance-v1` и связывает конкретный коммит приложения, координаты и SHA-256 реально собранного AAR, архива и уведомлений. Проверка метаданных в `scripts/sdk-source/` выдаёт **другой, неполный отчёт** и не снимает блокировку. Нужна интеграция проверенной локальной Maven-сборки SDK в workflow (пока не выполнено); публикация APK без этих материалов намеренно невозможна.

Пять синтетических тестов проверяют запрет неподтверждённых, изменённых и не соответствующих ревизии материалов. Эти тесты не являются юридическим заключением или результатом сборки SDK.
