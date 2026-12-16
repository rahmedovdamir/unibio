# UniBio

Платформа регистрации, защищённого хранения и проверки биометрических профилей. Отметка посещаемости через QR + биометрию используется как первый демонстрационный сценарий.

## Текущий статус

- `backend/identity-service` — mock login/password + MFA через Integration, локальный пользователь, opaque-сессия, запись тестового согласия, `/auth/session`, `/me` и logout.
- `backend/mirea-integration-service` — mock/Pulse attendance adapters, защищённый `SubmitAttendance`, а также mock-only University Identity login/MFA gRPC с попытками в БД.
- `backend/biometric-service` — согласия, synthetic enrollment и verification: encrypted templates, PAD/1:1 gate, session binding, отзыв/удаление, одноразовые grants и private dispatch authorization.
- `backend/attendance-service` — QR attempts, idempotency, private grant consumption, mock dispatch, CONFIRMED/REJECTED/UNKNOWN и восстановление после crash.
- `backend/biometric-engine` — Python gRPC Engine: OpenCV + YuNet + SFace на CPU, версионированные шаблоны, quality gate и отдельный synthetic-провайдер для тестов. PAD пока не подключён.
- `backend/shared` — версионированные protobuf-контракты внутренних gRPC API.
- `ARCHITECTURE.md` — целевая архитектура платформы.

Реальный SSO/MFA/Pulse, источник фото СДО, production consent/PAD, renewal, расписание, outbox/batch и frontend пока не реализованы. Реальные запросы к МИРЭА по умолчанию отключены.

## Локальная проверка

```bash
cd backend/identity-service
./mvnw clean verify

cd ../mirea-integration-service
./mvnw clean verify

cd ../..
docker compose config --quiet
```

## Запуск mock-контура

```bash
cp .env.example .env
docker compose up --build
```

| Компонент | Адрес |
|---|---|
| Identity REST | `http://localhost:8081` |
| Integration HTTP / mock SSO | `http://localhost:8082` |
| Integration internal gRPC | `localhost:9091` |
| PostgreSQL | `localhost:5432` |

Один PostgreSQL содержит отдельные БД `identity`, `integration`, `biometric`, `attendance`.
Скрипты `infrastructure/postgres/init` и одноразовый `postgres-init` создают недостающие БД,
в том числе для существующего volume. Biometric и Attendance используют отдельные роли.
Удалять volume или выполнять `docker compose down -v` не требуется.

Mock login (через REST, все POST требуют CSRF):

1. `GET /api/v1/auth/session` выдаёт `XSRF-TOKEN` для заголовка `X-XSRF-TOKEN`;
2. `GET /api/v1/auth/account-consent` возвращает тестовый документ, его версию и хеш;
3. `POST /api/v1/auth/mirea/login`: `student` / `mock-password`, подтверждение документа;
4. `POST /api/v1/auth/mirea/mfa`: полученный `challengeReference`, OTP `123456` и browser-cookie;
5. Identity связывает согласие с проверенным UUID и устанавливает `__Host-unibio`;
6. `/auth/session`, `/me` и logout используют только серверную сессию.

Формат запросов: [Identity README](backend/identity-service/README.md).
Регистрация биометрического тестового профиля и оставшаяся работа: [Biometric Service](backend/biometric-service/README.md).

Cookie имеет `Secure`, поэтому для стенда за reverse proxy нужен HTTPS. Не отключайте флаги cookie ради локального запуска и не переносите токен в `localStorage`.

Engine устанавливается и запускается отдельно: [инструкция](backend/biometric-engine/README.md).
Профиль Compose `biometric` добавляет Biometric Service, Attendance (`8084`) и Engine; GPU не требуется.
Для полного synthetic enrollment: `ENGINE_PROVIDER=synthetic docker compose --profile biometric up --build`.
Сценарий QR → verification → mock confirmed: [Attendance README](backend/attendance-service/README.md).
Сквозной HTTP/gRPC-тест на H2 без Docker: `python3 tools/mock_e2e.py` после `./mvnw verify`
во всех четырёх Java-сервисах и установки Engine.

Подробности:

- `backend/identity-service/README.md` — REST, session/CSRF, конфигурация и ограничения;
- `backend/mirea-integration-service/README.md` — mock SSO и attendance;
- `backend/shared/README.md` — protobuf и service identity contracts.

Не добавляйте в репозиторий реальные cookies, токены, пароли, OTP или биометрические данные. Все ключи в `.env.example` — dummy-значения только для локального mock-стенда.
