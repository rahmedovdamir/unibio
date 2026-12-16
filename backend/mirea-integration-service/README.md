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

Публичный endpoint отметки намеренно отсутствует. Формат токенов описан в `../shared/README.md`. Для production необходимо заменить локальные HMAC-ключи на управляемые секреты и включить mTLS.

## Локальный запуск

```bash
./mvnw test
docker compose -f ../../docker-compose.yaml up --build
```

По умолчанию `MIREA_INTEGRATION_MODE=mock`, внешние запросы не выполняются. Реальный Pulse включается только конфигурацией `MIREA_INTEGRATION_MODE=pulse`; для него нужна ранее сохранённая университетская сессия текущего пользователя.

Ключ из `.env.example` предназначен только для локальной разработки. Реальные cookies, access/refresh tokens, пароли и OTP в файл помещать нельзя.

## Источники upstream-протокола

Неофициальные клиенты `pymirea` и `go-mirea` использованы как инженерные ориентиры. Их наличие не подтверждает официальную поддержку или разрешение на интеграцию. Реальная проверка выполняется отдельно на согласованном тестовом аккаунте.
