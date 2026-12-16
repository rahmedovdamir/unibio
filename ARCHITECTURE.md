# UniBio — итоговая архитектура проекта

**Статус:** проектная архитектура (MVP, интеграционный пилот и развитие).  
**Версия документа:** 1.0  
**Дата:** 16 декабря 2026 г.  
**Контекст:** университетский хакатон РТУ МИРЭА. Название UniBio — рабочее.

## Назначение

UniBio — единая платформа регистрации, защищённого хранения и управления биометрическими профилями студентов с унифицированным интерфейсом подтверждения личности для подключаемых сервисов.

Первый прикладной сценарий — вход с учётной записью РТУ МИРЭА, получение профиля, регистрация биометрии, сканирование настоящего QR-кода занятия, обязательная проверка личности и передача подтверждённой операции в «Пульс РТУ МИРЭА» (при наличии согласованного доступа к API). Расписание — вспомогательная функция, а не ядро продукта.

Начальная конфигурация: один Linux-сервер, четыре Java-микросервиса и один Python-сервис вычислений, React PWA, отдельные логические БД PostgreSQL, Redis и Kafka. Все сервисы развёртываются независимо через Docker Compose. Windows, Go и Kubernetes на старте не требуются.

**Граница проекта:** реализация собственного движка и хранилища демонстрируется на синтетических/разрешённых тестовых данных. Промышленное использование настоящей биометрии требует определения допустимого правового режима; одна лишь возможность получить фото и согласие недостаточна. Реальная запись посещения допускается только через согласованный интерфейс и для текущего студента, находящегося на занятии. При отсутствии разрешения используется тестовая среда. Mock не выдаётся за реальную отметку.

| Архитектура | Применение |
|---|---|
| Microservices Architecture | Независимые сервисы и масштабирование |
| Hexagonal Architecture | Внутреннее устройство сервисов |
| DDD / Bounded Contexts | Разделение предметных областей |
| Event-Driven Architecture | Асинхронные задания и события Kafka |
| Database per Service | Владение данными и отдельные права доступа |
| RPC Architecture | Внутренние синхронные вызовы gRPC |
| REST Architecture | API для браузера и внешних клиентов |
| Adapter Pattern | MIREA API, биометрические модели и провайдеры |
| Saga / Process Manager | Управление долгоживущими операциями |
| Security by Design / Privacy by Design | Ограничение целей, доступов и сроков хранения |

## Содержание

