# Shared protobuf contracts

Здесь находятся только protobuf-контракты внутренних API UniBio. Общих доменных моделей, Spring-зависимостей и бизнес-логики в `shared` нет.

## Integration v1

- `com/unibio/integration/v1/attendance_service.proto` — внутренний `UniversityIntegrationService`.
- `com/unibio/integration/v1/attendance.proto` — статусы, источники и результат отметки.
- `com/unibio/integration/v1/university_identity_service.proto` — mock-only `UniversityIdentityService`: `LoginWithCredentials`, `CompleteMfa`, `BindExternalSession`; legacy `StartLogin`, `CompleteLogin`, `GetVerifiedProfile` сохранены.

Java-сервисы самостоятельно генерируют stubs через `protobuf-maven-plugin`. Путь к исходникам:

```text
${project.basedir}/../shared/src/main/proto
```

## Правила совместимости

- protobuf package содержит версию: `unibio.integration.v1`;
- новые поля добавляются с новыми номерами;
- номера и имена удалённых полей резервируются через `reserved`;
- существующие номера полей, типы и RPC не меняются;
- `UNSPECIFIED = 0` не используется как успешный доменный результат;
- `dispatch_assertion` и `qr_payload` не попадают в логи;
- сервисная аутентификация передаётся отдельно от пользовательской.

## Verification v1

`ConsumeGrant` возвращает намерение, `AuthorizeDispatch` — окончательное подтверждение.
Второй RPC только для Integration, service audience `biometric-dispatch` и purpose
`attendance.finalize`, отдельный ключ. Приглашение содержит точный tuple операции
и 15-секундный срок. Биометрический commit сериализован с revoke/delete/renewal.
`CheckDispatchSession` в Identity доступен только Biometric и возвращает bool по
соответствию UUID/актуальной session binding; не принимает и не возвращает cookie.


`com/unibio/verification/v1/verification_service.proto` — private `VerificationService`
на `biometric-service:9094`, только caller `attendance-service`. HS256 service identity:
`iss=unibio-internal`, `aud=biometric-service`, TTL до 60 с. Используется отдельный ключ
`BIOMETRIC_SERVICE_IDENTITY_SIGNING_KEY`, не ключ dispatch assertion.

- `CreateChallenge` принимает локальную session token UniBio, operation UUID, digest и deadline.
  Biometric сам разрешает сессию через Identity; передавать произвольный user UUID нельзя.
  Повтор той же операции/сессии/digest возвращает прежнюю транзакцию и исходный challenge,
  пока она ожидает capture. Другие параметры не заменяют привязку.
- Purpose фиксирован: `attendance.verification`, контур — MOCK. Challenge до 60 с,
  grant после PAD/quality/1:1 — до 30 с, оба ограничены deadline и актуальным шаблоном.
- `ConsumeGrant` снова проверяет session, согласие, версию, operation UUID/digest и opaque grant.
  Потребление одноразовое, включая конкурентные вызовы. Ответ — подписанный dispatch assertion
  для Integration, до 15 с, с `environment=mock`. Повтор не выдаёт assertion заново.
- Digest в формате Integration: base64url без padding от SHA-256 UTF-8 строки
  `operation_id + "\n" + subject_id + "\n" + qr_payload`. UUID в каноническом формате;
  QR перед хешированием не нормализуется. Biometric получает только digest, не QR.
- Secret session token нужен только для текущего RPC и не сохраняется в Biometric.
  Protobuf messages с session/challenge/grant/assertion нельзя журналировать.

Публичные capture/status доступны владельцу через Biometric REST. Публичных create/consume
для внешних сервисов пока нет. Внутреннюю оркестрацию выполняет Attendance Service.

## Attendance orchestration

- Identity `ResolveSession` разрешён Biometric и Attendance; assertion audience совпадает
  с проверенным caller, не выбирается браузером. Срок и session binding проверяет получатель.
- Integration `ValidateAttendanceQr` доступен только Attendance и повторно использует
  Pulse QR parser. Возвращает SHA-256 fingerprint канонического UUID-токена, а не QR/URL;
  внешних запросов и отметки не выполняет. `SubmitAttendance` по-прежнему требует отдельный
  dispatch assertion с точным operation digest и environment.
- REST confirm требует `grant_ref` и точный исходный `qr_payload`; это позволяет хранить
  только digest в Attendance. Изменённый QR конфликтует с операцией даже после завершения.
- Перед consume сохраняется AUTHORIZING, перед отправкой — DISPATCHING. Потеря consume
  до dispatch отменяет попытку; потеря ответа dispatch даёт UNKNOWN. Повторных отправок нет.

## University Identity security contract

