# UniBio

Платформа регистрации, защищённого хранения и проверки биометрических профилей. Отметка посещаемости через QR + биометрию используется как первый демонстрационный сценарий.

## Текущий статус

- `backend/identity-service` — первый вертикальный срез: mock MIREA login через Integration, подтверждённая внешняя привязка, локальный пользователь, opaque-сессия, `/auth/session`, `/me` и logout.
- `backend/mirea-integration-service` — mock/Pulse attendance adapters, защищённый `SubmitAttendance`, а также mock-only University Identity/SSO gRPC.
- `backend/shared` — версионированные protobuf-контракты внутренних gRPC API.
- `ARCHITECTURE.md` — целевая архитектура платформы.

Реальный SSO/MFA/Pulse, frontend и остальные bounded contexts в этом инкременте не реализованы. Реальные запросы к МИРЭА по умолчанию отключены.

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

Один PostgreSQL содержит отдельные БД `identity` и `integration`. `infrastructure/postgres/init/01-create-identity-database.sql` и одноразовый `postgres-init` идемпотентно создают `identity`, в том числе для уже существующего volume. Удалять volume или выполнять `docker compose down -v` не требуется.

Mock login:

1. браузер открывает `GET http://localhost:8081/api/v1/auth/mirea/start`;
2. Integration выдаёт короткоживущий одноразовый mock authorization response;
3. Identity создаёт/находит `(issuer, external_subject)` и локальный UUID, затем устанавливает `__Host-unibio`;
4. `GET /api/v1/auth/session` и `GET /api/v1/me` используют только серверную сессию;
5. `POST /api/v1/auth/logout` требует CSRF token, отзывает серверную сессию и очищает cookie.

Cookie имеет `Secure`, поэтому для стенда за reverse proxy нужен HTTPS. Не отключайте флаги cookie ради локального запуска и не переносите токен в `localStorage`.

Подробности:

- `backend/identity-service/README.md` — REST, session/CSRF, конфигурация и ограничения;
- `backend/mirea-integration-service/README.md` — mock SSO и attendance;
- `backend/shared/README.md` — protobuf и service identity contracts.

Не добавляйте в репозиторий реальные cookies, токены, пароли, OTP или биометрические данные. Все ключи в `.env.example` — dummy-значения только для локального mock-стенда.
