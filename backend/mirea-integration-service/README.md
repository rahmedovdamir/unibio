# MIREA Integration Service

Тестовая очистка каждые 30 с ограничена пакетами по 100 строк на вид данных:
истёкшие MFA-попытки, неиспользуемые lock-строки старше 24 ч, истёкшие внешние
сессии. In-memory OAuth references имеют TTL и ограничение ёмкости.
Из подробностей старых attendance-записей через 7 дней удаляется текст ответа.
UUID операции, её привязка и квитанция сохраняются: удалять доказательство
сверки или запрета повторной записи до утверждения политики нельзя.
Очистка не затрагивает резервные копии и не подтверждает отзыв сессии Pulse.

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

## Профиль и привязка (локальные проверки)

`src/main/proto/pulse_profile.proto` и `PulseProfileClient` отделены от общих DTO.
Профиль проверяется в `PulseProfileClientTests` через loopback HTTP и синтетические
ответы, без cookies и авторизации во внешнем сервисе. Единственное возвращаемое
значение помимо постоянного namespace — непустой subject. Неизвестные protobuf-поля
допустимы; неоднозначный oneof/subject, неуспех HTTP, HTML, ответ больше 128 КиБ,
лишние фреймы, ошибки и отсутствие grpc-status отклоняются. В приложении нет
HTTP-транспорта к реальному GetMeInfo, доступ к профилю не означает свежую MFA.
См. [исследование](PULSE_GET_ME_INFO.md).

В mock-контуре миграция V6 добавляет отпечаток текущего аккаунта для MFA.
Незавершённые попытки от старого аккаунта или без отпечатка после обновления
не работают; нужно начать вход заново. При успехе сохраняется зашифрованный
AES-GCM контекст MOCK (пара аккаунта, attempt, browser, deadline). Секретов
университета в нём нет. Идентификатор pending возвращается только в Identity.
`BindExternalSession` проверяет доверенного caller, источник, пару, хеши, срок,
UUID и поколение. До истечения попытки точный повтор возвращает прежнюю квитанцию
только для текущего поколения. Другое поколение не может переиспользовать reference.
Лимит mock-привязки 8 часов. Очищаются просроченные pending и сессии; последняя
версия владельца остаётся для защиты от старых привязок. Отдельная таблица
`external_sessions` не пополняется mock-данными. Удалённый logout/refresh не выполняются.

## Надёжность отметки

В `SubmitAttendance` принимается только `attendance.dispatch.intent`, подписанный Biometric,
со всеми привязками к user/session/operation/digest/consent/version/environment и
сроком до 15 секунд. Старый `attendance.dispatch` отклоняется. Пока допустим только MOCK.
Первый INSERT по operation_id остаётся durable fence даже при остановке процесса.
Только его владелец один раз запрашивает `AuthorizeDispatch` (отдельный service key),
и только положительный ответ позволяет единственную запись. При неопределённом
результате запроса разрешения не посылаем мутацию и сохраняем UNKNOWN.
При падении после разрешения, но до ответа, исход также нельзя выводить из одного
наличия разрешения. Ни одно состояние не разрешает повторную отправку.

Повтор `operation_id` возвращает прежний результат только для того же пользователя и
неизменённого QR. В БД сохраняется SHA-256 digest, а не QR. Конфликт возвращается до dispatch.
После timeout/crash операция не отправляется повторно вслепую. Для MOCK доступна отдельная read-only сверка.

Миграция V3 добавляет digest без изменения старых записей. Повторы старых операций без
сохранённого digest отклоняются как конфликт и требуют сверки; повторной внешней записи нет.

Dispatch JWT обязательно содержит `environment`, равный `mock` либо `pulse` согласно режиму
сервиса. Mock assertion не принимается Pulse-адаптером. В разных средах также нужны отдельные
ключи/issuer; локальные HMAC-ключи и plaintext не предназначены для настоящего контура.

## Не реализовано

Настоящий SSO/MFA, защищённое хранение upstream continuation (cookies/hidden fields/PKCE),
refresh, привязка реальной сессии к UUID, реальное расписание, фото СДО,
approved provider и реальная сверка UNKNOWN. Реальный Pulse требует заранее сохранённой
сессии и согласованной проверки upstream-контракта. Наличие адаптера не означает проверенную
работу реальной отметки. Для production нужны общие/IP-лимиты на edge.

## Enrollment photo mock boundary

Private `EnrollmentPhotoService.GetEnrollmentPhoto` доступен только service identity
biometric-service. Проверяет issuer, external subject и UUID текущей неистёкшей
привязки MOCK; неверная пара, чужой UUID или отсутствие bind дают NOT_FOUND. Возвращает геометрический synthetic-fixture-v1 PNG
source MOCK, совместимый с тестовым Engine. Настоящее фото СДО не скачивается.
HTTP-ручки получения фото и произвольных URL нет. Реальный источник требует отдельного
адаптера с verified subject → external session и разрешением Biometric consent boundary.
