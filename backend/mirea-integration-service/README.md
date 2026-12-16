# MIREA Integration Service

Anti-Corruption Layer между UniBio и университетскими SSO/Pulse.

Исследование публичного протокола и план подключения: [PULSE_AUTH.md](PULSE_AUTH.md).

## Реализовано

- Hexagonal Architecture: `domain`, `application`, `adapter`, bootstrap-конфигурация.
- Mock login/password → MFA → verified identity через внутренний `UniversityIdentityService`.
- Попытки нового credential login хранятся в PostgreSQL: хеш reference/browser binding/аккаунта,
  TTL, счётчик неверных OTP, флаг потребления. Пароль и OTP не сохраняются.
- До 5 новых попыток на аккаунт за 60 секунд; лимит сериализуется блокировкой строки в БД.
  До 5 неверных OTP на challenge; успешное подтверждение одноразовое, включая конкурентные вызовы.
- `SubmitAttendanceUseCase` с устойчивым `upstream_operations`, digest запроса и запретом
  автоматического повторения неизвестной внешней записи.
- `mock` и `pulse` реализации `UniversityAttendancePort`.
- Строгий QR parser: UUID либо HTTPS URL разрешённого хоста; QR не используется как адрес запроса.
- gRPC-Web `SelfApproveAttendanceThroughQRCode` с `CONFIRMED`, `REJECTED`, `UNKNOWN`.
- Внешние сессии привязаны к UUID, шифруются AES-256-GCM; их получение через реальный SSO пока отсутствует.
- Service identity и dispatch assertion проверяются отдельно. Отметку вызывает только Attendance,
  login/MFA — только Identity. Assertion связан с пользователем, операцией, точным QR и контуром.

Публичного endpoint отметки нет. Контракты — в `../shared/README.md`.

## Запуск и проверка

```bash
./mvnw clean verify
docker compose -f ../../docker-compose.yaml up --build
```

По умолчанию `MIREA_INTEGRATION_MODE=mock`; внешние запросы не выполняются.
HTTP: `8082`, internal gRPC: `9091`. Отдельная БД `integration`, таблицы в default schema.

## Синтетический login/MFA

Mock credentials: `student` / `mock-password`, OTP: `123456`. Это фиксированные тестовые
значения; настоящие университетские credentials здесь не используются.
`MIREA_MOCK_MFA_REQUIRED=false` моделирует upstream, который не запросил MFA.
Mock всегда возвращает configured issuer/subject/display name и `source=MOCK`.

В новом потоке нет браузерных редиректов. Непрозрачный reference генерирует Identity;
Integration получает reference и SHA-256 browser binding по аутентифицированному gRPC.
В БД сохраняются только хеши. После перезапуска попытка остаётся доступной до истечения TTL.
Неверные OTP и пароли расходуют лимит даже при ошибочном ответе RPC.

Legacy `StartLogin`, `CompleteLogin`, `GetVerifiedProfile` и `/mock/sso/authorize` сохранены
для совместимости. Их старые transient codes находятся в памяти; публичный Identity REST
больше не использует этот путь.

## Надёжность отметки

Повтор `operation_id` возвращает прежний результат только для того же пользователя и
неизменённого QR. В БД сохраняется SHA-256 digest, а не QR. Конфликт возвращается до dispatch.
После timeout/crash операция не отправляется повторно вслепую. Автоматической reconciliation пока нет.

Миграция V3 добавляет digest без изменения старых записей. Повторы старых операций без
сохранённого digest отклоняются как конфликт и требуют сверки; повторной внешней записи нет.

Dispatch JWT обязательно содержит `environment`, равный `mock` либо `pulse` согласно режиму
сервиса. Mock assertion не принимается Pulse-адаптером. В разных средах также нужны отдельные
ключи/issuer; локальные HMAC-ключи и plaintext не предназначены для настоящего контура.

## Не реализовано

Настоящий SSO/MFA, защищённое хранение upstream continuation (cookies/hidden fields/PKCE),
refresh, привязка полученной сессии через проверенный subject к UUID, расписание, фото СДО,
approved provider и reconciliation UNKNOWN. Реальный Pulse требует заранее сохранённой
сессии и согласованной проверки upstream-контракта. Наличие адаптера не означает проверенную
работу реальной отметки. Очистка expired attempts и account lock rows пока отсутствует;
для production нужны также общие/IP-лимиты на edge.

## Enrollment photo mock boundary

Private `EnrollmentPhotoService.GetEnrollmentPhoto` доступен только service identity
biometric-service. Проверяет university issuer/external subject configured mock account;
другой аккаунт получает NOT_FOUND. Возвращает геометрический synthetic-fixture-v1 PNG
source MOCK, совместимый с тестовым Engine. Настоящее фото СДО не скачивается.
HTTP-ручки получения фото и произвольных URL нет. Реальный источник требует отдельного
адаптера с verified subject → external session и разрешением Biometric consent boundary.