- [1. Итоговая архитектура UniBio](#1-итоговая-архитектура-unibio)
- [2. Разделение на микросервисы](#2-разделение-на-микросервисы)
- [3. Hexagonal Architecture внутри сервисов](#3-hexagonal-architecture-внутри-сервисов)
- [4. Взаимодействие микросервисов](#4-взаимодействие-микросервисов)
- [5. Независимые базы данных](#5-независимые-базы-данных)
- [6. Biometric Engine и хранение шаблонов](#6-biometric-engine-и-хранение-шаблонов)
- [7. Основные пользовательские пайплайны](#7-основные-пользовательские-пайплайны)
- [8. Интеграция с РТУ МИРЭА](#8-интеграция-с-рту-мирэа)
- [9. Публичный API и Frontend](#9-публичный-api-и-frontend)
- [10. Информационная безопасность и законодательство](#10-информационная-безопасность-и-законодательство)
- [11. Структура репозитория](#11-структура-репозитория)
- [12. Окончательный стек](#12-окончательный-стек)
- [13. Инфраструктура и масштабирование](#13-инфраструктура-и-масштабирование)
- [14. Тестирование и наблюдаемость](#14-тестирование-и-наблюдаемость)
- [15. План реализации MVP](#15-план-реализации-mvp)
- [16. Главные архитектурные правила проекта](#16-главные-архитектурные-правила-проекта)
- [Итоговое архитектурное решение](#итоговое-архитектурное-решение)
- [Примечание о статусе реализации и источники](#примечание-о-статусе-реализации-и-источники)

## 1. Итоговая архитектура UniBio

```mermaid
flowchart TB
    U["Студент · React / JavaScript / PWA"]
    X["Подключаемые сервисы · OAuth client"]
    subgraph APP["Linux · Application Plane"]
        NG["Nginx · HTTPS / Reverse Proxy"]
        ID["Identity Service · Java"]
        MI["MIREA Integration Service · Java"]
        AT["Attendance Service · Java"]
        BIO["Biometric Service · Java"]
        K[("Kafka · Commands / Events")]
        RD[("Redis · Sessions / Limits")]
        PG[("PostgreSQL · Database per Service")]
        NG -->|REST| ID
        NG -->|REST| AT
        NG -->|REST| BIO
        ID -->|gRPC| MI
        AT -->|gRPC| BIO
        AT -->|gRPC| MI
        BIO -->|gRPC · authorized profile source| MI
        ID & MI & AT & BIO --> K
        K --> BIO
        ID & MI & AT & BIO --- PG
        ID & AT --- RD
    end
    subgraph SEC["Restricted Biometric Plane"]
        ML["Biometric Engine · Python / ONNX"]
        KEY["Vault / KMS"]
        TMP["Optional short-lived encrypted staging"]
    end
    P["Pulse / University SSO"]
    E["Approved biometric provider · future"]
    U -->|HTTPS| NG
    X -->|HTTPS / scoped API| NG
    MI <-->|Supported university protocol| P
    BIO <-->|gRPC mTLS| ML
    BIO -->|Approved provider API| E
    BIO & MI --> KEY
    BIO -.-> TMP
```

Стрелки показывают логические связи, а не право произвольного доступа. Общий PostgreSQL содержит отдельные базы и учётные записи. Python не доступен из интернета, не получает токены МИРЭА и не имеет прямого доступа к PostgreSQL, Kafka, Vault или каталогу студентов. В реальной защищённой среде биометрическую БД и ключи выделяем физически.

Nginx выполняет TLS termination, маршрутизацию, ограничения размера тела и базовый rate limiting. Identity отвечает за проверку сессии и выдачу локальных полномочий. Каждый сервис самостоятельно проверяет полномочия; доверять заголовку `X-User-Id` от браузера нельзя. Межсервисная аутентификация отделена от пользовательской.

## 2. Разделение на микросервисы

| Сервис | Язык | Ответственность | Протоколы |
|---|---|---|---|
| `identity-service` | Java | Пользователь UniBio, привязка аккаунта, роли, локальная сессия, OAuth-клиенты/полномочия | REST, gRPC, Kafka |
| `mirea-integration-service` | Java | Внешний SSO, внешние токены, профиль, разрешённые фото, расписание, адаптер посещаемости | gRPC, HTTPS, Kafka |
| `biometric-service` | Java | Согласия, жизненный цикл шаблона, задачи импорта, проверка 1:1, одноразовые доказательства | REST, gRPC, Kafka |
| `biometric-engine` | Python | Вычисления: детекция, alignment, quality, PAD, embedding, similarity | gRPC |
| `attendance-service` | Java | Оркестрация QR-сценария, расписание, решение о вызове Pulse, состояние операции | REST, gRPC, Kafka |

### 2.1. Identity Service

Bounded Context: Identity & Access. Агрегаты `User`, `ExternalAccountLink`, `Session`, `RegisteredClient`.

- Приём логина, пароля и кода 2FA от фронтенда UniBio и передача в Integration без сохранения секретов; сопоставление проверенного идентификатора `(issuer, external_subject)` с внутренним UUID.
- Локальная сессия: cookie `__Host-unibio` с Secure, HttpOnly, SameSite=Lax, Path=/; CSRF-защита для изменяющих операций. Длительность и продление по политике.
- Внутренние короткоживущие assertions для передачи идентичности сервисам, подпись, audience, issuer и срок; пользовательские полномочия не подменяют service identity.
- Роли STUDENT, SUPPORT, ADMIN, SECURITY_AUDITOR; администратор не получает автоматически доступ к биометрии. Повторное подтверждение для чувствительных операций.
- Внешним клиентам выдаются отдельные scoped service credentials через стандартный OAuth-компонент в согласованной конфигурации; собственный криптографический OAuth-сервер не пишем. Для MVP достаточно одного зарегистрированного клиента Attendance.
- Logout аннулирует локальную сессию; отзыв привязки инициирует уничтожение внешних токенов. Logout не равен отзыву биометрического согласия.

### 2.2. MIREA Integration Service

Bounded Context: University Integration. Агрегаты `ExternalSession`, `LoginAttempt`, `UpstreamOperation`.

- Единственная точка взаимодействия с Pulse и университетским SSO: серверный вход по логину/паролю, обработка MFA challenge и подтверждающего кода из формы UniBio.
- Внешние токены/сессии принадлежат конкретному пользователю, шифруются и не выходят в другие сервисы или браузер. Refresh сериализуется по аккаунту; при отзыве/истечении требуется вход.
- Профиль, расписание и доступное фото запрашиваются через разрешённые методы. Отсутствие фото — штатный сценарий.
- Принимает команды отметки только от Attendance с действительным серверным разрешением, связанным с текущей операцией. Самостоятельной публичной ручки отметки нет.
- Anti-Corruption Layer преобразует внешний протокол в наши DTO. Внутренние доменные модели не зависят от структуры Pulse.
- HTTP/gRPC-клиенты, таймауты, circuit breaker, ограничения upstream, нормализация ошибок и учёт неопределённого результата записи.

### 2.3. Biometric Service

Bounded Context: Biometric Lifecycle & Verification. Агрегаты `BiometricProfile`, `TemplateVersion`, `Consent`, `EnrollmentJob`, `VerificationTransaction`, `VerificationGrant`.

- Единственный владелец биометрических данных и состояния согласий; модули Consent и Profile отделены внутри сервиса, чтобы атомарно проверять доступ и версию.
- Регистрация эталона из фото СДО с обязательным подтверждением через камеру (PAD + сравнение 1:1) до активации; проверка качества, обновление, блокирование, удаление.
- Контроль версии шаблона, версии модели, происхождения, политики сравнения и срока хранения.
- Оркестрация массовой регистрации; подготовка заданий и их обработка собственным worker-процессом из того же сервиса.
- Одноразовое подтверждение личности для внешней операции. Стороннему клиенту не выдаются эмбеддинги, фото или индивидуальный similarity score.
- Порт `BiometricProvider` реализуется тестовым локальным провайдером и будущим согласованным провайдером (ЕБС/аккредитованная организация). При переключении профили разных провайдеров не считаются взаимозаменяемыми.

### 2.4. Biometric Engine

Bounded Context: Biometric Computation. Stateless вычислительное приложение, не источник бизнес-состояния.

- Проверка формата/размеров, декодирование, обнаружение одного лица, выравнивание, оценка качества.
- Модель извлечения признаков, модель PAD (Presentation Attack Detection), сравнение совместимых шаблонов.
- Возвращает технические результаты и версию модели; окончательное решение о разрешении операции принимает Java-сервис по проверенной политике.
- Прогрев модели, ограниченная очередь запросов, лимиты CPU/GPU, readiness с версией модели.
- Без записи кадров в логи, без собственного постоянного хранилища, без универсального публичного inference API.

### 2.5. Attendance Service

Bounded Context: Attendance. Агрегат `AttendanceAttempt`.

- Получение расписания через Integration, отображение результата и истории собственных операций.
- Создание намерения отметить посещение на основе сканирования QR. QR рассматривается как непрозрачный секрет; только разрешённый формат, никаких произвольных URL-запросов.
- Связь между QR, пользователем, локальной сессией, `attempt_id` и транзакцией биометрии.
- Серверный process manager: проверка профиля/согласия, получение одноразового разрешения, обращение к Integration, обработка внешнего результата.
- Отметка считается успешной только после достоверного положительного ответа Pulse. Если результат неизвестен, отображается отдельный статус; повторная отправка вслепую запрещена.
- Модуль не содержит лиц, токенов МИРЭА или ML-моделей.

### 2.6. Владение бизнес-правилами

| Правило | Владелец |
|---|---|
| Кто пользователь, к какому аккаунту привязан | Identity |
| Действительна ли университетская сессия | Integration |
| Можно ли обрабатывать биометрию для данной цели | Biometric Service |
| Как вычислять признаки | Biometric Engine |
| Можно ли инициировать отметку по этому QR | Attendance |
| Что фактически ответил Pulse | Integration; Attendance хранит подтверждённое состояние |

Audit — локальный журнал каждого сервиса и защищённый сбор событий. Отдельный audit-service выделяем при необходимости, а не создаём шестой микросервис только ради таблицы.

## 3. Hexagonal Architecture внутри сервисов

```mermaid
flowchart TB
    REST[REST Controller]
    GRPC[gRPC Server]
    KAFKA[Kafka Consumer]
    subgraph CORE["Hexagonal Core"]
        IN[Input Ports]
        APP[Application / Use Cases]
        DOM[Domain / Aggregates / Policies]
        OUT[Output Ports]
        IN --> APP
        APP --> DOM
        APP --> OUT
    end
    REST & GRPC & KAFKA --> IN
    OUT --> DB[Persistence Adapter]
    OUT --> RPC[gRPC Client Adapter]
    OUT --> EV[Outbox / Kafka Adapter]
    OUT --> PR[Provider / Crypto Adapter]
```

Пример `biometric-service` (package `com.unibio.biometric`):

```text
src/main/java/com/unibio/biometric/
├── domain/
│   ├── model/            # Profile, TemplateVersion, Consent, Grant
│   ├── policy/           # EnrollmentPolicy, VerificationPolicy
│   ├── event/
│   └── exception/
├── application/
│   ├── port/in/          # Enroll, Verify, ConsumeGrant, Revoke
│   ├── port/out/         # ProfileRepository, Provider, KeyService
│   └── usecase/          # Transaction boundaries / orchestration
├── adapter/
│   ├── in/rest/
│   ├── in/grpc/
│   ├── in/kafka/
│   ├── out/persistence/
│   ├── out/engine/
│   ├── out/provider/
│   ├── out/crypto/
│   └── out/messaging/
└── bootstrap/            # Spring configuration / dependency wiring
```

Пример Python:

```text
biometric-engine/
├── src/unibio_engine/
│   ├── domain/            # Pure quality and result types
│   ├── application/       # Pipeline use cases
│   ├── ports/             # Detector, Embedder, PadModel, Matcher
│   ├── adapters/
│   │   ├── grpc/
│   │   ├── onnx/
│   │   └── image/
│   └── bootstrap/
├── models/                # Manifest and checksums; weights via approved registry
├── tests/
├── pyproject.toml
└── Dockerfile
```

Java-пример портов (эскиз, типы определяются в домене):

```java
public interface VerifyIdentityUseCase {
    VerificationResult verify(VerifyIdentityCommand command);
}

public interface BiometricProvider {
    ProviderVerificationResult verify(ProviderVerificationRequest request);
}

public interface VerificationGrantRepository {
    Optional<VerificationGrant> findForUpdate(GrantId id);
    void save(VerificationGrant grant);
}
```

Domain не импортирует Spring MVC, JPA, gRPC, Kafka, OpenCV, SDK провайдеров. Application координирует use cases и транзакции через порты; транспортные DTO, JPA entities и protobuf не являются доменными объектами. Валидация формата — в адаптере, бизнес-инварианты — в домене. Конфигурация зависимостей — в bootstrap. Используем SOLID, явные ошибки, композицию вместо наследования, неизменяемые value objects, тесты без контейнеров для домена. Не создаём общий `common-domain` или универсальный CRUD-репозиторий для всех сервисов.

## 4. Взаимодействие микросервисов

### 4.1. Выбор транспорта

| Отправитель → получатель | Протокол | Операция |
|---|---|---|
| Frontend → Identity | REST / HTTPS | Login + password, MFA confirmation, session, logout |
| Frontend → Biometric | REST / HTTPS | Consent, enrollment, verify, status, revoke |
| Frontend → Attendance | REST / HTTPS | Расписание, QR attempt, status |
| External Client → Biometric | REST / HTTPS | Создание ограниченной verification transaction |
| Identity → Integration | gRPC | Авторизация, подтверждённый профиль |
| Attendance → Biometric | gRPC | Создать challenge, потребить одноразовый grant |
| Attendance → Integration | gRPC | Расписание, согласованная отметка, сверка статуса |
| Biometric → Integration | gRPC | Разрешённый источник фото для регистрации |
| Biometric → Engine | gRPC / mTLS | Quality, Extract, PAD, Compare |
| Integration → Pulse / SSO | HTTPS / протокол провайдера | Внешняя интеграция |
| Biometric worker ↔ Kafka | Kafka | Задачи массовой регистрации и lifecycle events |
| Java services → Kafka | Kafka | Безопасные события и аудит через Outbox |
| Frontend → Biometric | REST polling; SSE опционально | Прогресс массового импорта / регистрации |

REST — для клиента и внешних сервисов. gRPC — типизированный внутренний синхронный RPC. Kafka — для асинхронных задач, событий и фоновой обработки. Redis — не источник истины для consent, grant или посещения. Критический путь подтверждения не зависит от eventual consistency Kafka.

### 4.2. gRPC и Protobuf

Внутри используем unary RPC. Серии кадров ограниченного размера передаём по gRPC только при необходимости; полноценный видеостриминг на старте не нужен. Таймауты и максимальный размер устанавливаются на обеих сторонах; лимит выводится из выбранного формата захвата, например 5 МБ на пакет кадров как начальное тестовое ограничение.

```protobuf
syntax = "proto3";
package unibio.engine.v1;

service BiometricEngine {
  rpc Extract(ExtractRequest) returns (ExtractResponse);
  rpc EvaluatePresentation(PresentationRequest) returns (PresentationResponse);
  rpc Compare(CompareRequest) returns (CompareResponse);
}
message ExtractRequest {
  bytes image = 1;
  string model_version = 2;
}
message ExtractResponse {
  repeated float embedding = 1;
  string model_version = 2;
  float quality_score = 3;
  bool quality_passed = 4;
}
message PresentationRequest {
  repeated bytes frames = 1;
  string challenge_context = 2;
}
message PresentationResponse {
  enum Decision { UNSPECIFIED = 0; PASS = 1; FAIL = 2; INCONCLUSIVE = 3; }
  Decision decision = 1;
  string pad_model_version = 2;
}
message CompareRequest {
  repeated float reference = 1;
  repeated float probe = 2;
  string model_version = 3;
}
message CompareResponse { float similarity = 1; }
```

Это эскиз контракта, а не production PAD-протокол. Реальный challenge требует связывания свежего захвата с сессией и доверенным механизмом получения изображения; произвольные байты от браузера не доказывают подлинность камеры. Не передаём embeddings за пределы защищённого Biometric Plane.

Дополнительные контракты:

```protobuf
syntax = "proto3";
package unibio.verification.v1;

service VerificationService {
  rpc CreateChallenge(CreateChallengeRequest) returns (ChallengeResponse);
  rpc ConsumeGrant(ConsumeGrantRequest) returns (ConsumeGrantResponse);
}
message CreateChallengeRequest {
  string subject_id = 1;
  string operation_id = 2;
  bytes operation_digest = 3;
  string purpose = 4;
}
message ChallengeResponse {
  string challenge_id = 1;
  int64 expires_at_unix = 2;
}
message ConsumeGrantRequest {
  string grant_id = 1;
  string operation_id = 2;
  bytes operation_digest = 3;
}
message ConsumeGrantResponse {
  string dispatch_assertion = 1;
  int64 expires_at_unix = 2;
}
```

Subject, сессия, audience и полномочия берутся из проверенного контекста вызова, а не доверяются произвольным полям запроса. Для реального API дополняем кодами ошибок, timestamp, обязательной валидацией и auth metadata. Формируем SDK через Buf/protoc; REST DTO не копируют proto один в один.

### 4.3. Apache Kafka

```mermaid
flowchart LR
    B[Biometric Service] --> O[(Outbox)] --> K[(Kafka)]
    K --> W[Biometric Import Worker]
    W --> B
    ID[Identity] --> K
    AT[Attendance] --> K
    MI[Integration] --> K
    K --> AU[Restricted Audit Consumer]
```

| Topic | Назначение | Ключ |
|---|---|---|
| `biometric.enrollment.commands.v1` | Задание импорта с непрозрачным job ID | subject_id / job partition key |
| `biometric.lifecycle.events.v1` | Registered, Activated, Revoked, Deleted | profile_id |
| `consent.events.v1` | Изменение состояния согласия (минимум полей) | profile_id |
| `identity.events.v1` | Изменение привязки/сессии | user_id |
| `attendance.events.v1` | Подтверждение или неопределённый результат | attempt_id |
| `audit.events.v1` | Минимальные события безопасности | event_id / aggregate_id |
| `*.dlq.v1` | Ошибки обработки без секретов и кадров | original event key |

Event Envelope:

```json
{
  "event_id": "4e66c2ab-4b6c-4000-8000-000000000001",
  "event_type": "EnrollmentRequested",
  "schema_version": 1,
  "source": "biometric-service",
  "occurred_at": "2026-12-16T08:00:00Z",
  "correlation_id": "batch-001",
  "causation_id": "command-001",
  "aggregate_id": "opaque-profile-id",
  "aggregate_version": 3,
  "payload": { "job_id": "opaque-job-id" }
}
```

Kafka не содержит фотографий, векторов, OTP, паролей, QR, bearer tokens, ссылок с правами доступа, внутренних scores или лишних атрибутов студента. Даже псевдонимные идентификаторы обрабатываются как персональные при возможности привязки. ACL по топикам, шифрование транспорта, ограниченный retention; DLQ тоже защищён и очищается.

Надёжность: Transactional Outbox, Inbox/idempotent consumer, at-least-once, deduplication по `event_id`, версия агрегата, ограниченный retry с jitter, DLQ без чувствительных payload, correlation/trace ID. Commit offset только после устойчивого изменения состояния. Порядок внутри партиции, не между топиками. Kafka не гарантирует exactly-once для внешнего Pulse.

### 4.4. Синхронный критический путь

Нельзя принимать решение о доступе на основе последнего события `BiometricsVerified` в Kafka. Проверяем актуальную транзакцию и одноразовый grant у Biometric Service синхронно. Модель недоступна, согласие отозвано, challenge истёк, состояние неясно — автоматическую отметку не отправляем. Студент сохраняет доступ к официальному альтернативному способу отметки.

### 4.5. Передача изображений

В MVP фото/кадры идут HTTPS → Biometric Service → Python Engine по gRPC mTLS; буферы ограничены, промежуточные файлы по возможности отсутствуют. Не помещаем изображение в Kafka, Redis или обычные логи. Не делаем долговременное S3-хранилище исходных фото.

Для разрешённого batch при необходимости выделяется private staging с коротким TTL, отдельным ключом и доступом только обработчика. В брокер передаётся только ID задания, worker получает разрешение и объект у владельца. Удаление подтверждается, сбой очистки вызывает тревогу. На старте staging необязателен: разрешённое фото можно извлекать по одному непосредственно из источника.

## 5. Независимые базы данных

```mermaid
flowchart TB
    PG[PostgreSQL · MVP]
    PG --- ID[(identity_db)]
    PG --- MI[(integration_db)]
    PG --- B[(biometric_db)]
    PG --- A[(attendance_db)]
    ID --> I[identity role]
    MI --> M[integration role]
    B --> V[biometric role]
    A --> T[attendance role]
```

Каждая БД имеет собственные миграции Flyway и пользователя с минимальными правами. Нет SQL JOIN между сервисами, общих таблиц, внешних ключей между БД или доступа Python к PostgreSQL. Связи через UUID и проверенные контракты. PostgreSQL — источник состояния; Kafka — транспорт; Redis — временные данные.

| База / таблица | Ключевые поля |
|---|---|
| identity.users | id, status, created_at |
| identity.external_account_links | user_id, issuer, external_subject, linked_at; unique(issuer, external_subject) |
| identity.sessions | session_hash, user_id, expires_at, revoked_at |
| identity.clients | client_id, allowed_purposes, status |
| integration.external_sessions | user_id, encrypted_token_bundle, key_ref, expires_at, version |
| integration.upstream_operations | attempt_id unique, state, external_receipt, last_error_code, updated_at |
| biometric.profiles | profile_id, subject_id unique, state, active_version_id, row_version |
| biometric.template_versions | id, profile_id, model_version, dimension, ciphertext, wrapped_dek, nonce, key_version, source, quality_class, created_at, expires_at, state |
| biometric.consents | id, subject_id, purpose, policy_version, evidence_ref, granted_at, revoked_at, expires_at |
| biometric.enrollment_jobs | id, profile_id, batch_id, source_ref, idempotency_key unique, state, lease_until, attempts, error_code |
| biometric.verification_transactions | id, subject_id, client_id, purpose, operation_id, operation_digest, session_binding, challenge_hash, state, expires_at |
| biometric.verification_grants | id, transaction_id unique, profile_version_id, state, expires_at, consumed_at, consuming_operation_id |
| attendance.attempts | id, user_id, qr_digest, encrypted_qr_payload (short TTL), state, upstream_receipt, idempotency_key, deadline, version |
| Each service: outbox, inbox, audit | event_id, aggregate_id, version, timestamps, minimal payload |

В таблицах biometric нет ФИО, группы, логина или токенов МИРЭА. Внешний subject хранится у Identity; internal UUID — псевдоним, не анонимизация. Сырые QR сохраняются только до завершения короткоживущей операции, затем очищаются; digest используется для связывания/дедупликации, не как доказательство присутствия. Для дедупликации низкоэнтропийных токенов предпочтителен HMAC с отдельным ключом.

### 5.1. Согласованность и идемпотентность

Локальная транзакция: состояние агрегата + outbox. Для смены шаблона блокируем профиль/версию, проверяем согласие, активируем новый шаблон и отзы́ваем старый атомарно. Удаление криптоматериала и внешних копий выполняется контролируемой сагой с подтверждением. Не применяем 2PC между PostgreSQL и университетом.

Grant потребляется атомарно с проверкой срока, актуальной версии профиля, consent, client/audience, subject/session, operation ID и digest. Повтор с тем же operation ID возвращает прежний результат потребления только доверенному caller, не создавая новый grant. Dispatch assertion короткоживущий и предназначен только Integration; отдельный `upstream_operations` предотвращает повторный внешний эффект. При отзыве после потребления отменяем ещё не отправленные операции по возможности; уже отправленный запрос нельзя гарантированно отозвать. Короткий срок и минимальный интервал между проверкой и отправкой уменьшают race window.

## 6. Biometric Engine и хранение шаблонов

### 6.1. Вычислительный pipeline

```mermaid
flowchart LR
    P[Authorized test image / live capture] --> Q[Decode / Quality]
    Q --> D[Face detection]
    D --> A[Alignment / normalization]
    A --> E[Embedding model]
    E --> N[L2 normalization]
    N --> V[Versioned vector]
    P --> L[PAD / presentation evaluation]
    V --> M[1:1 comparison]
    L --> B[Biometric Service policy]
    M --> B
```

Модели-кандидаты: ArcFace-compatible embeddings (например 512 float32), detector и отдельная PAD-модель. ONNX Runtime + OpenCV + NumPy. Проверяем лицензию кода, весов и датасетов отдельно; доступность репозитория не означает разрешение на использование модели в университете. Конкретный checkpoint, размерность и порог фиксируются после экспериментов.

Вектор нормализуется, хранится с версией модели. Cosine similarity = (a · b) / (||a|| × ||b||). Для L2-нормированных векторов достаточно скалярного произведения. Разные версии модели не сравниваем без доказанной совместимости. Порог не задаём произвольным числом из интернета: оцениваем FMR/FNMR на независимом тестовом наборе, PAD — APCER/BPCER. Проверки качества включают число лиц, резкость, размер лица, позу, освещение; отсутствие одного пригодного лица ведёт к повторному захвату.

Liveness/PAD снижает риск фотографии и видео, но не является гарантией от replay, deepfake, virtual camera и инъекции кадров. В MVP честно обозначаем ограничения веб-камеры; промышленный вариант требует доверенного канала захвата и независимых испытаний. Биометрия дополняет вход в аккаунт, не заменяет его.

### 6.2. Объём хранения

| Данные | Расчёт для 30 000 | Объём |
|---|---|---|
| Один шаблон float32 × 512 | 30 000 × 512 × 4 | 61,44 MB (58,59 MiB) |
| Три шаблона | 30 000 × 3 × 2048 | 184,32 MB |
| Пять шаблонов | 30 000 × 5 × 2048 | 307,20 MB |
| Фото по 500 KB (условно) | 30 000 × 500 000 | 15 GB |

Это объём полезных данных без шифрования, индексов, WAL, версий, резервных копий. Для 1:1 достаточно B-tree index по `subject_id` и одного запроса к актуальному шаблону. **pgvector не нужен в MVP.** Открытый vector index конфликтует с задачей прикладного шифрования; поиск 1:N в настоящей базе не входит в проект. Не храним plaintext векторы в отдельной поисковой БД.

### 6.3. Шифрование

Локальный тестовый provider: `bytea` с envelope encryption — случайный DEK, AEAD (например AES-256-GCM), уникальный nonce на ключ, AAD с profile_id/template_id/model_version, wrapped DEK через KMS. Ключи отдельно от БД, access policy и ротация. Расшифрование только в Biometric Service на время операции, защищённая передача в Engine. Не логируем plaintext, отключаем ненужные дампы памяти и файлов. AES — пример инженерной схемы MVP, не заявление о соответствии требованиям российских СКЗИ; для промышленного контура выбираются применимые средства после моделирования угроз.

Хеширование SHA-256 не подходит для сравнения биометрии: близкие векторы не дают близких хешей. Эмбеддинг не является необратимым/анонимным представлением по умолчанию. При удалении учитываем ключи, активные копии, резервные копии и журналы; crypto-erasure допустимо только при доказанном отсутствии восстанавливаемых ключей и правовой допустимости метода.

### 6.4. Версионирование модели

Model manifest: `model_id`, `version`, `sha256`, `dimension`, preprocessing spec, license, PAD version, calibration/policy version. Новая версия проходит тесты до выкладки. Без исходных изображений пересчитать старые эмбеддинги обычно невозможно: потребуется разрешённая повторная регистрация или поддержка старой версии на переходный период. Запрещено тихо снижать порог ради увеличения процента успешных проверок.

### 6.5. Массовое формирование шаблонов

```mermaid
sequenceDiagram
    participant A as Authorized Batch Admin
    participant B as Biometric Service
    participant K as Kafka
    participant W as Batch Worker
    participant I as MIREA Integration
    participant E as Biometric Engine
    A->>B: Start authorized batch / synthetic dataset
    B->>B: Validate scope, create jobs + outbox
    B->>K: EnrollmentRequested (job ID only)
    K-->>W: Job
    W->>B: Claim lease / check current consent
    W->>I: Fetch permitted test/profile image if authorized
    I-->>W: Image or unavailable
    W->>E: Extract / quality
    E-->>W: Embedding + model metadata
    W->>B: Recheck consent/version, encrypt and persist
    B->>B: Commit result / outbox / cleanup
    W->>K: Commit offset after durable result
```

Worker — отдельный процесс/контейнер того же `biometric-service`, не новый bounded context. Для синтетической нагрузочной выборки источник — отдельный TestImageSource, без обращения к MIREA. Для разрешённого источника обрабатываем только согласованный список и конкретные цели; проверяем основание при постановке, получении фото и записи. При отзыве во время выполнения результат отбрасываем. Не скачиваем всю базу из ЛК и не собираем фото через чужие аккаунты.

Job states: `QUEUED → RUNNING → COMPLETED | NEEDS_REENROLLMENT | RETRY_WAIT | FAILED | CANCELLED`. Lease + fencing version, bounded concurrency, pagination, rate limits, idempotency key (subject + source version + model + enrollment policy), resume after restart. При плохом качестве — ручная/повторная регистрация, не бесконечный retry. Импортированные эталоны не автоматически активируются: `PENDING_CONFIRMATION` до надёжного подтверждения принадлежности и выполнения требований. Админ видит агрегаты, а не лица.

| Производительность одного обработчика | Число обработчиков | Теоретическое время для 30 000 |
|---:|---:|---:|
| 2 фото/с | 1 | 4 ч 10 мин |
| 10 фото/с | 1 | 50 мин |
| 10 фото/с | 4 | 12 мин 30 с |
| 50 фото/с | 1 | 10 мин |

Формула T = N / (workers × rate). Это сценарии, не измерения. Реальный предел определяется пропускной способностью разрешённого источника, CPU/GPU, декодированием, записью, квотами и параллельной интерактивной нагрузкой. Batch имеет низкий приоритет; выделяем отдельный Engine pool или ограничиваем concurrency, чтобы не сорвать проверку на занятии.

## 7. Основные пользовательские пайплайны

### 7.1. Вход через аккаунт РТУ МИРЭА

```mermaid
sequenceDiagram
    participant F as Frontend
    participant ID as Identity Service
    participant I as Integration Service
    participant S as University SSO
    F->>F: Review documents and give account data consent if required
    F->>ID: Submit university login + password + consent reference over HTTPS
    ID->>I: Start login with browser-bound attempt
    I->>S: Login through university SSO protocol
    S-->>I: MFA challenge
    I-->>ID: CHALLENGE_REQUIRED + opaque challenge reference
    ID-->>F: Show confirmation code form
    F->>ID: Submit confirmation code + challenge reference
    ID->>I: Complete MFA for bound login attempt
    I->>S: Submit confirmation code
    S-->>I: Authenticated session
    I->>S: Token exchange / Pulse session bootstrap / profile
    S-->>I: Verified identity + authorized Pulse session
    I->>I: Encrypt external session, bind to account
    I-->>ID: Verified external subject + link reference
    ID->>ID: Upsert local user, bind external session to internal UUID
    ID->>ID: Rotate local session
    ID-->>F: Secure local session cookie
```

Пользователь входит через форму на фронтенде UniBio: вводит университетский логин и пароль, затем подтверждающий код двухфакторной аутентификации. При отсутствии запроса MFA со стороны университета вход завершается без шага ввода кода. Переход на университетскую страницу для ввода учётных данных не требуется. Frontend передаёт данные по HTTPS в Identity, который проверяет привязку попытки к браузеру и передаёт их по защищённому внутреннему gRPC в Integration. Только Integration выполняет запросы к университетскому SSO и Pulse; Identity не реализует внешний протокол.

Integration реализует серверный поток по образцу `muskhnv/pymirea` и `go-mirea/auth`: login, MFA challenge, подтверждение OTP, обмен кода на токены с PKCE там, где он используется upstream, и получение cookies сессии Pulse. `go-mirea/session` служит ориентиром для использования готовой сессии при отметке посещаемости. Университетские redirects и callbacks, необходимые протоколу, обрабатываются внутри Integration с проверкой допустимых адресов и параметров корреляции. Поддерживаем состояния `CHALLENGE_REQUIRED` / `REQUIRED_ACTION` / `AUTHENTICATED` / `FAILED`; неподдерживаемое required action возвращает явную ошибку, а не успешный вход.

Пароль и OTP обрабатываются только на время соответствующего запроса: не сохраняются в БД, Redis, Kafka, логах, трассировках или браузерных хранилищах; поля формы очищаются после отправки. Данные продолжения MFA (cookies, hidden fields, PKCE verifier) остаются в Integration в короткоживущем защищённом серверном состоянии. Браузер получает только непрозрачную ссылку на challenge, связанную с попыткой входа и браузерной сессией; действуют TTL, ограничение числа попыток и защита от повторного использования после успешного подтверждения. Login и MFA endpoints защищены от CSRF и перебора, тела запросов исключены из журналирования на proxy и в сервисах. После подтверждённого входа внешняя сессия шифруется в Integration и связывается с внутренним UUID через проверенный `(issuer, external_subject)`; браузер получает только локальную cookie UniBio.

### 7.2. Первичная регистрация из фото СДО и подтверждение через камеру

```mermaid
sequenceDiagram
    participant F as Frontend
    participant B as Biometric Service
    participant I as Integration Service
    participant E as Biometric Engine
    F->>B: Complete separate biometric consent document
    B->>B: Verify and record legally valid consent
    F->>B: Start enrollment
    B->>B: Verify identity, purpose, legal mode
    B->>I: Get SDO photo for verified current subject
    I-->>B: Authorized SDO photo / unavailable
    B->>E: Extract reference embedding and validate quality
    E-->>B: Template candidate / unsuitable
    B->>B: Encrypt SDO template candidate, mark PENDING_CONFIRMATION
    B-->>F: Camera confirmation challenge + expiry
    F->>F: Enable camera and capture fresh frames
    F->>B: Fresh capture bound to enrollment challenge
    B->>E: PAD + extract probe + compare 1:1 with SDO reference
    E-->>B: Presentation, quality and similarity results
    alt PAD passed, face matched, challenge and consent valid
        B->>B: Consume challenge and activate SDO template atomically
        B-->>F: Profile status ACTIVE
    else Mismatch, failed PAD, unsuitable capture or expired challenge
        B->>B: Keep profile inactive, apply retry limits
        B-->>F: Confirmation failed / new challenge required
    end
```

При первой регистрации Integration получает фото текущего пользователя из СДО (университетского личного кабинета) с проверкой происхождения и привязки к подтверждённому `(issuer, external_subject)`. Biometric Engine формирует из этого фото эталонный вектор. Biometric Service сохраняет его зашифрованным со статусом `PENDING_CONFIRMATION`; такой профиль ещё нельзя использовать для отметки посещаемости.

Затем пользователь включает камеру на фронтенде UniBio и подтверждает принадлежность эталона свежим захватом. Сервер выполняет проверку качества, живого присутствия (PAD) и сравнение 1:1 с вектором из фото СДО. Профиль переходит в `ACTIVE` только при успешном результате всех проверок, действующем согласии и одноразовом challenge, связанном с пользователем, сессией и регистрацией. Проверка и потребление challenge выполняются сервером; клиентский флаг успешности не принимается. Сохраняем эталон из СДО; кадр камеры используется для подтверждения и не заменяет его.

При несовпадении лиц, провале PAD или истечении challenge профиль остаётся неактивным; повторные попытки ограничиваются. При отсутствии фото СДО или его непригодном качестве регистрация не завершается: требуется пригодное фото из подтверждённого источника либо отдельная процедура подтверждения личности. Произвольная загрузка фото или кадр камеры не позволяют обойти сравнение с фото СДО. Неподтверждённый кандидат имеет ограниченный срок хранения и удаляется после истечения срока или отмены регистрации; исходные фото и кадры не сохраняются долговременно.

При отсутствии разрешения на использование фото не скачиваем его. Для локального прототипа используем синтетический источник. Для согласованного провайдера следуем его процедуре регистрации, не пытаемся импортировать произвольные локальные embeddings в ЕБС.

### 7.3. Перезапись биометрии

```mermaid
stateDiagram-v2
    [*] --> NOT_REGISTERED
    NOT_REGISTERED --> PENDING_CONFIRMATION: enrollment candidate
    PENDING_CONFIRMATION --> ACTIVE: live camera matches SDO reference + PAD + consent
    PENDING_CONFIRMATION --> NEEDS_REENROLLMENT: quality failure
    NEEDS_REENROLLMENT --> PENDING_CONFIRMATION: new approved capture
    ACTIVE --> ACTIVE: atomic replacement of verified version
    ACTIVE --> BLOCKED: revoke or security incident
    PENDING_CONFIRMATION --> BLOCKED: revoke
    NEEDS_REENROLLMENT --> BLOCKED: revoke
    BLOCKED --> DELETION_PENDING: cleanup started
    DELETION_PENDING --> DELETED: verified cleanup
    DELETED --> PENDING_CONFIRMATION: new lawful enrollment
```

Повторный вход или OTP сам по себе не доказывает личность лица перед камерой. При обновлении — step-up вход, проверка принадлежности по действующему эталону при достаточном качестве или независимая процедура подтверждения личности (например согласованный оператор/провайдер). Если старый эталон непригоден, нельзя заменять его на любое лицо после логина. До подтверждения кандидат не становится активным. Отзыв согласия блокирует новые проверки сразу в источнике истины. При смене версии не сохраняем старый эталон без обоснованного срока и цели; удаляем по политике и инвалидируем выданные непотреблённые grants.

### 7.4. Реальная отметка по QR + биометрия

Это основной интеграционный use case. QR сканируется камерой в браузере (PWA). Биометрия — обязательный серверный этап для нашего сценария, а не клиентский флаг. В приложении университета существующий независимый маршрут остаётся неизменным.

```mermaid
sequenceDiagram
    participant F as Frontend
    participant A as Attendance Service
    participant B as Biometric Service
    participant E as Biometric Engine / Approved Provider
    participant I as MIREA Integration
    participant P as Pulse
    F->>A: POST attempts with scanned QR + idempotency key
    A->>A: Validate local user and permitted QR format
    A->>B: Create verification challenge for attempt + digest
    B->>B: Check active consent and profile
    B-->>A: challenge_id + expiration
    A-->>F: attempt_id + challenge_id + deadline
    F->>B: Fresh capture / provider interaction
    B->>E: PAD + 1:1 verification under provider contract
    E-->>B: Technical / provider result
    alt Verified and still authorized
        B->>B: Issue short-lived single-operation grant
        B-->>F: Verification complete + opaque grant reference
        F->>A: Confirm attempt with grant reference
        A->>B: ConsumeGrant atomically
        B-->>A: Dispatch assertion bound to operation
        A->>I: Dispatch attendance for this user and QR
        I->>I: Verify assertion, deduplicate, check external session
        I->>P: Authorized university attendance request
        alt Confirmed by Pulse
            P-->>I: Confirmed result / receipt
            I-->>A: CONFIRMED
            A-->>F: Attendance confirmed by university
        else Explicit rejection
            P-->>I: Rejected / expired
            I-->>A: REJECTED
            A-->>F: Show upstream reason
        else Timeout / uncertain write
            I-->>A: UNKNOWN
            A-->>F: Status uncertain, reconcile if supported
        end
    else Failed, expired or revoked
        B-->>F: Rejected / retry capture as allowed
        Note over A,P: No attendance request is sent
    end
```

QR не передаётся Python и не сканируется произвольно из внешних URL сервером. `operation_digest` вычисляется по каноническому представлению текущего QR, пользователя и attempt ID (с защитой HMAC, если необходимо). Срок challenge ограничен локальной политикой и известным сроком QR; реальный срок QR определяет Pulse, локальный таймер его не продлевает. Перед отправкой Integration повторно проверяет срок, сессию и авторизованный контекст. Никаких фоновых отметок, массовых отметок за других студентов, подмены QR или подмены результата проверки.

**Критический UX-риск:** если QR обновляется быстрее, чем пользователь проходит PAD, операция может истечь. Перед сканированием прогреваем модель и камеру, проверяем доступность профиля и сессии. Измеряем допустимое окно на согласованном стенде. Если QR истёк, пользователь заново сканирует действующий код и проходит привязанную к нему проверку; не переносим grant на другой QR. При необходимости меняем порядок UI только после согласования протокола (например подготовка захвата до скана без заранее выданного разрешения на произвольную будущую отметку).

Верификация лица не доказывает физического присутствия в аудитории: QR можно передать удалённо. UniBio добавляет проверку личности владельца аккаунта, не заявляет об устранении всех видов мошенничества с посещаемостью. Официальные правила университета и альтернативная отметка остаются в силе.

### 7.5. State machine отметки

```mermaid
stateDiagram-v2
    [*] --> WAITING_BIOMETRIC
    WAITING_BIOMETRIC --> AUTHORIZED: grant consumed
    WAITING_BIOMETRIC --> REJECTED: biometric denied
    WAITING_BIOMETRIC --> EXPIRED: deadline
    AUTHORIZED --> DISPATCHING: durable dispatch intent
    AUTHORIZED --> EXPIRED: deadline before dispatch
    AUTHORIZED --> CANCELLED: revoked before dispatch
    DISPATCHING --> CONFIRMED: positive university receipt
    DISPATCHING --> REJECTED: definitive refusal
    DISPATCHING --> UNKNOWN: timeout or crash after possible write
    UNKNOWN --> CONFIRMED: verified upstream reconciliation
    UNKNOWN --> REJECTED: verified absence / definitive result
```

`Idempotency-Key` scoped by local subject + endpoint; repeat same key and payload returns the same attempt, changed payload yields conflict. Grant bound to one attempt. `Integration.upstream_operations` has unique `attempt_id`; transition to dispatch recorded before network call. If worker crashes after possible send, status UNKNOWN, never auto-repeat external mutation absent upstream idempotency or reliable reconciliation. If upstream explicitly guarantees idempotency, use same upstream key according to its contract. A new attempt cannot be used to circumvent an unresolved previous operation for the same known lesson/session. If official API does not expose a status check, show instructions to verify in Pulse; do not claim success or retry based on guess.

### 7.6. Подключение других сервисов

```mermaid
sequenceDiagram
    participant X as Registered External Service
    participant B as Biometric Service
    participant F as User Browser
    X->>B: Create transaction (scoped client, purpose, operation binding)
    B-->>X: Transaction ID + approved verification URL
    X->>F: Redirect user
    F->>B: Authenticate and verify within UniBio
    B-->>F: Completion status
    X->>B: Retrieve/consume transaction result with service identity
    B-->>X: Minimal purpose-bound signed assertion
```

External clients cannot query a face by arbitrary subject or receive template/photo. Transaction requires user participation, allowed purpose, bound operation and approved callback/redirect if used. Signed assertion uses standard JWS/JWT or opaque introspection, `iss`, `aud`, `sub` (prefer per-client pseudonym), `jti`, `iat`, `exp`, purpose, operation binding; no similarity score. An assertion is not a reusable access token; consumption and relying party dedup are required. Enrollment and consent management only via the authenticated user's own UI/approved administrative workflow. For an external relying party, separate legal assessment and a data-sharing contract are required.

## 8. Интеграция с РТУ МИРЭА

### 8.1. Что известно и что предстоит проверить

- Университет публично описывает QR-отметку в Pulse и обязательную двухфакторную аутентификацию с февраля 2026 г. (официальный канал, ссылки в конце).
- Сторонние open-source проекты `pymirea` и `go-mirea` содержат клиентские интерфейсы авторизации и отметки посещаемости. Они являются инженерными ориентирами, не официальной документацией и не гарантией текущей доступности/разрешения.
- В документации сообщества указаны изменения SSO и gRPC в апреле 2026 г.; значит внешние контракты нестабильны. Нельзя жёстко привязывать домен к URI, методу или схеме, увиденным в стороннем коде.
- PairX по предоставленному скриншоту демонстрирует возможный пользовательский сценарий. Скриншот не доказывает, как реализован вход, какой API используется и на каких условиях.
- `pulse.mirea.ru` и `/services` недоступны для автоматизированного просмотра в рамках исследования. Авторизованные запросы не выполнялись; конкретные адреса upstream endpoints, credentials, срок QR, формат receipt и доступность фото не подтверждены.

### 8.2. Anti-Corruption Layer

```java
// Application output port: our semantics, not Pulse DTOs.
public interface UniversityAttendancePort {
    AttendanceDispatchResult submit(AuthorizedAttendanceCommand command);
    AttendanceReconciliationResult reconcile(AttendanceOperationId id);
}

public interface UniversityIdentityPort {
    LoginResult startLogin(LoginCredentials credentials, LoginContext context);
    LoginResult completeMfa(MfaConfirmation confirmation, LoginContext context);
    UniversityProfile getProfile(ExternalSessionReference session);
}

public interface UniversitySchedulePort {
    UniversitySchedule getSchedule(ExternalSessionReference session,
                                   DateRange dates);
}
```

Adapter implementations: `MockUniversityAdapter` (default), `ApprovedPulseAdapter` (only enabled in approved environment), future `OtherUniversityAdapter`. Internal proto/OpenAPI versioned independently. Production flag set by trusted deployment configuration, never frontend query. Mock credentials/results cannot cross into real Pulse adapter; environment keys and databases separated.

If a permitted official SDK is available, use it. If official protocol is gRPC-web or HTTP, implement the client for that protocol, not assume a generic gRPC client works. If only a licensed, supported Python client is available and the university approves its use, it can be isolated behind a private adapter process in the Integration boundary; do not merge it with Biometric Engine, which must never see university secrets. Start with Java integration and no extra deployable until compatibility is established.

### 8.3. Integration spike / acceptance gate

| № | Что проверить с ИТ-службой/на стенде | Критерий готовности |
|---|---|---|
| 1 | Правила подключения стороннего приложения | Разрешение, зарегистрированный клиент/поддерживаемая схема |
| 2 | Login + MFA + required actions | Вход тестовым аккаунтом через разрешённый поток |
| 3 | Stable subject | Получение подтверждённого неизменяемого идентификатора |
| 4 | Session expiry and logout | Предсказуемое обновление/повторный вход, отзыв |
| 5 | Schedule and profile | Разрешённые методы, формат, scopes, фото при допустимом основании |
| 6 | QR format and lifetime | Реальные допустимые тестовые QR и сроки без подделки |
| 7 | Attendance mutation | Только собственный аккаунт и согласованное тестовое занятие |
| 8 | Response and status query | Чёткое различие подтверждения, отказа, неопределённости |
| 9 | Duplicate semantics / quotas | Безопасная повторная обработка, ограничения нагрузки |
| 10 | Security/legal review | Доступ к данным, договорные условия, правовой режим биометрии |

Не запускаем нагрузочное тестирование против Pulse, не собираем массово персональные данные через пользовательские сессии. Все тесты на 30 000 записей выполняются локально на синтетических источниках.

## 9. Публичный API и Frontend

### 9.1. REST endpoints (предлагаемые, не API МИРЭА)

Все endpoints имеют префикс `/api/v1`; ошибки `application/problem+json` (RFC 9457), корреляция без секретов, auth/session из защищённого контекста. Примеры — контракты проектируемой платформы.

| Method | Endpoint | Назначение |
|---|---|---|
| POST | `/auth/mirea/login` | Логин и пароль в теле запроса; результат `CHALLENGE_REQUIRED` со ссылкой на challenge либо `AUTHENTICATED` с локальной cookie |
| POST | `/auth/mirea/mfa` | Ссылка на challenge и подтверждающий код в теле запроса; завершение входа и выдача локальной cookie |
| GET | `/auth/session` | Текущая сессия |
| POST | `/auth/logout` | Завершение сессии |
| GET | `/me` | Минимальный профиль текущего пользователя |
| GET | `/biometrics/me` | Статус профиля, версия, consent state |
| POST | `/biometrics/consents` | Оформление согласия через допустимый процесс |
| POST | `/biometrics/enrollments` | Запуск первичной регистрации |
| POST | `/biometrics/enrollments/{id}/capture` | Свежий ограниченный захват для регистрации |
| GET | `/biometrics/enrollments/{id}` | Статус регистрации |
| POST | `/biometrics/renewals` | Запуск безопасной перерегистрации |
| POST | `/biometrics/consents/{id}/revoke` | Отзыв и блокирование по цели |
| DELETE | `/biometrics/me` | Инициация удаления профиля, HTTP 202 |
| POST | `/biometrics/verifications` | Создание транзакции разрешённым клиентом |
| POST | `/biometrics/verifications/{id}/capture` | Захват для активной транзакции |
| GET | `/biometrics/verifications/{id}` | Статус/opaque grant reference для разрешённого caller |
| POST | `/biometrics/verifications/{id}/consume` | Однократное подтверждение для внешнего клиента |
| GET | `/schedule?from=...&to=...` | Расписание через Integration |
| POST | `/attendance/attempts` | Создание QR-попытки, HTTP 201 |
| POST | `/attendance/attempts/{id}/confirm` | Подтверждение после биометрии, HTTP 200/202 |
| GET | `/attendance/attempts/{id}` | Состояние операции и источник результата |
| GET | `/attendance/history` | История собственных операций |
| POST | `/admin/enrollment-batches` | Только согласованный batch/test mode |
| GET | `/admin/enrollment-batches/{id}` | Агрегированный прогресс |

Ни один публичный endpoint не возвращает университетские токены, embeddings, сырой QR из истории, лицевые фотографии или секреты. UUID не заменяет authorization: проверяем владельца каждого ресурса и разрешённые цели. Форма согласия должна соответствовать юридическому способу оформления, а не просто POST с `accepted: true`.

Создание попытки (данные в примере условные):

```http
POST /api/v1/attendance/attempts
Idempotency-Key: 60c8fdb1-9e45-4fd9-b65d-b48a551aa001
Content-Type: application/json

{"qr_payload":"opaque-test-qr"}
```

```json
{
  "attempt_id": "5f123f84-20c4-4ca2-9f62-99f9f5750001",
  "status": "WAITING_BIOMETRIC",
  "verification_id": "5f123f84-20c4-4ca2-9f62-99f9f5750002",
  "expires_at": "2026-12-16T08:00:30Z"
}
```

Затем `POST /attendance/attempts/{id}/confirm` с `grant_ref`. Клиентский `verified: true` не принимается. Пример завершения (не фактический ответ Pulse):

```json
{
  "attempt_id": "5f123f84-20c4-4ca2-9f62-99f9f5750001",
  "status": "CONFIRMED",
  "source": "university",
  "confirmed_at": "2026-12-16T08:00:20Z"
}
```

Для mock `source: "mock"` и явный UI banner. Даты и сроки примеров не означают известный реальный TTL QR.

Коды ошибок: 400 `INVALID_QR_FORMAT`, 401 `AUTH_REQUIRED`, 403 `CONSENT_REQUIRED`/`FORBIDDEN`, 409 `PROFILE_VERSION_CONFLICT`/`ALREADY_DISPATCHED`, 410 `CHALLENGE_EXPIRED`, 422 `CAPTURE_UNSUITABLE`, 429 `RATE_LIMITED`, 503 `ENGINE_UNAVAILABLE`/`UPSTREAM_UNAVAILABLE`. При неопределённой внешней записи возвращаем объект операции со статусом UNKNOWN, а не общий retryable error. Для публичных ошибок не раскрываем внутренние пороги, детали токенов или стек вызовов.

### 9.2. Frontend

React + JavaScript + Vite; мобильный PWA в приоритете, desktop тоже поддерживается. TypeScript — допустимый будущий переход, исходное требование — JS. JSDoc + ESLint + runtime validation; TanStack Query для server state; локальное состояние камеры через hooks, не Redux для всего. Feature-based структура.

```text
src/
├── app/                  # Router, providers, global layout
├── pages/                # Login, Home, Biometrics, Scan, History
├── features/
│   ├── auth/
│   ├── enrollment/
│   ├── biometric-verification/
│   ├── attendance-scan/
│   └── schedule/
├── entities/             # UI-level types and views
└── shared/               # API client, components, validation
```

| Экран | Функции |
|---|---|
| Вход | Форма логина/пароля, блок «Документы и согласия» (§10.2.1), затем код 2FA; статусы challenge, expiry и ошибок |
| Главная | Статус подключения, профиль биометрии, сегодняшнее расписание |
| Моя биометрия | Оформление отдельного биометрического согласия до получения фото СДО и захвата камерой (§10.2.1), регистрация, тест, повторная регистрация, отзыв и удаление |
| Сканирование QR | Камера, декодирование, подготовка проверки, deadline |
| Подтверждение | Явное согласие на текущую операцию, захват/провайдер, обратная связь |
| Результат | Подтверждено Pulse / отказ / неопределённо / тестовая отметка |
| История | Собственные попытки, минимальные статусы |
| Администрирование | Агрегированная статистика batch, аудит по правам; без просмотра лиц |

`navigator.mediaDevices.getUserMedia` требует безопасного контекста HTTPS (локальные исключения для разработки). QR — ZXing JS/browser; native BarcodeDetector только как progressive enhancement. Камеру останавливаем через `track.stop()` при уходе со страницы, освобождаем временные кадры. Не загружаем файлы вместо live capture для проверки. Учитываем iOS/Android, ограничения встроенного WebView, отказ в разрешении камеры и доступный альтернативный сценарий. Service worker не кеширует `/api/`, запросы входа и MFA, изображения, ответы с данными; логин, пароль, OTP и токены не помещаются в localStorage, sessionStorage или IndexedDB. CSP, frame-ancestors, ограниченная Permissions-Policy, no-store для чувствительных ответов. Face ID Apple не предоставляет нам шаблон; WebAuthn — отдельный дополнительный способ входа, не эквивалент нашей 1:1 проверке по фото и может использовать PIN.

## 10. Информационная безопасность и законодательство

### 10.1. Два контура использования

| MVP / тестовый контур | Разрешённый интеграционный / production контур |
|---|---|
| Синтетические фото и шаблоны, mock identity/Pulse по умолчанию | Официально согласованный SSO/attendance интерфейс |
| Локальное шифрованное хранилище, тестовый ML | Допустимая процедура регистрации и проверки, согласованный provider |
| 30 000 синтетических записей и измерение производительности | Обработка реальных данных только при подтверждённом правовом режиме |
| Реальная камера и QR scanner как функции UI; проверка на синтетических/законно предоставленных тестовых образцах в разрешённой среде | Реальная отметка текущего присутствующего участника только после настоящего допустимого подтверждения |
| Тестовый результат явно маркирован | Результат подтверждён университетом |

Режимы не смешиваются: тестовый grant, mock success и синтетический профиль никогда не допускают реальную запись в Pulse. Если полный реальный контур нельзя согласовать к хакатону, демонстрируем end-to-end на mock Pulse и отдельно проверенный разрешённый read-only SSO/расписание или университетский тестовый стенд. Никаких реальных биометрических данных в тестовых наборах без законного основания и соблюдения применимого специального режима.

### 10.2. Применимые нормы РФ

- 152-ФЗ «О персональных данных»: ст. 5 (цели, минимизация, сроки), ст. 6 (основания и поручение обработки), ст. 9 (согласие, отдельное оформление), ст. 11 (биометрия, письменное согласие как общее правило), ст. 16 (автоматизированные решения), ст. 18 (в том числе локализация), ст. 18.1, 19 (меры безопасности), ст. 21 (прекращение и уничтожение), ст. 22 (уведомление). Фото, используемое для установления личности, и самостоятельно сформированные биометрические шаблоны требуют оценки как биометрические персональные данные; псевдонимизация не снимает режим защиты.
- 572-ФЗ от 29.12.2022: специальный режим идентификации и аутентификации. Ст. 15 ограничивает обработку вне ЕБС; ст. 16 устанавливает условия работы с векторами ЕБС в применимых информационных системах, ст. 17 — аккредитацию соответствующих организаций. Ст. 1 и специальные исключения оцениваются применительно к фактическому сценарию; ст. 13 отдельно регулирует проход на территории организаций. Нельзя вывести универсальное право на локальную базу лиц только из письменного согласия.
- До production: юридическая оценка оператором и ИТ/ИБ вуза; установить цели и роли (оператор/обработчик), допустимость используемого источника, применимость 572-ФЗ, условия работы с ЕБС/аккредитованным провайдером или документированным законным исключением. Не утверждаем, что у вуза есть аккредитация или что конкретная интеграция предоставляется.
- При применимости: Постановление Правительства РФ № 1119, приказ ФСТЭК России № 21 и требования к криптографической защите; определение уровня защищённости ИСПДн, моделирование угроз, выбор средств защиты, проверка актуальных редакций на момент внедрения. Сервисы хранения реальных данных и соответствующие базы размещаются в допустимой российской инфраструктуре с учётом требований локализации.

Письменное согласие в электронной форме требует юридически действительного оформления и соответствующей электронной подписи, когда это предусмотрено; обычный checkbox не заменяет такой документ. Предусматриваем добровольность и альтернативный способ отметки без биометрии, отзыв согласия, доступ субъекта к сведениям, исправление и удаление. Отказ автоматической проверки не является самостоятельным основанием для наказания студента. Данные не используются для слежки, рекламы, обучения моделей или несогласованных целей.

**Камеры и 1:N не входят в MVP.** Никакого подключения CCTV или пассивной идентификации людей. Возможный будущий сценарий — добровольная 1:1 проверка на согласованном терминале, отдельная правовая/ИБ оценка; расширение на иной сценарий не следует автоматически из наличия платформы.

### 10.2.1. Документы и согласия при входе и регистрации

На экранах входа и первичной регистрации размещаем блок «Документы и согласия», реализующий пользовательскую часть требований §10.2. Используем конкретные названия документов и целей; общей кнопки «Согласен с правовыми нормами» недостаточно. Политика обработки персональных данных доступна по ссылке до отправки формы. Согласия оформляются отдельно от пользовательского соглашения и ознакомления с политикой; флажки по умолчанию сняты.

| Этап | Элемент интерфейса | Поведение |
|---|---|---|
| Первый вход / регистрация аккаунта | Ссылка «Политика обработки персональных данных», отдельный флажок «Даю согласие на обработку персональных данных для входа и работы в UniBio» со ссылкой на полный текст согласия; кнопка «Согласиться и войти» | До отправки логина и пароля пользователь знакомится с документами и выражает согласие для обработки на этом основании. Биометрическое согласие не является условием обычного входа |
| Регистрация биометрии | Отдельный флажок «Даю согласие на обработку биометрических персональных данных для регистрации и подтверждения личности при отметке посещаемости», ссылка на полный текст; кнопка «Оформить согласие и продолжить» | Сначала оформляется юридически действительное согласие, затем разрешаются получение фото из СДО, извлечение и хранение шаблона и подтверждение через камеру |
| Повторный вход / повторная регистрация | Статус ранее оформленных согласий и ссылки на их версии | Сервер проверяет действительность, цель и срок; повторное оформление требуется при истечении, отзыве или изменении объёма обработки, требующем нового согласия. Действующее согласие не запрашиваем заново при каждом входе |
| Личный кабинет → «Документы и согласия» | Просмотр оформленных документов и кнопка «Отозвать согласие на обработку биометрических данных» | Отзыв блокирует новые биометрические проверки и запускает предусмотренную процедуру удаления; показываем альтернативный способ отметки без биометрии |

Полный текст каждого согласия определяет оператора, цель, состав данных и действий, используемый источник фото СДО, формирование и хранение вектора лица, проверку камерой, сроки, получателей/обработчиков и способ отзыва в применимом объёме. Для биометрии кнопка запускает предусмотренное §10.2 оформление отдельного документа с требуемой электронной подписью; один флажок, университетский OTP или разрешение браузера на камеру сами по себе не считаются таким оформлением. Отказ от биометрии не препятствует обычному входу и доступу к альтернативному сценарию.

Identity фиксирует согласие для входа и обработки данных аккаунта, Biometric Service — биометрическое согласие. На сервере сохраняем пользователя, тип и цель согласия, версию и хеш точного текста, время оформления, срок действия, ссылку на доказательство оформления/подписанный документ и время отзыва. До подтверждения личности действие на форме входа связано с серверной попыткой, после успешного входа — с проверенным пользователем; отдельная запись не содержит пароль или OTP. Значение `accepted=true` от клиента без серверной проверки версии документа и требуемого доказательства не разрешает биометрическую обработку.

Согласия покрывают волеизъявление пользователя; обязанности оператора из §10.2 (правовой режим, уведомления, локализация, защита данных и допустимость источника) выполняются отдельно и не заменяются кнопкой на фронтенде.

### 10.3. Threat model

| Угроза | Мера |
|---|---|
| Подмена учётной записи / phishing | Форма входа на домене UniBio по HTTPS, серверная проверка университетской идентичности, MFA, привязка challenge к браузеру, CSRF и rate limiting; пароль/OTP не сохраняются |
| Кража сессии | Secure HttpOnly cookies, CSRF, rotation, TTL, revocation |
| IDOR/BOLA | Subject ownership и scope на каждом endpoint |
| Утечка БД | Envelope encryption, отдельный KMS, least privilege, encrypted backups |
| Подмена эталона | Step-up + независимая проверка личности, атомарное версионирование |
| Photo/video/replay/deepfake | PAD, challenge binding, rate limit, испытания, trusted capture для production |
| Подделка биометрического результата | Только серверные grants, scoped mTLS identities, запрет client verified flag |
| Повтор QR / grant | Single-use, operation digest, TTL, upstream dedup и reconciliation |
| Вредоносный QR / SSRF | Parse as data, allowlist, no arbitrary fetch/redirect, egress restrictions |
| Злоупотребление внешним клиентом | Scopes, purpose, quotas, registered client, user intent, audit |
| Скрытая утечка в логах/трейсах | Redaction, no request body logging, low-cardinality metrics |
| Компрометация worker/model | Signed/verified model artifacts, restricted network, non-root, image scans |
| Отказ Engine или Pulse | Deadlines, backpressure, circuit breaker, fail closed for automatic marking |
| Отзыв согласия в ходе операции | Проверка актуальности при захвате и consumption, отмена неотправленных |
| Злоупотребление админом | Separation of duties, защищённый аудит, dual control для ключей/импорта |

API Gateway не заменяет service auth; private network, mTLS (для MVP внутренний CA, в production управляемая PKI), JWT verification, отдельные service identities и firewall/egress allowlist. Secrets не коммитятся; local development только dummy secrets. Сторонние аналитические SDK и внешние ML API не получают лица. При инциденте блокируем операции, изолируем скомпрометированный контур, сохраняем допустимые доказательства, выполняем применимые уведомления и процедуру реагирования.

### 10.4. Жизненный цикл данных

Начальные сроки ниже — **проектные ограничения тестовой среды**, не утверждение о законных сроках в production. Оператор должен утверждать конкретные сроки отдельно для каждой цели.

| Вид данных | Политика |
|---|---|
| Пароли/OTP | Принимаются из формы UniBio только для текущего запроса авторизации/подтверждения; без сохранения, кеширования и журналирования |
| Фото/кадры захвата | Только время операции, без штатного долговременного хранения; ограниченный staging TTL при необходимости |
| Эталон | До окончания конкретной цели/согласия или смены версии; блокировка при отзыве |
| Challenge / grant | Короткоживущие, например 30–60 с на тестовом стенде с учётом QR; не переносить в новую операцию |
| QR payload | Только до dispatch/reconciliation deadline, затем очистка; минимальный digest при необходимости |
| External session | По сроку и допустимому механизму отзыва провайдера |
| Kafka/DLQ | Минимальный утверждённый retention, тестовый ориентир 1–3 суток; без секретов |
| Audit / receipts | Отдельный срок по цели и обязательствам, ограниченный доступ |
| Backups | Ограниченный цикл, шифрование, реестр восстановления/удаления |

Deletion: блокируем профиль/цель сразу, отменяем pending jobs и grants, удаляем активные и временные копии/ключевой материал, выполняем запрос провайдеру при применимости, подтверждаем уничтожение. При восстановлении резервной копии повторно применяем tombstones/revocation ledger до обслуживания пользователей, чтобы удалённые профили не ожили. Аудит не хранит лицо и не становится бессрочной копией персональных данных. Сроки и документирование уничтожения определяются по действующим требованиям, включая ст. 21 152-ФЗ.

## 11. Структура репозитория

Monorepo с независимыми сборками и контрактами. Maven для Java, `pyproject.toml` для Python, npm для frontend.

```text
unibio/
├── backend/
│   ├── identity-service/           # Java / Maven / Flyway
│   ├── mirea-integration-service/  # Java / Maven / Flyway
│   ├── biometric-service/          # Java / Maven / Flyway, batch worker mode
│   ├── attendance-service/         # Java / Maven / Flyway
│   ├── biometric-engine/           # Python / grpcio / ONNX Runtime
│   └── shared/
│       ├── buf.yaml
│       └── src/main/proto/com/unibio/
│           ├── identity/v1/
│           ├── integration/v1/
│           ├── biometric/v1/
│           ├── verification/v1/
│           ├── attendance/v1/
│           └── engine/v1/
├── frontend/
│   └── web-app/                    # React / JavaScript / Vite
├── contracts/
│   ├── openapi/
│   ├── asyncapi/
│   └── events/                     # JSON Schema
├── sdk/                            # Generated clients, no shared domain
│   ├── java/
│   ├── python/
│   └── javascript/
├── infrastructure/
│   ├── nginx/
│   ├── postgres/
│   ├── redis/
│   ├── kafka/
│   ├── vault/
│   ├── monitoring/
│   ├── certificates/               # Scripts/config only, never private keys
│   └── docker/
├── tests/
│   ├── contract/
│   ├── integration/
│   ├── e2e/
│   ├── security/
│   ├── load/
│   └── fixtures/synthetic/
├── docs/
│   ├── architecture/
│   ├── api/
│   ├── adr/
│   ├── threat-model/
│   └── runbooks/
├── .github/workflows/
├── docker-compose.yaml
├── .env.example                    # Dummy placeholders only
├── ARCHITECTURE.md
└── README.md
```

| Контракт | Инструмент |
|---|---|
| REST | OpenAPI 3.1 |
| Internal RPC | Protobuf + Buf |
| Kafka | AsyncAPI + JSON Schema |
| Model manifest | JSON Schema |
| Contract compatibility | Buf breaking, schema checks, consumer/provider tests |

Каждый сервис имеет собственный Dockerfile, миграции, зависимости, тесты. CI — path-filtered builds, unit/architecture tests, contract checks, integration tests, SBOM, dependency/image scanning. Никаких студенческих фото, эмбеддингов, токенов или private keys в репозитории и CI artifacts.

## 12. Окончательный стек

| Категория | Технология |
|---|---|
| Business Services | Java 21 LTS, Spring Boot, Spring Security |
| Build | Maven Wrapper |
| Persistence | PostgreSQL, Spring Data/JPA adapter, Flyway |
| Python Engine | Python 3.12 (проверить совместимость моделей), grpcio |
| ML Runtime | ONNX Runtime CPU/GPU, OpenCV, NumPy |
| Face Embedding / PAD | Лицензионно допустимые модели, версия по результатам тестов |
| Frontend | React, JavaScript, Vite, TanStack Query |
| QR scanner | ZXing JS, getUserMedia |
| Public API | HTTPS REST, OpenAPI |
| Internal API | gRPC, Protobuf, Buf, grpc-java |
| Event Broker | Apache Kafka KRaft, Spring for Apache Kafka |
| Temporary State | Redis, optional for small dev profile |
| Encryption / secrets | Vault/KMS adapter, approved crypto for production |
| Edge | Nginx |
| Authentication | University SSO through supported protocol; Spring Security; optional standard IdP for external client credentials |
| Resilience | Resilience4j, gRPC deadlines, retry policies |
| Observability | OpenTelemetry, Micrometer, Prometheus, Grafana |
| Logs/traces | Structured JSON, optional Loki/Tempo/Jaeger, redacted |
| Deployment | Docker Compose, Linux |
| CI/CD | GitHub Actions or university runner |
| Testing | JUnit 5, ArchUnit, Testcontainers, WireMock, pytest, Playwright |
| Load | k6 / ghz, synthetic dataset |

Фиксируем совместимые релизы в lockfiles/BOM и проверяем CVE. Не используем «latest» теги в воспроизводимой сборке. Для Python ML-контейнера предпочтителен Debian/Ubuntu slim (manylinux wheels); если хост Alpine, не требуется, чтобы каждый контейнер был на Alpine. Нужен совместимый Docker/container runtime и при GPU — корректный NVIDIA runtime/драйвер.

## 13. Инфраструктура и масштабирование

### 13.1. MVP deployment

```mermaid
flowchart TB
    Internet[Student browser] --> GW[Nginx :443]
    subgraph HOST["Linux host · Docker Compose"]
        GW --> WEB[Frontend static assets]
        GW --> ID[Identity]
        GW --> A[Attendance]
        GW --> B[Biometric]
        ID --> I[Integration]
        A --> I & B
        B --> ML[Python Engine]
        B --> K[Kafka KRaft]
        W[Biometric batch worker] --> B & ML
        K --> W
        ID & I & A & B --- PG[(PostgreSQL)]
        ID & A --- R[(Redis)]
        B & I --> V[Vault/KMS]
    end
    I --> U[Approved university endpoints]
```

Публичен только HTTPS reverse proxy, включая endpoints входа и MFA; остальные порты private. Networks: edge, application, biometric, data, messaging (с ограниченным членством). Biometric Engine в restricted network без общего интернет-доступа. Не монтируем docker socket, контейнеры non-root, read-only root FS где возможно, resource limits, отдельные credentials. Для mock профиль compose может работать без внешнего API. `core` профиль: frontend, 4 Java, Engine, PostgreSQL, Redis при необходимости, local test KMS. `batch` добавляет Kafka и worker; production требует полноценного KMS/PKI и согласованного provider.

| Ресурс | Минимальный стенд (ориентир) | Рекомендуемый хакатон-стенд |
|---|---:|---:|
| CPU | 4 vCPU | 8 vCPU |
| RAM | 8 GB с ограничениями | 16 GB (32 GB при тяжёлом batch) |
| SSD | 50 GB | 100 GB |
| GPU | Не обязателен | Опционально для ускорения batch |

Оценка не проверена нагрузочными тестами. Ограничиваем Java heap по сервисам, ONNX threads и Kafka memory; задаём separate concurrency for batch and interactive. Single host — единая точка отказа, не production HA.

### 13.2. Kafka и БД

| Параметр | MVP batch | Production (после оценки нагрузки) |
|---|---|---|
| Kafka brokers | 1 KRaft combined | 3+ brokers, отдельные controllers при необходимости |
| Replication | 1 | 3 |
| min ISR | 1 | 2 |
| acks / idempotent producer | all / enabled | all / enabled |
| PostgreSQL | 1 instance, 4 DBs | Separate biometric instance, HA as required |
| Secrets | Test KMS / isolated Vault | Managed hardened KMS/approved means |
| Backups | Encrypted synthetic/test backups | Tested, access-controlled, policy-compliant |

### 13.3. Пропускная способность

Пусть 3000 студентов начинают отметку за 60 с: средняя интенсивность = 50 проверок/с. При всплеске 3000 за 10 с — 300/с. Это сценарии нагрузки, не прогноз фактического поведения. Если один warmed engine на измеренном оборудовании обеспечивает 10 end-to-end вычислительных проверок/с, для 50/с нужно минимум 5 таких engine instances при полной загрузке; с целевой загрузкой 70% — ceil(50 / (10 × 0,7)) = 8. Для 300/с — около 43 при тех же условных предпосылках. Реальная производительность измеряется на целевом размере пакета, PAD и модели; bottleneck может оказаться в сети, KMS, upstream quotas или user capture.

Нагрузочные тесты отдельно измеряют server-side latency и время действий пользователя. Пример инженерного SLO для стенда: p95 server-side verification ≤ 2 с при согласованной нагрузке, без учёта человеческих действий; p95 local API ≤ 300 мс для лёгких запросов. Это целевые гипотезы, не достигнутые показатели. Upstream latency/TTL — отдельные условия. При перегрузке отклоняем новые операции ограниченно и явно, не копим бесконечную очередь до истечения QR.

### 13.4. Этапы роста

```mermaid
flowchart TD
    M["MVP: one host, synthetic DB, 5 services"] --> P["Approved pilot: controlled users, approved provider and Pulse contract"]
    P --> S["Scale: replicas, dedicated biometric compute, separate databases"]
    S --> H["Production: HA, hardened keys, audited processing, DR"]
```

На росте реплицируем stateless Java и Engine за private load balancer, делим interactive/batch compute pool, увеличиваем число Kafka partitions по измеренной нагрузке, выделяем PostgreSQL/KMS. Состояние не хранится в памяти единственного инстанса. Kubernetes, service mesh и GPU autoscaling только при необходимости и наличии компетенций. Не добавляем vector database, Elasticsearch или отдельный workflow engine для пяти сервисов без подтверждённой потребности.

## 14. Тестирование и наблюдаемость

### 14.1. Тестовая стратегия

| Уровень | Что проверяем |
|---|---|
| Unit / domain | Переходы состояний, consent, expiry, version, one-time grant |
| Architecture | ArchUnit: domain не зависит от adapters/frameworks |
| Integration | PostgreSQL/Kafka с Testcontainers, rollback/outbox, concurrent grant consume |
| Contract | OpenAPI, protobuf compatibility, event schemas, WireMock Pulse adapter |
| Python | Quality checks, model manifest, deterministic preprocessing, invalid input |
| ML evaluation | FMR/FNMR, APCER/BPCER, device/light variation, independent test sets |
| E2E | Login → enroll → QR → verify → mock confirmed; failure routes |
| Security | IDOR, CSRF, session fixation, expired grants, replay, SSRF, log redaction |
| Load | 30 000 synthetic jobs, peak verification, backpressure, memory |
| Recovery | Crash before/after dispatch, UNKNOWN reconciliation, DB restore + revocation ledger |
| Approved pilot | Real SSO, real QR and official result only under authorization |

Не выбираем порог модели по тем же данным, на которых объявляем точность. Никакого тестирования биометрии на случайных студенческих фото. Нагрузочный dataset — синтетические записи и, при необходимости, лицензионно допустимые синтетические изображения; фиксируем, проверяем ли только хранилище или полную inference pipeline. Результаты PAD на демонстрации не означают сертификацию защиты.

### 14.2. Обязательные негативные кейсы

- Неправильный/истёкший QR, отсутствующее/отозванное согласие, нет активного шаблона — нет вызова mutation Pulse.
- Ошибка PAD, чужое лицо, истёкший challenge, подмена `user_id`, подмена QR после verification — нет dispatch.
- Одновременное двойное потребление grant — ровно одна успешная операция потребления.
- Повтор запроса с тем же ключом — та же операция, не новая отметка.
- Crash/timeout после возможной записи — UNKNOWN, не автоматический повтор.
- Истёкшая университетская сессия — повторный вход, без переиспользования просроченного разрешения.
- Удаление/перерегистрация — старая версия и pending grants не дают новых разрешений.
- Mock assertion не принимается real adapter, не происходит cross-environment replay.
- Прямой вызов internal Integration без authorized dispatch — отказ.
- Утечка фото/QR/токенов в logs, Kafka, backups/staging — тесты проверяют отсутствие непредусмотренных копий.

### 14.3. Metrics and tracing

`verification_duration_seconds`, `engine_queue_depth`, `engine_inference_seconds`, `enrollment_jobs_total{state}`, `attendance_attempts_total{state}`, `upstream_latency_seconds`, `upstream_unknown_total`, `consent_revocation_pending`, `deletion_job_age`, `outbox_lag`, `kafka_consumer_lag`, `grant_consumption_conflicts`. Metrics labels не содержат user_id/QR/score. OTel traces передают correlation IDs без PII и request bodies. Audit store с ограниченным доступом и контролем целостности; аудит — не то же самое, что debug logs. Alerting на рост UNKNOWN, истечение сроков очистки, ошибки KMS, недоступность Engine, необычный уровень отказов; абсолютные пороги определяем измерениями.

## 15. План реализации MVP

| Этап | Результат / acceptance |
|---|---|
| 0. Integration spike + security/legal | Проверен согласованный интерфейс или зафиксирован mock/test режим |
| 1. Contracts and infrastructure | Monorepo, compose, отдельные БД, REST/proto, CI, private network |
| 2. Identity + Integration | Вход в mock/approved SSO, local session, профиль, расписание |
| 3. Biometric Engine | Тестовая quality/extract/compare pipeline, PAD evaluation baseline |
| 4. Biometric Service | Согласия, encrypted template, registration, renewal, revoke, grant |
| 5. Attendance Service + frontend | Сканирование QR, обязательный server-side verification gate, state machine |
| 6. Batch and reliability | 30 000 synthetic jobs, outbox, worker, нагрузочные метрики |
| 7. E2E + demo | Happy path, отказ на неверной проверке, expiry, duplicate, UNKNOWN, deletion |
| 8. Approved integration pilot (условно) | Реальная собственная отметка с разрешённым provider/API, подтверждённая Pulse |

Parallel workstreams: frontend, Java Identity/Integration, Java Biometric/Attendance, Python Engine, infrastructure/tests. Вначале согласовать контракты и ownership, затем команды могут параллельно использовать mocks. Не блокировать разработку всего проекта из-за неподтверждённого внешнего API.

**Приоритет на хакатон:** работающая сквозная демонстрация регистрации и 1:1 проверки на разрешённом тестовом контуре, реальный QR scanner, отказ при неверной биометрии, проверяемый результат отметки на тестовом либо согласованном настоящем интерфейсе, доказательство масштабируемости и защищённого хранения. Расписание и панель batch — дополнительные удобства. Kafka подключить после работы основного синхронного сценария; не превращать саму отметку в асинхронный blind retry.

## 16. Главные архитектурные правила проекта

1. Каждый сервис владеет своим bounded context и БД.
2. Domain не зависит от REST, Kafka, gRPC, SDK МИРЭА или ML runtime.
3. Java управляет бизнес-логикой; Python выполняет только вычисления.
4. Integration — единственное место для университетских credentials и внешнего протокола.
5. Биометрические данные не передаются внешним клиентам, Identity, Attendance или Kafka.
6. Consent и шаблон — источник истины в Biometric Service; события не заменяют актуальную проверку полномочий.
7. Отметка требует одноразового серверного grant, связанного с пользователем, сессией, целью, конкретным QR и операцией.
8. Клиент не может сам объявить биометрическую проверку успешной.
9. Успех отметки подтверждает только upstream; UNKNOWN отличается от успеха и отказа.
10. Сетевой timeout не означает, что операция не была выполнена; не повторяем внешнюю запись вслепую.
11. REST — внешний API, gRPC — внутренний RPC, Kafka — асинхронные задачи/события.
12. Outbox/Inbox, идемпотентность, deadlines, bounded retries и версия контрактов обязательны для распределённых процессов.
13. Все чувствительные данные минимизируются, шифруются, имеют утверждённый срок хранения и процедуру удаления.
14. Не собираем реальные фото массово без разрешённого источника и подтверждённого правового режима.
15. Test и production строго изолированы; никакая имитация проверки не авторизует реальную отметку.
16. Смена эталона требует подтверждения личности, а не произвольной загрузки фото.
17. В MVP только 1:1; pgvector, CCTV, поиск лица 1:N исключены.
18. Не вводим Kubernetes, service mesh и дополнительные микросервисы без необходимости.
19. Версии моделей, пороги, лицензии и ограничения фиксируются и проверяются.
20. Отказ от биометрии не лишает официального альтернативного способа отметки; нельзя заявлять, что лицо + QR гарантирует присутствие.

## Итоговое архитектурное решение

**Event-Driven Microservices Architecture with Hexagonal Architecture, DDD, gRPC Communication, Apache Kafka and Privacy-by-Design Biometric Verification.**

| Уровень | Технология |
|---|---|
| Business logic | 4 Java Spring Boot services |
| Biometric computation | 1 Python gRPC service |
| Frontend | React / JavaScript / Vite PWA |
| Public API | REST / HTTPS |
| Internal API | gRPC / mTLS |
| Async jobs and events | Kafka |
| Persistent state | PostgreSQL, DB per service |
| Temporary state | Redis |
| Template storage (test) | Encrypted versioned embeddings, KMS |
| University integration | Isolated supported Pulse/SSO adapter |
| Production biometrics | Approved provider / lawful deployment model |

Основной архитектурный компромисс — повышенная инфраструктурная сложность четырёх JVM, Python, Kafka и отдельных контуров на одном хосте. Это оправдано независимым развитием биометрического ядра и университетской интеграции, но для хакатона Kafka, отдельный batch worker и полный monitoring stack подключаем поэтапно. Самая существенная неопределённость — не объём хранения, а правовой режим реальной биометрии и доступность официально разрешённого интеграционного интерфейса Pulse.

## Примечание о статусе реализации и источники

Документ — проектное решение, не результат уже выполненной разработки или юридическое заключение. Все локальные API, схемы, protobuf, статусы и размеры инфраструктуры предлагаются как основа реализации. Контракты Pulse и реальные запросы не проверены авторизованным тестом. Срок QR, наличие API фото, механизм подключения стороннего SSO, лицензии конкретных ML-моделей, допустимость реальной регистрации/обработки и нагрузочные показатели требуют подтверждения. Предложенное название и число сервисов выбраны архитектурно; фронтенд остаётся JavaScript по требованию команды.

### Источники и ориентиры (проверены 16.12.2026 в доступной части)

- РТУ МИРЭА: [Pulse](https://pulse.mirea.ru/), [сервисы](https://pulse.mirea.ru/services) — предоставленные адреса, автоматизированный просмотр недоступен.
- Официальный канал РТУ МИРЭА: [информация о QR-отметке](https://t.me/s/rtumirea_official?before=16984), [информация об обязательной MFA](https://t.me/s/rtumirea_official?before=20286).
- Неофициальные клиенты: [pymirea](https://github.com/muskhnv/pymirea), [исходный код авторизации](https://github.com/muskhnv/pymirea/blob/main/pymirea/auth.py), [go-mirea session](https://pkg.go.dev/github.com/silverhans/go-mirea/session), [go-mirea auth](https://pkg.go.dev/github.com/silverhans/go-mirea/auth). Наличие кода не равно разрешению на использование API.
- 152-ФЗ (редакция от 26.07.2026 в доступном источнике): [ст. 11](https://www.consultant.ru/document/Cons_doc_LAW_61801/7336c78762a98b5f4f698b8c3800dca1111acc16/).
- 572-ФЗ (редакция от 28.12.2024 в доступном источнике): [ст. 13](https://www.consultant.ru/document/cons_doc_LAW_436110/2515e702fc69ef591c95397631659d4a631bd844/), [ст. 15](https://www.consultant.ru/document/cons_doc_LAW_436110/b599780118c89e6e1fba4fb8a98aa3e77fb72fcc/), [ст. 16](https://www.consultant.ru/document/cons_doc_LAW_436110/cad9740390b6616a1bfed2d0034b67f9ab82d951/), [ст. 17](https://www.consultant.ru/document/cons_doc_LAW_436110/e11150961ddaaf4011b30acbb85f942292f8b7e2/). Проверка всех подзаконных требований и применимости исключений остаётся задачей правовой экспертизы.
- [NIST SP 800-63B-4](https://pages.nist.gov/800-63-4/sp800-63b.html) — инженерные рекомендации по аутентификации/PAD, не нормативный акт РФ.
- Техническая документация для реализации: [gRPC](https://grpc.io/docs/), [Apache Kafka](https://kafka.apache.org/documentation/), [Spring Security](https://docs.spring.io/spring-security/reference/), [ONNX Runtime](https://onnxruntime.ai/docs/), [PostgreSQL](https://www.postgresql.org/docs/), [OpenAPI](https://spec.openapis.org/oas/latest.html), [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457), [getUserMedia](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia). Эти ссылки — ориентиры для разработки; совместимость конкретных релизов проверяется при сборке.
