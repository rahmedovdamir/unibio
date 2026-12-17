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

Реальный SSO/MFA/Pulse, источник фото СДО, production consent/PAD, реальное расписание, реальный batch-импорт, outbox других сервисов и frontend пока не реализованы.
Опциональные mock batch-worker и Kafka outbox/inbox доступны в Biometric. Реальные запросы к МИРЭА по умолчанию отключены.

Вход MOCK проходит через отдельный `BindExternalSession` до выдачи локальной сессии.
При потере ответа после MFA есть `POST /api/v1/auth/mirea/resume` без кода.
[Контракт Identity](contracts/openapi/identity-service.json) и [условия обновления](backend/identity-service/README.md).
GetMeInfo проверен только на синтетических ответах, а не с университетским аккаунтом.
Быстрая локальная проверка входа: `python3 tools/mock_auth_check.py --restart`.
[Команды подготовки и ограничения](backend/identity-service/README.md#контрольная-проверка-без-docker-и-pulse).

Актуальный статус, проверки и блокеры: [BACKEND_STATUS.md](BACKEND_STATUS.md).

## Студенческий кабинет

Готовый React/Vite интерфейс находится в [frontend/](frontend/README.md). Его
HTTPS MOCK-запуск входит в Compose overlay ниже (порт 8443). Production сборка
не содержит тестовых секретов/кадров и оставляет настоящий университетский
вход отключённым. Подробные команды и браузерные проверки в README фронтенда.

## Локальная проверка

```bash
cd backend/identity-service
./mvnw clean verify

cd ../mirea-integration-service
./mvnw clean verify

cd ../..
docker compose config --quiet
```

## Локальный HTTPS mock-контур

Тестовые сертификаты не добавляются в Git и не меняют системное доверие:

```bash
sh tools/local_tls.sh
ENGINE_PROVIDER=synthetic docker compose --env-file .env.example \
  -f docker-compose.yaml -f docker-compose.https.yaml --profile biometric up --build
curl --cacert infrastructure/https/dev-certs/ca.crt https://localhost:8443/api/v1/auth/session
```

Этот профиль не публикует порты Java/БД напрямую. У REST один loopback origin
https://localhost:8443, прежние Secure/HttpOnly/SameSite cookies и CSRF. Для ротации
тестового сертификата используйте новый каталог выдачи, замените локальный mount
с новым публичным CA и перезапустите proxy. Сертификаты рассчитаны на 7 дней.
Для Verification и Biometric→Engine можно проверить обязательный взаимный TLS в отдельном
локальном процессе: `python3 tools/mock_e2e.py --engine-mtls --verification-mtls`. Другие внутренние
каналы, production CA и KMS остаются отдельной работой.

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
Синтетическая регистрация, безопасная перерегистрация и оставшаяся работа: [Biometric Service](backend/biometric-service/README.md).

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
