# MIREA Integration Service

Anti-Corruption Layer между UniBio и университетскими SSO/Pulse.

## Текущий инкремент

- Hexagonal Architecture: `domain`, `application`, `adapter`, корневая конфигурация Spring Boot.
- `SubmitAttendanceUseCase` с устойчивым `upstream_operations` и запретом автоматического повтора неизвестной записи.
- `mock` и `pulse` реализации `UniversityAttendancePort`.
- Строгий parser QR: UUID либо HTTPS URL на разрешённом хосте; QR никогда не используется как адрес запроса.
- gRPC-Web `SelfApproveAttendanceThroughQRCode` с protobuf wire codec и отдельными `CONFIRMED`, `REJECTED`, `UNKNOWN`.
- Внешние сессии привязаны к `userId`, шифруются AES-256-GCM и не попадают в логи.
- Protobuf-контракт `unibio.integration.v1` подключён из `backend/shared`, Java stubs генерируются при сборке.
- Внутренний gRPC `SubmitAttendance` доступен на порту `9091`; service identity проверяется через `authorization` metadata, а `dispatch_assertion` — как короткоживущий JWT с привязкой к операции, пользователю и QR.
- Mock-only `UniversityIdentityService` реализует `StartLogin`, `CompleteLogin`, `GetVerifiedProfile` для Identity. Caller проверяется отдельно: `sub=identity-service`, тогда как `SubmitAttendance` остаётся доступным только `sub=attendance-service`.

Публичный endpoint отметки намеренно отсутствует. Формат токенов описан в `../shared/README.md`. Для production необходимо заменить локальные HMAC-ключи на управляемые секреты и включить mTLS.

## Локальный запуск

```bash
./mvnw test
docker compose -f ../../docker-compose.yaml up --build
```

По умолчанию `MIREA_INTEGRATION_MODE=mock`, внешние запросы не выполняются. Реальный Pulse включается только конфигурацией `MIREA_INTEGRATION_MODE=pulse`; для него нужна ранее сохранённая университетская сессия текущего пользователя.

Ключ из `.env.example` предназначен только для локальной разработки. Реальные cookies, access/refresh tokens, пароли и OTP в файл помещать нельзя.

## Mock University Identity / SSO

В режиме `MIREA_INTEGRATION_MODE=mock` доступен redirect endpoint:

```text
GET http://localhost:8082/mock/sso/authorize?request=<opaque-request>
```

Он не показывает форму и не запрашивает пароль/OTP. Endpoint возвращает `302` только на зарегистрированный Identity callback с короткоживущими одноразовыми `code` и `state`. Произвольный `redirect_uri` из browser query не принимается: разрешённый callback задаётся `MIREA_MOCK_ALLOWED_REDIRECT_URIS`.

По умолчанию mock возвращает:

```text
issuer=mock.identity.unibio.local
external_subject=mock-student-001
display_name=Mock Student
source=MOCK
```

Authorization code живёт 2 минуты, profile reference — 1 минуту; оба одноразовые. Состояние хранится только в памяти mock-адаптера, поэтому перезапуск Integration отменяет незавершённые mock-попытки. Это осознанное ограничение локального стенда, а не production SSO.

Identity получает по gRPC только `(issuer, external_subject)`, явный `source=MOCK` и одноразовую ссылку на минимальный профиль. Внешние cookies, access/refresh tokens и secrets в Identity не передаются. В этом инкременте реализации University Identity для режима `pulse` нет.

## Источники upstream-протокола

Неофициальные клиенты `pymirea` и `go-mirea` использованы как инженерные ориентиры. Их наличие не подтверждает официальную поддержку или разрешение на интеграцию. Реальная проверка выполняется отдельно на согласованном тестовом аккаунте.
