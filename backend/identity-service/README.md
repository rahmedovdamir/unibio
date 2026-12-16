# Identity Service

Identity & Access boundary UniBio: проверенная университетская идентичность, локальный UUID,
opaque-сессия, профиль и согласие для обработки данных аккаунта.

## Текущий контур

Работает только синтетический mock login/MFA через Integration. Identity принимает логин,
пароль и OTP на время запроса, передаёт их по внутреннему gRPC и не сохраняет/не журналирует.
Внешний SSO-протокол, cookies и токены университета остаются ответственностью Integration.

Для реального контура ещё нужны настоящий SSO-адаптер, HTTPS/mTLS, управляемые ключи,
утверждённые документы и полная процедура работы с согласиями. Тестовый документ из API
не является согласием для реальной обработки персональных данных или биометрии.

## Запуск и проверка

Требуются Java 21, PostgreSQL с БД `identity` и Integration gRPC на `localhost:9091`.

```bash
./mvnw clean verify
./mvnw spring-boot:run
```

HTTP: `8081`; Flyway: `src/main/resources/db/migration`; health: `/actuator/health`.
Тесты используют H2 и in-process gRPC без МИРЭА и Docker.

## REST API `/api/v1`

| Method | Endpoint | Поведение |
|---|---|---|
| GET | `/auth/session` | Текущая сессия или `authenticated=false`; выдаёт CSRF cookie |
| GET | `/auth/account-consent` | Точный текст тестового согласия, его версия, SHA-256 и цель `ACCOUNT_ACCESS` |
| POST | `/auth/mirea/login` | Принимает login/password и подтверждение текущего тестового согласия |
| POST | `/auth/mirea/mfa` | Проверяет challenge, browser-cookie, TTL и одноразовость; передаёт OTP в Integration |
| POST | `/auth/logout` | Отзывает локальную сессию и очищает cookie |
| GET | `/me` | UUID, роли, статус и минимальный профиль текущего пользователя |

Прежние публичные `GET /auth/mirea/start` и `/auth/mirea/callback` отключены.
Legacy gRPC-контракты сохранены для совместимости; через REST они больше не вызываются.

Последовательность для frontend:

1. `GET /auth/session`, прочитать cookie `XSRF-TOKEN`.
2. `GET /auth/account-consent`, показать текст и отдельное подтверждение пользователю.
3. `POST /auth/mirea/login` с `X-XSRF-TOKEN`, cookie и JSON:

```json
{
  "login": "student",
  "password": "mock-password",
  "consentAccepted": true,
  "consentVersion": "mock-account-v1",
  "consentHash": "<hash из /auth/account-consent>"
}
```

4. Ответ `CHALLENGE_REQUIRED` содержит `challengeReference`, `expiresAt`; browser binding
   передаётся только в HttpOnly cookie. `POST /auth/mirea/mfa` с тем же CSRF header/cookies:

```json
{"challengeReference":"<reference>","code":"123456"}
```

5. Ответ `AUTHENTICATED` устанавливает локальную session cookie. Если mock MFA выключена,
   такой ответ возвращается сразу из login. Токен сессии не возвращается в JSON.

Все POST защищены CSRF, включая вход и MFA. Ошибки — `application/problem+json`
со стабильным `code`, без credentials; чувствительные ответы имеют `Cache-Control: no-store`.

## Данные и защита

- Cookie `__Host-unibio` и `__Host-unibio-login`: Secure, HttpOnly, SameSite=Lax, **Path=/**,
  без Domain. Для браузерного стенда нужен HTTPS. Не ослабляйте cookie flags.
- В БД — только SHA-256 сессионного токена и browser binding; login attempts имеют TTL,
  серверную привязку к браузеру и блокировку строки при завершении.
- Согласие связано с серверной попыткой, затем с подтверждённым UUID; сохраняются версия,
  хеш текста, цель, время, срок, серверная ссылка на запись оформления и поле отзыва.
- Биометрическое согласие не запрашивается и не подразумевается входом.
- Повторный вход сохраняет UUID и отзывает предыдущие локальные сессии пользователя.
- `X-User-Id`, `X-User-Role`, `X-Verified` не являются доказательством идентичности.
- Каждый gRPC-вызов имеет deadline и service identity `sub=identity-service`.

## Оставшиеся ограничения

Реальный SSO, привязка внешней сессии к UUID, повторное использование/просмотр/отзыв согласия,
фоновая очистка истёкших записей и подписанные документы ещё не реализованы. Пока каждый
mock login требует подтверждения тестового документа. Logout отзывает только сессию UniBio.
Локальные gRPC plaintext и dummy keys допустимы только для mock-стенда.

## Private session resolution

`SessionService.ResolveSession` слушает internal порт 9093 (без host port в Compose).
Callers — biometric-service и attendance-service, JWT issuer unibio-internal, audience identity-service,
TTL ≤ 60 с. Ответ подписан отдельным USER_ASSERTION_SIGNING_KEY и предназначен только
вызывающему сервису (audience из проверенной service identity), TTL ≤ 30 с; session binding меняется при rotation. Не выдаёт новую
локальную сессию и не принимает user ID из запроса. Проверяется существующий ResolveSessionUseCase,
поэтому revoked/expired sessions не разрешают последующие Biometric HTTP-запросы.
Для локального стенда plaintext и HMAC; mTLS/управляемые ключи остаются следующим этапом.
