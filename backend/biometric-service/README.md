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

Production KMS/mTLS, batch-импорт и renewal для реальных данных пока не реализованы.

### Lifecycle outbox / inbox (опционально)

Для отдельного тестового брокера включите BIOMETRIC_KAFKA_ENABLED=true и укажите
BIOMETRIC_KAFKA_BOOTSTRAP. Топики: biometric.lifecycle.events.v1 / biometric.lifecycle.dlq.v1;
biometric.enrollment.commands.v1 / biometric.enrollment.dlq.v1. Получатель фиксирует компактный inbox до подтверждения
offset; разрешения по inbox не выдаются. При активации, renewal, отзыве и удалении
событие сохраняется в одной транзакции с профилем. События не содержат кадров,
векторов, QR, session identifiers или секретов. Настройки Kafka по умолчанию
не рассчитаны на production; ограничения ACL, TLS и срок хранения задаёт оператор.
Очередь включается только для стенда. У отправителя lease 30 секунд и до пяти
попыток с backoff, затем оператор видит DEAD в lifecycle_outbox. У получателя после
трёх повторов стойкой ошибки в DLQ идёт только безопасный код и смещение, без payload.
Если DLQ недоступна, offset не подтверждается.
Тест LifecycleKafkaTests поднимает локальный embedded KRaft и проверяет rollback,
доставку, повтор события и открытие batch-задачи только после commit inbox.
Повторный обычный enrollment активного профиля отклоняется.

### Операторский redrive (только локальный MOCK)

По умолчанию выключен. Для стенда — `BIOMETRIC_OPERATOR_REDRIVE_ENABLED=true`;
для outbox дополнительно `BIOMETRIC_KAFKA_ENABLED=true`. Только действующая
сессия MOCK ADMIN с MFA не старше 5 минут и CSRF. Примеры: `POST
/api/v1/admin/operations/outbox/{eventId}/redrive` и `POST
/api/v1/admin/operations/batches/{batchId}/jobs/{jobId}/redrive`, без тела,
с локальной cookie и `X-XSRF-TOKEN`. Ответ 204; повтор, устаревшие/чужие ресурсы
и неподходящее состояние дают 409 без изменения состояния.

- DEAD: допускается только последняя версия агрегата, без активного lease; linked
  команда по подготовке должна ещё ожидаться. Сохраняются event ID/версия для inbox dedup.
- FAILED: только владелец batch; те же job ID, model/source, действующее согласие
  и актуальный профиль. Повтор не меняет лимит очереди, не создаёт ещё одну задачу
  и никогда не активирует кандидат.
- Каждый объект redrive допускает не более одного раза, с аудиторской записью
  operator + ресурс + время в той же транзакции. Не переигрывается содержимое DLQ.
  Attendance, grants, фото, биометрические шаблоны и внешняя запись сюда не входят.

### Пакетная подготовка только синтетических кандидатов

По умолчанию API/worker выключены. BIOMETRIC_BATCH_ENABLED=true включает локальный
mock-admin API и worker (BIOMETRIC_BATCH_WORKER_ENABLED=false разрешает отдельно
проверять admission/брокер). Ширина worker 2 по умолчанию, настройка
biometric.batch-concurrency=1..4; SQL lease 30 с с fencing claim UUID, до 5 попыток
и backoff. До 50 000 живых задач, до 500 согласованных test subject UUID в запросе.

POST /api/v1/admin/enrollment-batches с cookie, CSRF, Idempotency-Key и JSON
{"subjects":["19a56673-ef0e-49ef-b7ba-cde48b86ab59"]} возвращает 202.
GET /api/v1/admin/enrollment-batches/{id} показывает агрегаты только инициатору.
Доступ требует роли ADMIN из подписанного Identity assertion и свежей mock MFA.
Identity выдаёт новым пользователям только STUDENT; для ручной проверки
оператор тестовой БД может отдельно дать ADMIN только своему фиктивному пользователю:
`INSERT INTO identity.user_roles (user_id, role) VALUES ('<mock UUID>', 'ADMIN') ON CONFLICT DO NOTHING;`.
В реальной базе вручную назначать эту роль нельзя. Роль из HTTP-заголовков не принимается.

Worker проверяет действующее согласие и отсутствие активной/ожидающей версии до
получения геометрического synthetic fixture и повторно под блокировками при
записи ciphertext. Сам worker ничего не активирует. COMPLETED означает только
зашифрованный кандидат; владелец подтверждает его обычным enrolment flow с
личным challenge, PAD/quality/1:1. Отзыв и delete отменяют jobs и стирают staging.
Срок staging до 15 минут и не дольше согласия. Повтор по тому же профилю,
согласию, источнику и версии модели не создаёт ещё одну задачу; автоматического
redrive FAILED/EXPIRED нет, синхронное enrollment остаётся доступным.

