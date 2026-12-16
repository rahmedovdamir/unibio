# Shared protobuf contracts

Здесь находятся только protobuf-контракты внутренних API UniBio. Общих доменных моделей, Spring-зависимостей и бизнес-логики в `shared` нет.

## Integration v1

- `com/unibio/integration/v1/attendance_service.proto` — внутренний `UniversityIntegrationService`.
- `com/unibio/integration/v1/attendance.proto` — статусы, источники и результат отметки.
- `com/unibio/integration/v1/university_identity_service.proto` — mock-only `UniversityIdentityService`: `StartLogin`, `CompleteLogin`, `GetVerifiedProfile`.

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

## University Identity security contract

- RPC доступны только caller с `sub=identity-service`; прежний `SubmitAttendance` по-прежнему разрешён только `sub=attendance-service`.
- Service identity использует тот же отдельный internal JWT contract с `iss`, `aud`, `sub`, `iat`, `exp` и gRPC metadata `authorization`.
- `StartLogin` принимает server-generated `state` и фиксированный `redirect_uri`; Integration проверяет allowlist callback URI.
- `CompleteLogin` принимает одноразовый короткоживущий authorization code и возвращает проверенные `issuer`, `external_subject`, `source=UNIVERSITY_IDENTITY_SOURCE_MOCK` и короткую UniBio `profile_reference`.
- `profile_reference` — одноразовая ссылка на минимальный mock-профиль, а не университетский access/refresh token. Cookies, access/refresh tokens и внешние secrets в контракте отсутствуют.
- Email не используется как stable external subject. `UNSPECIFIED` не считается подтверждённым результатом.
- Authorization code, state, profile reference и service token не логируются и не становятся локальной browser-сессией.

## SubmitAttendance security contract

- Attendance передаёт service identity в gRPC metadata `authorization: Bearer <JWT>`. Токен HS256 содержит `iss=unibio-internal`, `aud=mirea-integration-service`, `sub=attendance-service`, `iat` и `exp`; максимальное время жизни по умолчанию — 5 минут.
- `dispatch_assertion` — отдельный JWT HS256 от Biometric Service с `iss=biometric-service`, `aud=mirea-integration-service`, обязательными `sub`, `jti`, `iat`, `exp`, `purpose=attendance.dispatch`, `operation_id` и `operation_digest`. Максимальное время жизни по умолчанию — 60 секунд.
- `sub` и `operation_id` assertion должны совпадать со строковыми UUID `user_id` и `operation_id` запроса.
- `operation_digest` — Base64URL без padding от `SHA-256(operation_id + "\\n" + user_id + "\\n" + qr_payload)`, где идентификаторы находятся в канонической форме UUID, а `qr_payload` используется без изменений в UTF-8.
- Ключи service identity и dispatch assertion раздельные. Локальные значения из `.env.example` не предназначены для реального контура; issuer, audience и ключи разных сред также должны быть изолированы.