- RPC доступны только caller с `sub=identity-service`; прежний `SubmitAttendance` по-прежнему разрешён только `sub=attendance-service`.
- Service identity использует тот же отдельный internal JWT contract с `iss`, `aud`, `sub`, `iat`, `exp` и gRPC metadata `authorization`.
- `LoginWithCredentials` принимает server-generated `attempt_reference`, SHA-256 browser binding, login и password. Возвращает `CHALLENGE_REQUIRED` либо проверенную идентичность `AUTHENTICATED`.
- `CompleteMfa` принимает ту же ссылку/привязку и OTP; Integration проверяет TTL, лимит попыток и одноразовость в БД. Секреты существуют только в текущем RPC; сообщения protobuf с credentials нельзя журналировать.
- Для обоих credential RPC требуется `supports_session_binding=true`. Поле `pending_reference`
  остаётся между сервисами; `verified_mock_mfa` допустим только после успешного mock MFA.
  `BindExternalSession` принимает хеши attempt/browser, issuer + subject + source,
  UUID, поколение и pending reference. Вызывает только Identity. Возвращает стабильную
  квитанцию того же bind до дедлайна операции, если версия ещё актуальна. Без неё
  новая сессия через credential login не выдаётся.
- Источник `PULSE` зарезервирован, не принимается mock-обработчиками. Внешняя схема
  `pulse_profile.proto` хранится только в Integration; внутренние клиенты её не генерируют.
- `REQUIRED_ACTION`, `FAILED`, `UNSPECIFIED` и неизвестные статусы не выдаются за успешный вход. Реальный адаптер пока отсутствует.
- Следующие redirect RPC — legacy; публичные REST start/callback отключены.
- `StartLogin` принимает server-generated `state` и фиксированный `redirect_uri`; Integration проверяет allowlist callback URI.
- `CompleteLogin` принимает одноразовый короткоживущий authorization code и возвращает проверенные `issuer`, `external_subject`, `source=UNIVERSITY_IDENTITY_SOURCE_MOCK` и короткую UniBio `profile_reference`.
- `profile_reference` — одноразовая ссылка на минимальный mock-профиль, а не университетский access/refresh token. Cookies, access/refresh tokens и внешние secrets в контракте отсутствуют.
- Email не используется как stable external subject. `UNSPECIFIED` не считается подтверждённым результатом.
- Authorization code, state, profile reference и service token не логируются и не становятся локальной browser-сессией.

## SubmitAttendance security contract

- Attendance передаёт service identity в gRPC metadata `authorization: Bearer <JWT>`. Токен HS256 содержит `iss=unibio-internal`, `aud=mirea-integration-service`, `sub=attendance-service`, `iat` и `exp`; максимальное время жизни по умолчанию — 5 минут.
- `dispatch_assertion` — отдельный JWT HS256 от Biometric Service с `iss=biometric-service`, `aud=mirea-integration-service`, обязательными `sub`, `jti`, `iat`, `exp`, `purpose=attendance.dispatch.intent`, `operation_id`, `operation_digest` и `environment`. Максимальное время жизни по умолчанию — 60 секунд.
- `sub` и `operation_id` assertion должны совпадать со строковыми UUID `user_id` и `operation_id` запроса.
- `operation_digest` — Base64URL без padding от `SHA-256(operation_id + "\\n" + user_id + "\\n" + qr_payload)`, где идентификаторы находятся в канонической форме UUID, а `qr_payload` используется без изменений в UTF-8.
- `environment` должен точно совпадать с режимом Integration: `mock` или `pulse`. Отсутствие/несовпадение отклоняется до вызова use case.
- Digest также сохраняется в `upstream_operations`: повтор ключа с другим QR или пользователем отклоняется. Legacy записи без digest требуют сверки.
- Ключи service identity и dispatch assertion раздельные. Локальные значения из `.env.example` не предназначены для реального контура; issuer, audience и ключи разных сред также должны быть изолированы.

## Biometric Engine v1

`com/unibio/engine/v1/biometric_engine.proto` — отдельный private Biometric Plane API:
`Extract`, `EvaluatePresentation`, `Compare`, `GetModelInfo`. В `Compare` каждый вектор
несёт свою версию и источник; неизвестные/несовместимые значения не сравниваются.
`LOCAL_TEST` (OpenCV YuNet/SFace, 128 float32) отделён от `MOCK` (геометрические fixtures,
512 float32). Approved/production source пока отсутствует.

`EvaluatePresentation` отделён от face matching: OpenCV-провайдер без PAD возвращает
`INCONCLUSIVE`; `GetModelInfo.pad_available=false`. Quality/similarity не являются разрешением
операции. Consent, ownership, enrollment/operation binding, expiry и потребление grant
остаются в Java Biometric Service. Внешним клиентам эти RPC не доступны.

Caller — только `biometric-service`; отдельный Engine JWT key, audience `biometric-engine-mock`,
TTL ≤ 60 с; deadline ≤ 30 с. Лимиты и подробности: `../biometric-engine/README.md`.

## Session context and enrollment photo

- `identity/v1/session_service.proto`: private ResolveSession, только service caller biometric-service.
  Ответ — Identity assertion: issuer unibio-identity, audience biometric-service, TTL ≤ 30 с,
  subject UUID, binding локальной сессии, её expiry и проверенный university subject/source.
  Ключ assertion отдельный; исходный session token и assertion не возвращаются браузеру.
- `integration/v1/enrollment_photo_service.proto`: только biometric-service, после проверки
  consent/ownership. Integration проверяет issuer/external subject, UUID и текущий mock bind, возвращает
  source MOCK. Изображение не является настоящим фото СДО; другие источники ещё не реализованы.
- Оба RPC имеют deadlines и service identity; ни один публичный API не принимает source photo
  или verified subject от клиента. User identity не заменяет service identity.