При Kafka включённой transactional outbox передаёт только непрозрачный job_id
и метаданные профиля. WAITING_EVENT становится QUEUED в транзакции inbox; без
Kafka очередь работает прямо через БД. Получение/повтор команды никогда
не вызывает внешнюю mutation. Без возможности доставки команда ждёт или
истекает, а не переходит незаметно к записи.

Изолированный benchmark:
`POSTGRES_BIN=/opt/homebrew/opt/postgresql@17/bin sh tools/batch_benchmark.sh`.
Проверяются 30 000 synthetic jobs на временной PostgreSQL: admission, lease,
повторная проверка согласия, шифрование/хранение кандидата и отсутствие двойной
записи. Worker processor и SQL настоящие; вместо gRPC inference — детерминированная
2D заглушка. Измеряется throughput оркестрации без паузы scheduler, latency
обработки и выборочный JVM heap (не RSS). Recovery — симуляция остановки после
получения четырёх lease; не OS kill и не оценка настоящей биометрии.


### Перерегистрация (только MOCK)

1. Войти повторно и завершить MFA. Identity добавляет в подписанный assertion время
   реально завершённого MFA; выдача нового assertion это время не обновляет.
   Без этого свидетельства или спустя 5 минут API возвращает 403 STEP_UP_REQUIRED.
2. Получить activeVersionId из GET /me. Отправить POST /renewals с Idempotency-Key,
   cookie и CSRF. Пример JSON:
   {"expectedActiveVersionId":"19a56673-ef0e-49ef-b7ba-cde48b86ab59"}
3. Получить новый challenge. Отправить POST /renewals/{id}/capture с теми же cookie и CSRF
   и JSON {"challenge":"<из шага 2>","frames":["<base64 тестового кадра>"]}.
   Эталон-кандидат берётся только у Integration. Серверный PAD и quality проверяют
   probe; сравнение 1:1 должно пройти и со старым эталоном, и с кандидатом.
4. GET /renewals/{id} возвращает состояние в исходной сессии, без секрета challenge.

Старый эталон остаётся активным до подтверждения. Отказы/TTL очищают только кандидата;
TTL до 60 секунд, не дольше срока MFA, согласия или эталона. До 5 неуспешных capture;
до 3 запусков enrollment/renewal на профиль в минуту. С тем же ключом и ожидаемой версией
в той же сессии старт повторно возвращает ту же операцию; изменённые параметры конфликтуют.
После замены в той же транзакции стираются старые ciphertext, wrapped DEK и nonce,
отзываются выданные непотреблённые grants и незавершённые проверки. Уже отправленный
внешний запрос этим не отменяется. Revoke/delete под той же блокировкой стирают обе версии.
Действия захвата и замены ограничены существующими дедлайнами RPC; блокировка профиля
удерживается до выхода из операции. Это тестовый контур, не доказательство подлинности камеры.
См. ниже независимый ledger для synthetic восстановления.

Текущий cipher — local test wrapping adapter, не KMS. Для тестовой ротации
одним обновлением конфигурации задайте новую BIOMETRIC_MASTER_KEY и её
BIOMETRIC_MASTER_KEY_VERSION (например, local-test-v2). Пока в живых шаблонах
есть старые key_version, передайте соответствующие пары id:base64 через
BIOMETRIC_PREVIOUS_MASTER_KEYS (через запятую, максимум четыре).
Новые версии используют только активный ключ; старые читаются только по точному ID.
Удаление старого ключа допустимо после замены/удаления всех эталонов, которые
на него ссылаются, и учёта резервных копий. Автоматический rewrap не реализован.
Не передавайте ключи в CLI/чат и не помещайте их в Git. Delete/revoke удаляют криптоматериал
из живой БД; очистка backups и saga удаления внешних копий ещё нужны.
Не используйте эти dummy keys и plaintext gRPC для production.

### Восстановление Biometric MOCK из резервной копии

Отдельный opt-in журнал не входит в backup БД. Для локального single-writer теста
до первой операции создайте файл в отдельном защищённом каталоге (mode 0700),
с единственной строкой `UNIBIO-MOCK-LEDGER-1` и завершающим LF; режим файла 0600.
Укажите его абсолютный путь в BIOMETRIC_LEDGER_FILE. Не храните его в Git или
в архиве базы. Файл содержит минимальные псевдонимные идентификаторы и даты,
без фото и ключей. Допустим только test volume с явно ограниченным доступом.
Сервис берёт эксклюзивный lock и делает fsync до SQL commit. Если commit
не состоялся после сохранения файла, следующий запрос на тот же профиль
переиграет запись прежде, чем сможет выдать/потребить grant.

