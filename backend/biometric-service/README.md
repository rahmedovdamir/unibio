# Biometric Service

Java 21 / Spring Boot, hexagonal boundaries, отдельная БД `biometric` и роль `biometric`.
Первый законченный сценарий — **синтетическое enrollment**:

```text
UniBio session → Identity assertion → отдельное mock-согласие
→ фото от Integration → Engine extract → encrypted PENDING_CONFIRMATION
→ session-bound challenge → PAD + quality + 1:1 → ACTIVE
```

## Реализовано

- Пользователь определяется через приватный Identity gRPC, а не через UUID/headers из браузера.
  Identity assertion подписан, имеет audience `biometric-service`, TTL до 30 с и binding
  к конкретной локальной сессии. Logout/rotation проверяются при следующем HTTP-запросе.
- Отдельный тестовый документ согласия: сервер проверяет версию/хеш, хранит purpose,
  receipt, сроки и отзыв. Действующая запись переиспользуется.
- Исходное изображение получает только Integration. У клиента нет ручки загрузки эталона.
- Кандидат хранится зашифрованным. На каждую версию — отдельный случайный DEK, AES-256-GCM;
  DEK обёрнут локальным test master key. AAD связывает subject/version/consent/model/source/dimension.
- Активация требует server-side PAD PASS, пригодного probe и совпадения с сохранённым эталоном.
  Кадр камеры не заменяет эталон. Порог `0.99999` используется только для deterministic mock vectors.
- Challenge связан с пользователем, сессией, enrollment и конкретной версией. TTL — 60 с,
  до 5 неуспешных capture, до 3 новых enrollment в минуту. Повтор header idempotency key
  возвращает прежний enrollment/challenge; исходный секрет в БД не хранится.
- Изменения сериализуются блокировкой профиля в БД. Двойной capture активирует версию один раз.
  Revoke/delete под той же блокировкой очищают ciphertext, wrapped DEK и nonce.
- Просроченные кандидаты и активные версии очищаются пакетами по 100 каждые 30 с;
  TTL проверяется также при обращении. Изменения и минимальный audit записываются атомарно.
- Verification для Attendance: транзакция связана с владельцем, локальной сессией,
  версией шаблона, согласием, operation UUID и точным digest операции.
- Challenge действует до 60 с и не дольше переданного deadline/срока шаблона; до 5 отказов
  capture, до 5 новых транзакций на профиль в минуту. PAD + quality + 1:1 проверяются сервером.
- Успех выдаёт opaque grant до 30 с, ограниченный deadline. Только внутренний Attendance caller
  может однократно потребить его и получить dispatch assertion до 15 с для Integration.
  Перед потреблением заново проверяются Identity session, согласие и активная версия;
  конкурентные consume сериализуются блокировкой профиля. Revoke/delete отменяют pending grants.
- REST не возвращает embeddings, изображения или similarity. Capture JSON ограничен 7 MiB
  до разбора, кадр — 1 MiB, до 5 кадров, суммарно до 5 MiB. Документ согласия — до 64 KiB JSON.

## Контур и ограничения

Сейчас `BIOMETRIC_MODE=mock`: документ и receipt **не являются подписанным согласием на
реальную биометрию**. Разрешены только Identity source MOCK, Integration source MOCK и
Engine source MOCK. В Integration возвращается программно созданный PNG, не фото СДО.

OpenCV остаётся рабочим CPU-провайдером Engine, но имеет source LOCAL_TEST и пока не содержит
PAD. Синтетическое согласие не разрешает импорт реальных фото; несоответствие источников
отклоняется. Для реального enrollment ещё нужны разрешённый СДО-источник, полноценное
оформление согласия и PAD. Автоматического переключения на synthetic нет.

Renewal, outbox/batch и
production KMS/mTLS пока не реализованы. Повторный enrollment активного профиля отклоняется;
замена потребует отдельного подтверждённого renewal flow.

Текущий cipher — local test wrapping adapter, не KMS. Delete/revoke удаляют криптоматериал
из живой БД; очистка backups, revocation ledger и saga удаления внешних копий ещё нужны.
Не используйте эти dummy keys и plaintext gRPC для production.

## Запуск mock-сценария

Из корня проекта:

```bash
ENGINE_PROVIDER=synthetic docker compose --profile biometric up --build
```

Это явно выбирает тестовый Engine, которому не нужны ONNX-веса. Обычный профиль Engine
по умолчанию использует OpenCV. Новый PostgreSQL bootstrap идемпотентно создаёт отдельную БД
и роль; существующий volume удалять не нужно. Пароль уже существующей роли автоматически
не меняется при изменении `.env`.

| Endpoint | Адрес |
|---|---|
| Biometric REST | `http://localhost:8083/api/v1/biometrics` |
| Identity internal gRPC | `identity-service:9093`, без host port |
| Verification internal gRPC | `biometric-service:9094`, без host port |
| Engine gRPC | `biometric-engine:9092`, отдельная private network |

