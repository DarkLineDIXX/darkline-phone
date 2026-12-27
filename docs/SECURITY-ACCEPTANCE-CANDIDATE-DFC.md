# Фактическая инженерная приёмка безопасности: dfc568f

**Не является RELEASE-APPROVAL.** Сценарии ниже сопоставлены с реальными
результатами `docs/RELEASE-READINESS.md`; частичное прохождение, отсутствие
физического устройства или незапущенные сценарии не считаются успешно
проверенными. Ни один флаг официальной приёмки не выставлен.

## Идентичность и результаты

- Приложение: `dfc568f69dd6a2a2261558453c9dbe0f492287b0`.
- [Действительный инженерный прогон](https://github.com/DarkLineDIXX/darkline-phone/actions/runs/52123827344),
  задача assemble 161174679811; весь прогон SUCCESS. Source-cache 52123215407,
  нативный ARM64 pilot 52123269966.
- Точный локальный source-built SIP AAR: SHA-256
  `aa7d46a42e4b92029d116acb2bd7c5fe284ec4ee750e5d61bf1c44cac871209d`.
  Четыре ABI реально собрались и прошли контроль упаковки. Runtime — только
  x86_64 disposable эмуляторы Android 10/API29 и Android 17/API37.2.
- Один и тот же debug APK
  `3a5b7f0b3fad567234f96ae8cf6d4669c372fa636bf1514450e2ea3c496ad31d`
  и test APK `4bb81adfb9ac0c1108696c3919ca3d153c2474bd91406b9eea2b359952038709`
  прошли оба эмулятора. Release APK unsigned был собран и проверен по составу;
  это ещё не подписанная пользовательская сборка.
- Текстовый артефакт Actions 17983513069 SHA-256
  `d60164aa9ddd0d3a40d562a218628b206ccd1e86e29bf43a5f113772be02f417`
  независимо скачан и хеш совпал. Проверены XML и реальные текстовые
  instrumentation receipts, не скриншоты.
- JVM: **99/99** без ошибок, падений и пропусков, 21 класс.
  API29 и API37.2: в каждом базовом XML 17 заявлено, 13 успешно, 4 условно
  пропущены. Все четыре условных сценария реально запущены отдельно:
  SIP Loopback 1, seed/recover после process death 2, UI day/night/compact 3.
  Итого **19 успешных запусков в каждом API (17 уникальных методов)**;
  0 ошибок, 0 неисполненных условных методов после отдельного запуска.
  Это не 17 базовых проходов; дубликат сохранённого baseline XML не суммирован.
  `acceptance/status.txt`: ui=0, backup=0, sip=0 на обоих API.

## Проверенные сценарии и границы

| Сценарий readiness | Фактическое подтверждение | Статус оставшегося |
|---|---|---|
| Доступ к вызову и роли | Логи обеих AVD подтвердили фактический DIALER и CALL_SCREENING holder `com.darkline.phone`, открытие видимого UI. PhoneSmokeTest: запуск без роли, ACTION_DIAL открывает ввод без звонка; manifest защищает BIND_INCALL_SERVICE/BIND_SCREENING_SERVICE, InCallActivity не экспортирована. RestoreGateSmokeTest блокирует редактирование при незавершённом restore, сохраняя доступ к вводу номера. ScreeningAndroidTest создаёт настоящий объект CallResponse и проверяет disallow/reject/silence и сохранение журнала/уведомления; это **не реальный SIM-вызов**. | Частично. Фактический отказ/отзыв роли, keyguard, входящий при другой активной линии, отбой до уведомления, выгрузка процесса во время звонка, ограничения full-screen notifications не проверены. |
| Номер под защитой | JVM DialStringTest проверяет скрытый handle и ограничения на управляющие символы; AnnouncementPrivacyTest — блокировку и режим гарнитуры; RuleEngine/Preview — недоступные сведения не считаются подтверждёнными. | Частично на уровне политики. Нет фактической проверки redaction SIM/SIP уведомлений/экранов при уже заблокированном устройстве и блокировке уже открытого экрана. |
| Устаревшие кнопки | На изолированной АТС реальный исходящий A завершён, входящий B получил иной token; команды END и ACCEPT с токеном A не повлияли на B. SipUnitTest staleActionsCannotAffectReplacementCall/liveActionsNeverAcceptMissingIdentity. | Частично. Прямой real-SIP прогон проверяет именно END/ACCEPT; DTMF и RECORD с устаревшим токеном, а также SIM stale actions не прогонялись в этой связке. |
| Озвучка | JVM silentAndOffFailClosed, lockRequiresExplicitOptIn, headsetNeverIdentifiesEvenWithRoute. | Частично. Не проверено фактическое переключение/отключение гарнитуры до/во время озвучки, маршрут динамика, keyguard. |
| Архив и восстановление | JVM authenticated chunk reading/seek, проверка разрешений после кеша/закрытия, отказ при подмене/усечении; шифрование/restore epoch/dedup. 5 реальных Android backup tests: settings-only merge без credentials/audit, corrupt/wrong-password/truncated без применения, journal rollback удаляет только новые записи, settings-only restore сохраняет аудио, tampered journal сохраняется. Отдельный seed/recover real force-stop, другой PID, production Application recovery; marker и journal удалены успешно. | Существенное подтверждение, но архивный keyguard/recent/background/rotate/SAF export, истечение auth-сессии и остановка реального playback/preview при этих переходах не были end-to-end проверены. |
| Хранение | JVM ArchivePolicyTest retentionPreservesFavoritesAndConfiguredGreeting. | Частично на уровне правил. Нет фактического запуска периодического удаления после долгого неоткрытия архива, полного диска/отказа пользовательского экспорта. |
| SIM/SIP-медиа | Изолированная локальная АТС: digest registration, исходящий/входящий, remote 997 Hz синтетический сигнал, native start/stop recording, сохранение в зашифрованный архив и извлечение реально удалённого сигнала. Входящий answer/mute/unmute/end; cleanup. Никаких реальных телефонных номеров или внешнего SIP. | Частично. Это не запись обеих речевых сторон, не проверка реального автоответчика с полной фразой/сигналом/отсутствием комнатного звука; в тесте автоответчик выключен. Никакого доказательства универсальной SIM-автозаписи или физического OEM/BT/качества шумоподавления. |
| Внешний АОН | JVM TwilioLookupTest: malformedQueriesNeverOpenANetworkConnection, provider failure vs missing name, label sanitization, US carriers instead of all NANP. RuleEngine: категория требует фактического evidence. | Частично. Нет end-to-end отключённого/пустого провайдера при входящем, явно разрешённого live-запроса, отказа/таймаута/региона и проверки отсутствия передачи номера. |
| Релиз | Source-built четыре ABI и реальный runtime proof, точный состав unsigned APK и source candidate, 110 runtime components, 73 уникальных byte artifacts / 74 variant observations, 40 native libraries, без unmapped native. | Не завершено: complete source/notice/codec review и чистая пересборка, подпись конкретного финального APK, fresh signed smoke на обоих API, сохранение данных при обновлении и отказ неподходящей подписи ещё не проверены. |

## Перечень реальных instrumentation методов

Baseline PASS на каждом API:
- PhoneSmokeTest: manifestExposesDialerAndProtectsBindingServices,
  dialIntentOpensInputWithoutPlacingCall, launcherStartsAndRendersWithoutDialerGrant.
- BackupRecoveryInstrumentationTest: v2SettingsRoundTripMergesWithoutCredentialsOrAudit,
  corruptWrongPasswordAndTruncatedContainersNeverApplyOrLeaveStage,
  realJournalRollbackRevertsConfigurationAndOnlyDeletesNewAudio,
  archiveContainerCanBeRestoredAsSettingsOnlyAndExistingAudioSurvives,
  tamperedDeviceJournalPreservedAndCommittedStateSurvives.
- ScreeningAndroidTest: auditCountsRepeatedCallsAndPortableRestorePreservesIt,
  encryptedRulesRoundTripAndReorderingChangesTelecomPolicy,
  malformedImportedRestrictionAndAuthenticatedCiphertextCannotWidenRules,
  realTelecomResponseKeepsBlockedCallLogAndDistinguishesSilence.
- RestoreGateSmokeTest: interruptedRestoreGatesEditorsButNotDialInput.

Базовые условные SKIP, отдельно реально PASS:
- BackupProcessRestartTest: seedInterruptedRestore, recoverAfterRealRestart
  (реальный restart нового процесса).
- SipLoopbackTest: digestRegistrationOutgoingAndIncomingCallsWithRemoteTone.
- DialerSurfaceAcceptanceTest: syntheticDialerSurfaces (day, night, compact).
  Синтетические контакты, пустая/префиксная строка не допускает кнопку call,
  ввод/удаление, T9, фильтрация, реальные touch/action/keyboard navigation.
  Кнопка реального вызова не нажималась.

JVM PASS по классам: BackupCipherTest 3, BackupStreamCipherTest 4,
AnnouncementPrivacyTest 3, ArchivePolicyTest 2, EncryptedRecordingReaderTest 4,
GreetingWavTest 3, MediaRulesTest 5, PortableArchivePolicyTest 2,
PortableDedupCacheTest 3, RestoreEpochPolicyTest 3, RawPreferenceRollbackTest 4,
RuleEngineTest 10, RulePreviewTest 3, ScreeningBackupCodecTest 3,
ScreeningRecoveryGuardTest 6, TwilioLookupTest 4, SipUnitTest 18,
DialStringTest 4, GestureGateTest 4, DialerDirectoryTest 8, UpdateClientTest 3
(99 суммарно). RuleEngineTest.protectedCallsAndMissingCallerFailOpen и
ScreeningRecoveryGuardTest.recoveryGuardExceptionsFailOpenAndOrdinaryEmergencyStillAllowed
подтверждают pure policy отказобезопасность; **реальные экстренные вызовы
не выполнялись и не должны использоваться для тестов.**

## Минимальная оставшаяся проверка

Основной нативный/Android source runtime пройден. До того как ответственный
подтвердит `security_acceptance_confirmed`, нужны дополнительные
эмуляторные сценарии (отзыв роли, lock-screen/redaction при смене состояния,
stale DTMF/RECORD/SIM, восстановление с отказом/сессией архивного просмотра,
AОН отключён/отказ с синтетическим провайдером) либо конкретное документированное
изменение объёма критериев, не подмена пропуска результатом PASS. Физические
carrier/SIM, OEM, гарнитура, акустика/автоответчик и поддержка конкретной модели
остаются явно непроверенными; пользователь попросил тестировать собственный
Infinix после первого выпуска. Не утверждать, что проверено на всех устройствах.
Подписанная установка и проверка источников/прав выполняются отдельными
гейтами. Никакой финальной approval записи этим отчётом не создаётся.