Перед восстановлением остановите экземпляр. Для проверки используйте
самую свежую доверенную копию журнала, независимо от DB snapshot. Хеш
сохраните и сверьте по отдельному защищённому каналу. После restore запустите
с BIOMETRIC_LEDGER_RESTORE_REQUIRED=true и BIOMETRIC_LEDGER_SHA256=<sha256 журнала>.
Отсутствующий, обрезанный или не совпавший по хешу файл не создаётся автоматически.
Readiness, профиль и batch закрыты до применения записей; SQL receipt сохраняется
в транзакции с очисткой. Повторный replay идемпотентен и не удаляет более поздний
эталон, если соответствующая запись уже была применена. После успешного replay
обновите ожидаемый хеш перед новым восстановлением. Для обычного запуска без
restore можно убрать только BIOMETRIC_LEDGER_RESTORE_REQUIRED и BIOMETRIC_LEDGER_SHA256,
но сохраните тот же BIOMETRIC_LEDGER_FILE: после новых записей старый checksum
не отражает текущий журнал. Без включённого журнала нельзя считать произвольное
восстановление безопасным. Кластерная / WORM
устойчивость, автоматическая ротация журнала, восстановление Identity sessions,
архивная retention-политика и межсервисные deletion jobs в этом срезе не заявлены.

BiometricBackupRecoveryTests сохраняет реальный SQL-снимок H2 до удаления,
восстанавливает его с заблокированным доступом и проверяет, что прежний grant
недоступен после replay. Это не удаляет старый зашифрованный эталон из backup-файла.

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

Повтор consume отклоняется даже для той же операции. Consume переводит запись в
`DISPATCH_PENDING` и выдаёт короткоживущее подписанное намерение `attendance.dispatch.intent`,
а не право отправки. Отзыв согласия, удаление и активация новой версии отменяют
`DISPATCH_PENDING` вместе с ещё не использованными grants.

Integration сначала сохраняет одноразовый fence по operation/user/digest, затем только
владелец fence вызывает private `AuthorizeDispatch`. Этот RPC разрешён только
Integration по отдельному ключу и audience. Biometric проверяет актуальность
локального session binding в Identity (без передачи cookie) и под блокировкой
профиля сверяет operation/digest, владельца, binding, consent, template, срок и mode.
**Точка окончательной авторизации**: commit `DISPATCH_AUTHORIZED` и аудита в Biometric.
Ранее завершившиеся revoke/delete/renewal блокируют отправку. Поздние изменения
не отменяют уже авторизованную операцию. Повтор finalize не даёт нового разрешения.

Проверка Identity выполняется перед началом транзакции Biometric, поэтому отзыв
сессии после проверки и до Biometric commit не сериализован с ним. После commit
до первого байта upstream остаётся распределённое окно: операция считается in-flight,
но могла вообще не начаться. Ни один lock не удерживается во время сетевого вызова.
При обрыве/неопределённости мутация не повторяется; только read-only сверка.
При согласованном обновлении остановите прежние экземпляры, чтобы исключить старый
путь. Сохранённые строки CONSUMED не получают право финализации; ранее выданные
assertions старого purpose отвергаются, нужен новый challenge по правилам Attendance.

Ошибки: `application/problem+json`, стабильный `code`, `Cache-Control: no-store`.
IDOR — 404; нет согласия — 403; replay/source version conflict — 409; expiry — 410;
непригодный эталон/источник — 422; limit — 429; недоступный upstream — 503.

### mTLS Verification (локальный тестовый контур)

`python3 tools/mock_e2e.py --engine-mtls --verification-mtls` из корня проверяет
отдельный CA, hostname, client CA, привязку URI SAN к JWT caller для
Attendance/Integration → Biometric, недоступность plaintext и прежний Engine mTLS.
`python3 tools/dev_engine_mtls.py --verification <новый каталог>` выдаёт ключи
на 7 дней без системного импорта; файлы не добавлять в Git. Сервер слушает
loopback по умолчанию (в Compose приватный listener на 0.0.0.0 без публикации 9094).
Переменные трёх сторон: `{VERIFICATION_SERVER,ATTENDANCE_VERIFICATION,INTEGRATION_VERIFICATION}_{MTLS_REQUIRED,CA,CERT,KEY}`.
Нужны полные абсолютные пути в каждом процессе и отличающиеся недефолтные
`BIOMETRIC_SERVICE_IDENTITY_SIGNING_KEY` и `DISPATCH_AUTHORIZER_SIGNING_KEY`.
При ротации тестового CA выпустить новый каталог и согласованно перезапустить
все три владельца канала с новым CA/leaf, никаких plaintext downgrade.
Остальные каналы всё ещё тестовые; эта опция не означает production PKI.
Для Compose добавьте `-f docker-compose.verification-mtls.yaml` к базовому
`-f docker-compose.yaml` и передайте `VERIFICATION_PKI_DIR` с абсолютным путём
к созданному каталогу. Overlay автоматически назначает каждой службе только
её сертификат/приватный ключ и публичный CA. Передайте случайные JWT-ключи
двум env-переменным выше через приватное окружение, не в аргументах и не в Git.
Применяемый Compose-профиль: `--profile biometric`.
Локально проверена итоговая конфигурация overlay, не запуск контейнеров.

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
