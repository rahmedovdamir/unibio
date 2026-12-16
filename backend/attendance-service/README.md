# Attendance Service

Java 21 / Spring Boot, hexagonal boundaries, отдельная БД и роль `attendance`.
Работает только в mock-контуре; source университетской личности должен быть MOCK.

## Сценарий

```text
UniBio session → Identity assertion (audience attendance-service)
→ QR validation in Integration → durable attempt
→ Biometric challenge → camera capture directly to Biometric
→ opaque grant → private ConsumeGrant → durable DISPATCHING
→ Integration SubmitAttendance → CONFIRMED / REJECTED / UNKNOWN
```

Изображения, embeddings и similarity в Attendance не передаются. Пароль, OTP,
университетские cookies и biometric grant здесь не сохраняются. Локальная session token
и dispatch assertion живут только во время текущего запроса. В БД — UUID, session binding,
хеш idempotency key, digest операции, fingerprint QR, сроки и результат.

## REST `/api/v1/attendance/attempts`

[OpenAPI](../../contracts/openapi/attendance-service.json). HTTP по умолчанию: `8084`.
Cookie `__Host-unibio` и CSRF `X-XSRF-TOKEN` — те же, что в Identity/Biometric.
Все браузерные сервисы должны находиться за одним HTTPS origin; CSRF cookie можно
получить через Identity `GET /api/v1/auth/session`.

| Method | Path | Назначение |
| --- | --- | --- |
| POST | `/` | Создать попытку; обязательный `Idempotency-Key` |
| GET | `/{id}` | Собственный статус, только исходная сессия |
| POST | `/{id}/confirm` | Потребить grant и отправить отметку один раз |

Создание: `{"qr_payload":"<UUID либо разрешённый Pulse URL>"}`.
Ответ: `attempt_id`, `status=WAITING_BIOMETRIC`, `verification_id`, `challenge`, `expires_at`, `source=MOCK`.

Capture идёт в `POST /api/v1/biometrics/verifications/{verification_id}/capture`;
формат — [Biometric README](../biometric-service/README.md#verification-для-attendance).
При `state=VERIFIED` клиент получает `grantRef` и подтверждает попытку:

```json
{"grant_ref":"<grantRef из Biometric>","qr_payload":"<точный исходный QR>"}
```

QR передаётся повторно, чтобы Attendance мог проверить digest без хранения исходного QR.
Изменение даже текстового представления QR конфликтует с исходной операцией.
Клиентский `verified=true` не заменяет grant. Успех определяется только `status=CONFIRMED`
с upstream receipt; mock не означает настоящую отметку в Pulse.

## Идемпотентность и сбои

- Повтор ключа/сессии/payload возвращает ту же попытку. Изменённый payload — 409.
  Повтор завершённой операции не требует доступности Integration.
- До 5 новых попыток в минуту; deadline до 60 с, сокращается по ответу Biometric.
  Это локальная политика mock, не известный срок QR Pulse.
- Блокировка строки subject в БД сериализует reserve/confirm. Параллельные confirm
  дают не более одного consume и одного dispatch. Сетевые вызовы выполняются вне транзакций БД.
- Перед consume сохраняется `AUTHORIZING`. Потеря ответа/сбой до durable dispatch
  отменяет попытку: `CANCELLED`; автоматического повторного consume нет.
- После consume, до отправки сохраняется `DISPATCHING`. Timeout, потеря ответа или
  crash в этом состоянии дают `UNKNOWN`, а не успех или retryable error.
- Каждые 5 с восстанавливаются до 100 зависших/просроченных операций. Lease обработки — 15 с;
  RPC consume ограничен 3 с, dispatch — 5 с. Восстановление не выполняет внешнюю запись.
- При UNKNOWN/активном dispatch новые операции и подтверждения других попыток этого
  пользователя блокируются. Пока lesson ID/reconciliation не доступны, блокировка
  консервативно относится ко всем QR пользователя. Сверка в Pulse сама по себе
  не меняет локальное состояние: нужен будущий подтверждённый reconciliation flow.
- Из-за одного использования grant потерянный ответ consume нельзя восстановить повтором.
  Повторная новая проверка допустима только если dispatch ещё не мог произойти.

Авторизацию определяет момент consume в Biometric. После него уже выданный короткий
assertion нельзя отозвать локально; отдельный механизм отмены до dispatch пока отсутствует.
Outbox, административный reconciliation, расписание, frontend и реальная авторизация
остаются следующими этапами. HMAC/plaintext/dummy keys допустимы только для mock-стенда.

## Проверки и запуск

```bash
./mvnw clean verify
```

Тесты на H2: session/owner/source/CSRF, idempotency, конкурентный confirm, expiry,
потерянный consume, UNKNOWN и восстановление после crash. RPC mapping проверяется отдельно.
H2 не заменяет проверку PostgreSQL. Из корня:

```bash
ENGINE_PROVIDER=synthetic docker compose --profile biometric up --build
```

Профиль добавляет Engine, Biometric и Attendance. `postgres-init` создаёт новую БД/роль
без удаления volumes; пароль существующей роли автоматически не меняется.

Сквозной HTTP/gRPC-тест без Docker: после `./mvnw verify` во всех четырёх Java-сервисах
и установки Engine выполните `python3 tools/mock_e2e.py` из корня. Он запускает отдельные
JVM с H2 и synthetic Engine на временных портах, проверяет login/MFA, enrollment,
verification, mock confirmed, duplicate confirm и revoke; затем останавливает процессы.
Spring test classpath читается из Surefire reports, test resources в runtime не включаются.
Запросов к университету и фотографий людей в тесте нет.