Cookie `__Host-unibio` имеет Secure, HttpOnly, SameSite=Lax, Path=/; для браузерного стенда
нужен HTTPS reverse proxy. Все изменения требуют cookie и CSRF header `X-XSRF-TOKEN`.
Получить `XSRF-TOKEN` можно через `GET /consent-document` или `GET /me`.
`X-User-Id`, `X-Verified`, роли и source из клиента не являются доказательством идентичности.

## REST `/api/v1/biometrics`

[OpenAPI 3.1](../../contracts/openapi/biometric-service.json).

| Method | Path | Назначение |
|---|---|---|
| GET | `/consent-document` | Точный mock-текст, версия, хеш, CSRF cookie |
| GET | `/me` | Состояние профиля, active version UUID, состояние согласия |
| POST | `/consents` | Проверить документ и записать отдельный mock receipt |
| POST | `/enrollments` | Создать кандидата из server-side source, обязательный `Idempotency-Key` |
| GET | `/enrollments/{id}` | Собственный статус; challenge повторно не раскрывается |
| POST | `/enrollments/{id}/capture` | PAD + quality + compare; только текущий владелец и исходная сессия |
| POST | `/verifications/{id}/capture` | PAD + quality + compare для транзакции Attendance |
| GET | `/verifications/{id}` | Собственный статус; grant reference доступен только пока он действителен |
| POST | `/consents/{id}/revoke` | Отзыв и немедленное блокирование/очистка шаблона |
| DELETE | `/me` | HTTP 202; локальное удаление криптоматериала выполняется в транзакции |

POST `/consents` после отображения документа:

```json
{"accepted":true,"version":"mock-biometric-v1","documentHash":"<hash из consent-document>"}
```

POST `/enrollments` возвращает `id`, `state=PENDING_CONFIRMATION`, `challenge`, `expiresAt`,
`remainingAttempts`, `source=MOCK`. Тело запроса не принимает фотографию или subject ID.

POST `/enrollments/{id}/capture`:

```json
{"challenge":"<opaque challenge>","frames":["<Base64 PNG phase 0>","<Base64 PNG phase 1>","<Base64 PNG phase 2>"]}
```

Только в mock-сценарии кадры создаются `unibio_engine.synthetic.fixture_png(0, phase)`.
Реальный frontend в дальнейшем передаёт свежий разрешённый camera capture, а не такие fixtures.

HTTP 200 capture может вернуть отказ проверки с `code`, например FACE_MISMATCH или
PRESENTATION_INCONCLUSIVE. Успех регистрации определяется `state=ACTIVE`; нет клиентского
флага `verified=true`. После пяти отказов state FAILED, кандидат очищен.

## Verification для Attendance

Создание доступно только по private `VerificationService.CreateChallenge`; caller передаёт
локальную session token, operation UUID, digest и deadline. Biometric разрешает session через
Identity и возвращает transaction ID и challenge. QR и embeddings в Attendance не передаются
из Biometric; сам Biometric получает только digest. Детали — [shared contract](../shared/README.md#verification-v1).

Capture имеет тот же JSON, что enrollment, но адрес `/verifications/{id}/capture`.
`state=VERIFIED` означает прохождение проверки; `grantRef` не является подтверждением отметки.
Attendance должен потребить его через private `ConsumeGrant` и отправить возвращённый assertion
в Integration с неизменённой операцией/QR. Браузер не может сам вызвать consume или создать
verification с выбранным user UUID. Сквозной mock-flow реализован в [Attendance](../attendance-service/README.md).

Повтор consume отклоняется даже для той же операции. Если ответ потерян, нельзя создавать
новую внешнюю запись вслепую: orchestration должна сохранить intent и обработать неопределённость.
После завершённого consume отзыв не отзывает уже выданный короткий assertion; это граница
авторизации dispatch, а не механизм отмены внешней операции. Для последующих операций
всегда нужен новый актуальный grant.

Ошибки: `application/problem+json`, стабильный `code`, `Cache-Control: no-store`.
IDOR — 404; нет согласия — 403; replay/source version conflict — 409; expiry — 410;
непригодный эталон/источник — 422; limit — 429; недоступный upstream — 503.

## Проверки

```bash
cd backend/biometric-service
./mvnw clean verify
```

Тесты используют H2 PostgreSQL mode и mocks портов: consent gates, session/owner binding,
PAD/mismatch/quality, expiry during RPC, revoke/delete, concurrent capture/revoke, envelope
encryption and AAD, cleanup, CSRF и ограничения тела запроса. Для дополнительного теста с
настоящим Python Engine запускайте synthetic Engine и задайте `ENGINE_TEST_PORT`,
`ENGINE_FIXTURE_DIR` с файлами `frame-0.png`..`frame-2.png`, затем:

```bash
./mvnw -Dtest=EngineEnrollmentContractTests test
```

Этот межъязыковой тест вызывает настоящие Extract/EvaluatePresentation/Compare, активирует
версию в тестовой БД, проводит verification, потребляет grant и удаляет профиль.
Никаких фотографий людей в тестах нет. Отдельно проверяются consume races, отзыв/смена версии,
operation/session binding, deadlines и private gRPC service identity.

Статус всех связанных сервисов также проверяется `clean verify` в Identity и Integration.
Тесты H2 не заменяют PostgreSQL/Testcontainers; Docker build/run проверяется отдельно.
