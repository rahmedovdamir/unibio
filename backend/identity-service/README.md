# Identity Service

Фоновая очистка в тестовом контуре: каждые 30 с обрабатывается до 100
просроченных входов и 100 сессий; revoked-сессии могут остаться до 24 ч,
не разрешая вход. Запись согласия без привязанного пользователя удаляется
по истечении login, привязанная — спустя 7 дней после срока/отзыва.
Пока доказательство согласия живо, из связанного просроченного login удаляются
redirect и привязка браузера, но техническая ссылка сохраняется.
Это политика live-БД MOCK, не удаление из резервной копии.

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

### Контрольная проверка без Docker и Pulse

Из корня с JDK 21 и собранными обоими Java-сервисами:

```sh
(cd backend/identity-service && ./mvnw -B verify)
(cd backend/mirea-integration-service && ./mvnw -B verify)
python3 tools/mock_auth_check.py --restart
```

По умолчанию прогоняются две отдельные БД и ветки с MFA/без MFA;
`--case mfa` или `--case no-mfa` оставляет одну ветку. `--restart` проверяет
чтение активной сессии и сохранение UUID после перезапуска обеих JVM. Скрипт
проверяет текущий REST и readback временных H2, не требует ввода пароля или OTP
и удаляет свои временные БД. Cookie флаги проверяются по `Set-Cookie`;
встроенный HTTP-клиент намеренно передаёт их только между локальными процессами.
Это не браузерный/HTTPS smoke. Для браузера нужен test HTTPS, и реальные
университетские credentials нельзя вводить в локальный контур.

## REST API `/api/v1`

| Method | Endpoint | Поведение |
|---|---|---|
| GET | `/auth/session` | Текущая сессия или `authenticated=false`; выдаёт CSRF cookie |
| GET | `/auth/account-consent` | Точный текст тестового согласия, его версия, SHA-256 и цель `ACCOUNT_ACCESS` |
| POST | `/auth/mirea/login` | Принимает login/password и подтверждение текущего тестового согласия |
| POST | `/auth/mirea/mfa` | Проверяет challenge, browser-cookie, TTL и одноразовость; передаёт OTP в Integration |
| POST | `/auth/mirea/resume` | Только повтор bind после потери ответа на MFA; исходные browser cookie, CSRF и challengeReference, без OTP |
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

## Двухфазная привязка (только MOCK)

[OpenAPI 3.1](../../contracts/openapi/identity-service.json). Состояния `CHALLENGE_REQUIRED`, `AUTHENTICATED`,
`REQUIRED_ACTION` и `FAILED` явные. Последние два не дают сессии и требуют нового входа.
Неверный код по-прежнему даёт HTTP 401; повторный challenge не сдвигает исходный срок вправо.

1. Внешний результат в mock даёт одноразовый серверный reference. В транзакции Identity
   сериализует создание UUID по issuer + subject, сохраняет pending и монотонное поколение.
   Незавершённое новое поколение блокирует прежнюю сессию при разрешении: если ответ
   потерян, нельзя заранее знать, какую привязку уже видит Integration.
2. Identity вызывает BindExternalSession без открытой транзакции. При недоступности
   Integration автоматически повторяет только этот RPC один раз с теми же данными.
3. Только после проверки квитанции и поколения Identity повторно проверяет browser,
   срок, согласие и активность пользователя, атомарно ротирует локальную сессию
   и потребляет попытку. Время MFA задаётся только для прямого подтверждения mock MFA,
   а не из профиля или времени повтора. Срок cookie не дольше срока привязки.
4. После обрыва между сохранением pending и выдачей cookie после MFA браузер может
   отправить `POST /api/v1/auth/mirea/resume` с JSON `{"challengeReference":"<исходная ссылка>"}`.
   Нужны та же cookie входа и CSRF. До пяти вызовов до текущего срока; одно успешное
   завершение. При потере ответа до записи pending, после подтверждённой выдачи сессии
   либо при входе без MFA (нет ссылки у браузера) начать новый login. Не повторять OTP.
   Logout не удаляет более свежую внешнюю привязку. Удалённый logout и refresh не вызываются.

Обновление: остановить прежние экземпляры Identity и обновить обе стороны вместе.
Старые credential RPC без supports_session_binding отклоняются новой Integration.
Новая Identity не принимает успех без pending_reference. Миграция V5 сохраняет старые
сессии только пока по этой паре не началась новая привязка. Просроченные pending
удаляются каскадно при очистке непривязанной попытки.

## Оставшиеся ограничения

Реальный SSO, привязка реальных внешних секретов, повторное использование/просмотр/отзыв
согласия и подписанные документы ещё не реализованы. Пока каждый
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

## Серверный вход Pulse

`MIREA_AUTH_MODE=pulse` включает проверенный GetMeInfo источник и привязку UUID.
Документ аккаунта задаётся через `PULSE_ACCOUNT_CONSENT_FILE` и
`PULSE_ACCOUNT_CONSENT_VERSION`. HTTPS-форма ручной проверки и команды запуска
описаны в [PULSE_AUTH.md](../mirea-integration-service/PULSE_AUTH.md).
Синтетический сквозной прогон запускается из корня `python3 tools/pulse_auth_check.py`.
