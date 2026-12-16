# Identity Service

Локальный Identity & Access boundary UniBio. Первый вертикальный срез:

```text
mock MIREA login → verified external identity → User + ExternalAccountLink
→ opaque local session → /auth/session и /me → logout
```

Сервис не реализует протокол университета и не принимает пароли, OTP, внешние cookies, access/refresh tokens или client-supplied `verified=true`.

## Запуск и проверка

Требуются Java 21, PostgreSQL с БД `identity` и Integration gRPC на `localhost:9091`.

```bash
./mvnw clean verify
./mvnw spring-boot:run
```

Полный mock-стенд из корня репозитория:

```bash
docker compose up --build
```

- HTTP: `8081`;
- runtime БД: `jdbc:postgresql://localhost:5432/identity`, schema `identity`;
- Flyway: `src/main/resources/db/migration`;
- health: `GET /actuator/health`;
- tests используют H2 в PostgreSQL mode и in-process gRPC, не обращаясь к МИРЭА или Docker.

## REST API `/api/v1`

| Method | Endpoint | Поведение |
|---|---|---|
| GET | `/auth/mirea/start` | Создаёт server-side login attempt, browser-binding cookie и `302` на разрешённый mock authorization endpoint |
| GET | `/auth/mirea/callback?code=...&state=...` | Проверяет state/browser/TTL/single-use, завершает mock login через gRPC, делает upsert и выдаёт локальную session cookie |
| GET | `/auth/session` | `200`: `{ "authenticated": false }` либо текущие UUID, roles, expiry и `source=MOCK`; также выдаёт CSRF cookie |
| POST | `/auth/logout` | Требует local session и CSRF header; отзывает серверную сессию, очищает cookie, `204` |
| GET | `/me` | Минимальный профиль только текущего пользователя: UUID, status, roles, createdAt, issuer, displayName, source |

Start не принимает произвольный redirect. Callback всегда использует configured `MIREA_LOGIN_REDIRECT_URI`, а успешный redirect идёт только на `LOGIN_FRONTEND_SUCCESS_URI`. Authorization URL, полученный от Integration, дополнительно проверяется по scheme/host/port/path allowlist.

Ошибки имеют `Content-Type: application/problem+json` и стабильный `code`, например `UNKNOWN_STATE`, `LOGIN_ATTEMPT_EXPIRED`, `LOGIN_ATTEMPT_REPLAYED`, `AUTH_REQUIRED`, `FORBIDDEN`. Stack traces, authorization code, tokens и cookie values в ошибки не включаются. Sensitive responses имеют `Cache-Control: no-store`.

## Session и CSRF

Session token — случайные 32 байта (256 бит), Base64URL без padding. В `local_sessions` сохраняется только SHA-256 hex digest, user ID, expiry и revocation timestamp. Token не возвращается в JSON и не должен сохраняться в `localStorage`.

```text
__Host-unibio=<opaque>; Secure; HttpOnly; SameSite=Lax; Path=/
```

`Domain` не задаётся. Отдельная короткоживущая `__Host-unibio-login` связывает callback с браузером и также имеет `Secure`, `HttpOnly`, `SameSite=Lax`.

Для logout:

1. выполнить `GET /api/v1/auth/session`;
2. прочитать non-HttpOnly cookie `XSRF-TOKEN`;
3. отправить её значение в `X-XSRF-TOKEN` вместе с session cookie.

Spring Security защищает изменяющие операции через CSRF. Текущий пользователь определяется исключительно серверной сессией; `X-User-Id`, `X-User-Role`, `X-Verified` и аналогичные заголовки игнорируются. Повторный вход того же `(issuer, external_subject)` сохраняет internal UUID, отзывает прежние локальные сессии пользователя и создаёт новую. Повторный callback отклоняется и не создаёт сессию.

Cookie намеренно остаётся `Secure`; для browser-стенда за proxy требуется HTTPS. Не ослабляйте cookie flags ради HTTP.

## Данные и роли

- `User`: internal UUID, status, createdAt, roles;
- `ExternalAccountLink`: уникальные `(issuer, external_subject)`, user ID, linkedAt, минимальный displayName и `source=MOCK`;
- `LocalSession`: только token hash, user ID, expiresAt, revokedAt;
- `LoginAttempt`: только state/browser-binding hashes, fixed redirect URI, expiry, consumedAt;
- новый пользователь получает только `STUDENT`.

`SUPPORT`, `ADMIN`, `SECURITY_AUDITOR` определены для следующих инкрементов, но первый администратор автоматически не создаётся и endpoint смены ролей отсутствует. Email не является stable external subject.

## Integration gRPC

Protobuf генерируется из `../shared/src/main/proto` (`unibio.integration.v1.UniversityIdentityService`). Каждый вызов имеет deadline и service identity JWT в metadata `authorization`; subject — `identity-service`. Локальный канал использует plaintext только для mock-стенда. Production mTLS и управляемые ключи оставлены следующим этапам.

Основные настройки находятся в `.env.example` и `application.yaml`. Dummy `SERVICE_IDENTITY_SIGNING_KEY` должен совпадать с Integration только на локальном стенде.

## Ограничения mock-инкремента

- только один configured mock identity по умолчанию; нет реального SSO/MFA/Pulse;
- Integration хранит pending mock codes в памяти одного экземпляра;
- нет frontend, admin panel, role assignment, OAuth/OIDC provider, Kafka или Redis;
- нет фоновой очистки expired login attempts/sessions; TTL проверяется при использовании;
- gRPC plaintext и dummy keys не предназначены для production;
- logout отзывает только локальную сессию UniBio и не является университетским SSO logout.
