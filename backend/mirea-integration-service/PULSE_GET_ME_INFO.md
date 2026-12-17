# Pulse: результаты исследования GetMeInfo и план серверной авторизации

Дата исследования: 16–17.12.2026. Документ дополняет [PULSE_AUTH.md](PULSE_AUTH.md)
новыми результатами из браузера пользователя и сохранённого frontend bundle.
Требования к архитектуре и границам сервисов — в [ARCHITECTURE.md](../../ARCHITECTURE.md).

**Результат:** найден профиль текущего пользователя, восстановлена его protobuf-схема,
проверена стабильность `userId` после logout/login и вручную проверено скачивание `photoUrl`.
Серверный вход из UniBio пока не реализован и настоящим аккаунтом из backend не проверялся.

В документе намеренно отсутствуют персональные значения UUID, ФИО, email, cookies,
OTP, session identifiers и полные подписанные ссылки. Данные в примерах — заглушки.

## Что реализовано в рабочей копии 17.12.2026

- Этап B: отдельная protobuf-схема и строгий бинарный unary-клиент без боевого транспорта.
  Тесты: синтетические fixtures и HTTP на loopback. Успешный профиль возвращает только
  `urn:unibio:provider:pulse` + `userId`. Это namespace интеграции, не OIDC issuer;
  соответствие `sub` не предполагается. В verified login этот источник не включён.
- Этапы D–F: в существующем синтетическом потоке — четыре явных статуса, привязка
  к браузеру и неизменной паре провайдера, устойчивый bind с поколением и повторяемой
  квитанцией, контролируемое восстановление после потери ответа. Введены миграции
  Identity V5 и Integration V6. Подробности и порядок обновления в README обоих сервисов.
- Этап C не реализован: UniBio не подключён к живому SSO, не принимает внешние
  cookies и не воспроизводит университетские формы и callback. Для реального режима
  нужны согласованный вход через университет, разрешённый тестовый аккаунт и
  подтверждение правил доступа к профилю и фото. Никаких запросов к настоящему
  upstream в текущих проверках не было, в том числе к фото и посещаемости.
- Получение фото, настоящие согласия, PAD, enrollment и grant для реальных лиц закрыты.
  Не установлено, требуется ли авторизация для загрузки фотографии. Синтетические
  профили и MOCK-данные не преобразуются в PULSE и наоборот.

## 1. Какую неопределённость закрывали

Для реального входа UniBio недостаточно получить cookie Pulse. Нужно узнать, какому
аккаунту принадлежит эта сессия, и связать его с одним внутренним UUID независимо
от повторных входов. Введённый логин, email, имя, ID токена и ID сессии не должны
подменять идентификатор аккаунта.

Второй вопрос — есть ли подтверждённый сервером источник изображения профиля,
который в дальнейшем можно использовать в допустимом процессе enrollment.

Выбранный вариант интеграции: серверный Pulse login flow на Java внутри существующего
MIREA Integration Service. Собственный OIDC client UniBio остаётся альтернативой,
требующей отдельного подключения; он сам по себе не предоставляет сессию Pulse.

## 2. Что сделали

1. Пользователь самостоятельно авторизовался в Pulse и открыл DevTools → Network.
2. Сначала исследовали `/services`: страница не является документацией API.
3. После открытия профиля `/settings` обнаружили XHR `GetMeInfo`.
4. Установили точные URL, метод и Content-Type. Preview не показывал JSON,
   поскольку ответ передаётся бинарным protobuf внутри gRPC-Web.
5. В JavaScript нашли `UserService.GetMeInfo`: запрос кодируется через `K1`,
   ответ декодируется через `q1`. Далее разобрали `J1`, `Y1`, `X1`, `Z1` и wrapper `q`.
6. Пользователь сохранил bundle в «Загрузки». Он прочитан как текст;
   JavaScript из него не исполнялся и в проект не копировался.
7. По encode/decode восстановили номера полей и типы, а по использованию в приложении
   проверили назначение `userId`.
8. Пользователь предоставил ответы до выхода и после нового входа в тот же аккаунт.
   Сравнили идентификатор аккаунта и изменившийся контекст аутентификации.
9. Из ответа выделили подписанную `photoUrl`. Первое открытие показывало страницу
   «не найдена» самого frontend Pulse. Рассмотрели возможное влияние service worker;
   окончательная причина первого отказа не установлена.
10. При следующем открытии браузер предложил скачать JPG. Пользователь скачал файл
    и подтвердил, что изображение совпадает с его фото из СДО. Его содержимое
    ассистентом не скачивалось и в репозитории не сохранялось.

### Источник схемы

Локальный файл: `shared-iWTtjNn6.js`, размер 4 985 306 байт.
SHA-256:

```text
e9969799ec0d0f206848eee45ddf2923eb5af7688195a3c586c98e1c6251769f
```

Это технический снимок конкретной версии приложения. Минифицированные имена `q1`,
`Y1` и другие могут измениться в следующей сборке; они не являются именами
официального API. Исходные имена protobuf messages и оригинальный `.proto` не получены.

## 3. Подтверждённый метод и транспорт

```text
POST https://pulse.mirea.ru/rtu_tc.rtu_attend.app.UserService/GetMeInfo
HTTP 200
Content-Type: application/grpc-web
```

В предоставленных ответах присутствовал trailer `grpc-status: 0`.
Сам по себе HTTP 200 не доказывает авторизацию: protobuf содержит отдельный
вариант `notAuthorized`.

В bundle класс `NUe` использует service `rtu_tc.rtu_attend.app.UserService`.
Метод `GetMeInfo` выполняет `K1.encode(request)`, вызывает `rpc.request`,
затем передаёт protobuf payload в `q1.decode`.

Transport `tKe` использует binary gRPC-Web client с `withCredentials: true`.
Общие metadata штатного клиента:

```text
pulse-app-version: <AppVersionWithBuildId из runtime config>
pulse-app-type: pulse-app
x-requested-with: XMLHttpRequest
```

В библиотеке gRPC-Web также устанавливаются заголовки framing/protocol.
Обязательность каждого metadata и условия использования API сторонним приложением
не проверены. Не нужно выдавать UniBio за официальное приложение, копировать
устаревшую версию клиента или добавлять неподтверждённые заголовки «на всякий случай».

## 4. Восстановленная wire-схема

### 4.1. Запрос

| JS codec | Поле | Номер | Тип |
| --- | --- | --- | --- |
| `K1` | `appUrl` | 1 | string |
| `K1` | `logourUrl` | 2 | message-wrapper со string `value` в поле 1 |

`logourUrl` — именно такое написание в bundle, включая опечатку.
`fromJSON` принимает также `logour_url`. Это не поле `logoutUrl` из ответа.
Нельзя менять его написание в JSON mapping или кодировать wrapper как обычную строку.
На wire решающими остаются номер поля и его тип.

Штатный frontend в `VJe` вызывает:

```js
useGetMeInfoSWR({
  appUrl: window.location.origin,
  logourUrl: window.origin
})
```

Для наблюдаемого сайта origin — `https://pulse.mirea.ru`. Запрос не содержит
user ID, выбранного клиентом: сервер возвращает профиль по контексту сессии.
Указывать UniBio callback вместо разрешённых адресов Pulse без отдельного
подключения клиента нельзя.

### 4.2. Ответ

| Message / JS codec | Поле | Номер | Тип |
| --- | --- | --- | --- |
| Response / `q1` | `authorized` | 1 | message `J1`, oneof `result` |
| Response / `q1` | `notAuthorized` | 2 | message `X1`, тот же oneof |
| Authorized / `J1` | `user` | 1 | message `Y1` |
| Authorized / `J1` | `logoutUrl` | 2 | string |
| User / `Y1` | `userId` | 1 | string |
| User / `Y1` | `firstname` | 2 | string |
| User / `Y1` | `lastname` | 3 | string |
| User / `Y1` | `middlename` | 4 | StringValue wrapper |
| User / `Y1` | `claims` | 5 | repeated message `Z1` |
| User / `Y1` | `email` | 6 | string |
| User / `Y1` | `userPreferences` | 7 | StringValue wrapper |
| User / `Y1` | `photoUrl` | 8 | optional string |
| Claim / `Z1` | `type` | 1 | string |
| Claim / `Z1` | `value` | 2 | string |
| NotAuthorized / `X1` | `loginUrl` | 1 | string |
| NotAuthorized / `X1` | `claims` | 5 | repeated message `Z1` |

Codec `q` для строкового wrapper содержит string `value` в поле 1;
он wire-совместим с `google.protobuf.StringValue`.

Упрощённое представление **декодированного JS-объекта**, не JSON endpoint:

```js
{
  result: {
    $case: "authorized",
    authorized: {
      user: {
        userId: "<Pulse account ID>",
        firstname: "<имя>",
        lastname: "<фамилия>",
        middlename: "<отчество либо отсутствует>",
        claims: [{ type: "<название>", value: "<значение>" }],
        email: "<email>",
        userPreferences: "<JSON-строка настроек либо отсутствует>",
        photoUrl: "<временный подписанный URL либо отсутствует>"
      },
      logoutUrl: "<URL выхода Pulse>"
    }
  }
}
```

### 4.3. Какие claims наблюдались

В предоставленных пользователем ответах обнаружены:

- `auth_time` — время аутентификации в формате числовой строки;
- `jti` — идентификатор токена;
- `iss` — строка `https://sso.mirea.ru/realms/mirea`;
- `typ`, `email_verified`, `name`, `preferred_username`, `lastname`;
- session claim `http://schemas.xmlsoap.org/ws/2005/05/identity/claims/sid`;
- email claim и role claim, для проверенного аккаунта — `student`;
- несколько `feature_flag` для функций самого Pulse.

Это поля HTTPS/gRPC-ответа Pulse, а не полученный и самостоятельно проверенный
UniBio ID token. Нельзя объявлять строку `iss` доказательством проверки JWT,
автоматически переносить feature flags в разрешения UniBio или принимать любую
роль из upstream как локальную административную роль.

## 5. Какие выводы подтверждены

### 5.1. Идентификатор аккаунта

Нужный путь:

```text
result.$case == "authorized"
result.authorized.user.userId
```

`Y1` декодирует protobuf field 1 в `userId`. В `VJe` приложение передаёт это поле
в `A4.identify(...)` как пользовательский идентификатор.
Дополнительное статическое подтверждение различия аккаунта и сессии: session codec
`n0` имеет самостоятельные поля `id` (1) и `userId` (2). Отладочный RPC для проверки
не вызывался; вызывать `DebugUserAccountInfo` для реализации входа не требуется.

Результат ручного logout/login одного и того же аккаунта:

| Поле | До и после нового входа |
| --- | --- |
| `userId` | Совпал |
| `auth_time` | Изменился |
| `jti` | Изменился |
| `sid` | Изменился |
| gRPC status | 0 в обоих ответах |

Это практическое подтверждение стабильности `userId` при проверенном повторном
входе с обновившимся контекстом аутентификации. Долгосрочный контракт и поведение
для всех аккаунтов/миграций университета этим не доказаны.

Для UniBio используем пару **namespace провайдера Pulse + `userId`**.
Например, для существующего поля `issuer` можно выбрать фиксированный локальный
namespace `urn:unibio:provider:pulse`, а для `external_subject` — Pulse `userId`.
Это пример конкретной политики, не фактический OIDC issuer; значение нужно
зафиксировать в коде/контракте и использовать одинаково во всех сервисах.
Если проект уже имеет подходящий namespace, следует использовать его.

Нельзя подставлять SSO issuer к Pulse account ID, объявляя его OIDC `sub`:
равенство `userId` и SSO `sub` не установлено. `jti`, `sid`, логин, email и ФИО
не используются как ключ связывания. Mock account не объединяется с реальным
по совпадению имени, email или произвольно похожего ID.

### 5.2. Ссылка на фото

Наблюдаемый вид:

```text
https://pulse.mirea.ru:443/s3/b-photos/<Pulse account ID>?<подписанные параметры>
```

В query присутствуют `X-Amz-Date`, `X-Amz-Expires`, `X-Amz-Algorithm`,
`X-Amz-Credential`, `X-Amz-SignedHeaders`, `X-Amz-Signature` и
`response-content-disposition=attachment...`.
Последний параметр объясняет окно скачивания вместо показа картинки в браузере.

Пользователь подтвердил, что скачанное изображение совпадает с его фото из СДО.
На одном аккаунте подтверждены наличие ссылки, доступность скачивания в браузерном
контексте и визуальное совпадение. Не установлены backend происхождения файла,
наличие фото у всех пользователей, отсутствие требования cookies и пригодность
фото для выбранной ML-модели.

Ссылка временная и чувствительная: её нельзя логировать, помещать в Kafka,
возвращать внешним клиентам или сохранять как постоянный адрес эталона.
Для следующего получения нужна актуальная `photoUrl` из свежего профиля;
нельзя вручную менять срок или пересобирать подписанные параметры.

## 6. Статус реализации на 17 декабря 2026 года

Серверный поток реализован в Java Integration и подключён к Identity.
Синтетический HTTP-стенд проверяет MFA с перезапуском JVM, вход без MFA,
стабильный UUID и зашифрованную привязку внешней сессии.
Команды ручного HTTPS-прогона приведены в PULSE_AUTH.md.

### Что ещё не подтверждено на настоящем аккаунте

- Реальный серверный login/MFA flow в Integration и получение собственной сессии Pulse.
- Ответ GetMeInfo при отсутствии/истечении сессии из нашего HTTP-клиента.
- Обязательные metadata, callback формы и MFA-варианты на разрешённом тестовом контуре.
- Возможность refresh сессии и соответствующий подтверждённый протокол.
- Долгосрочная гарантия стабильности account ID и связь с OIDC `sub`.
- Условия подключения стороннего приложения и допустимый процесс получения фото.
- Реальные источники расписания/reconciliation и фактическая отметка в Pulse.
- Настоящий PAD, пригодность эталона и допуск реальной биометрии.

Наличие working browser session и доступного фото не означает, что эти пункты
автоматически выполнены. Подробный исходный SSO spike находится в PULSE_AUTH.md;
его прежняя запись «метод профиля не найден» теперь уточнена настоящим документом.

## 7. План реализации авторизации

### Этап A. Аудит существующего кода и контрактов

Проверить текущую рабочую копию, включая пользовательские изменения и BACKEND_STATUS.md.
Не откатывать и не переписывать уже реализованные renewal, batch, cleanup, TLS,
reconciliation и прочие независимые функции.

Основные точки расширения:

- Integration: `CredentialLoginUseCase`, `MockCredentialLoginService`,
  `UniversityIdentityGrpcController`, `CredentialLoginAttemptRepository`,
  `ExternalSessionRepository`, `SessionCipher`, `EnrollmentPhotoGrpcController`;
- Identity: `CredentialMireaLoginService`, `UniversityIdentityGrpcAdapter`,
  external-account linking, local session, account consent и browser binding;
- shared: `university_identity_service.proto`, `enrollment_photo_service.proto`;
- Pulse transport: существующие HTTP, gRPC-Web framing и protobuf utilities;
- Biometric: текущий consent/source gate, enrollment/renewal и Identity assertions.

Сейчас `CredentialLoginUseCase.LoginResult` использует boolean, а proto уже имеет
несколько статусов; source в соответствующих proto пока MOCK-only. Внешняя сессия
хранит плоский `Map<String,String>`, который не подходит для сохранения полного
SSO cookie jar между шагами. Перед изменениями перепроверить актуальный код.

**Проверка этапа:** baseline tests, карта изменяемых классов, явные зависимости и
описание уже имеющихся механизмов шифрования, TLS, попыток и очистки.

### Этап B. Read-only Pulse profile client

1. Добавить wire-совместимый protobuf upstream-контракт по таблицам выше. Не смешивать
   его с внутренним API UniBio; номера и wrapper-типы сохранить. Не добавлять пакет
   с конфликтующим именем в общий generated Java namespace.
2. Использовать фиксированный endpoint GetMeInfo. Серверные `appUrl`/`logourUrl`
   задаются разрешённой конфигурацией Pulse, а не телом браузерного запроса.
3. Отправлять binary gRPC-Web с ограниченными размерами, deadlines и TLS-проверкой.
   Переиспользовать существующий codec, доработав его, если он недостаточно строг.
4. Проверять HTTP, Content-Type, framing, длины и итоговый gRPC status. Отсутствие
   явного успешного status, HTML, неподдерживаемое сжатие, обрезанные сообщения,
   `notAuthorized`, пустой user/userId — не успешный вход. Unknown protobuf fields
   должны обрабатываться совместимо, без выхода за лимиты.
5. Преобразовать ответ в минимальную внутреннюю модель. Не сохранять целиком claims
   и userPreferences. Непустой userId обязателен; UUID-ограничение вводить только
   как явно зафиксированную политику текущего подтверждённого контракта.
6. Добавить локальный HTTP-стенд с synthetic protobuf fixtures. Настоящие ответы
   пользователя, UUID, email и подписанные ссылки в fixtures не копировать.

**Проверка этапа:** authorized/notAuthorized, HTTP 200 с gRPC error, отсутствующий
status, malformed/truncated response, пустой ID, unknown fields и timeout.

### Этап C. Серверный Pulse login transport

1. Начинать с фиксированного `https://pulse.mirea.ru/api/auth/login` с разрешённым
   Pulse redirect. Ранее начальный GET возвращал 302 на SSO с `client_id=attendance-app`
   и `request_uri`. Актуальность проверить перед реализацией.
2. PAR, PKCE и обмен кода, принадлежащие Pulse, не присваивать UniBio. Не реализовывать
   неподтверждённый прямой token exchange с чужим client_id и UniBio callback.
3. На каждую попытку — изолированный cookie jar с name/value/domain/path/hostOnly,
   secure и expiry; сохранять cookies корреляции и chunked auth cookies. Не смешивать
   их между попытками и не пересылать SSO cookies всем хостам как плоскую строку.
4. Вручную обрабатывать ограниченное количество redirects. Разрешать только
   подтверждённые HTTPS hosts/ports/paths, запрещать произвольные назначения,
   userinfo и передачу credentials через непроверенные 307/308 redirects.
5. Формы разбирать HTML parser, без выполнения upstream JavaScript. Action URL,
   hidden fields и protocol state должны принадлежать текущему разрешённому flow.
6. Сохранять и проверять доступную корреляцию между попыткой, cookie jar, формой и
   callback. Для Pulse-owned state/nonce сохранять протокольные значения без подмены;
   проверку непрозрачной внутренней корреляции Pulse не объявлять собственной
   криптографической проверкой ID token без соответствующих данных.
7. Завершать подтверждённый callback, включая form POST, если он используется.
   Возвращённая HTML-страница или просто появившаяся cookie ещё не означают успех:
   после callback обязательно получить authorized профиль через GetMeInfo.

**Проверка этапа:** независимые попытки, cookie scope/chunks/expiry, redirect loop,
чужой host, подмена callback, 307/308, неверная корреляция и отсутствие authorized профиля.

### Этап D. MFA, continuation и состояния входа

1. Добавить явные состояния `CHALLENGE_REQUIRED`, `REQUIRED_ACTION`, `AUTHENTICATED`,
   `FAILED`; не сводить весь реальный flow к mock boolean.
2. Пароль и OTP существуют только в текущем REST/RPC/HTTP вызове. Их нельзя сохранять
   в БД, outbox, broker, telemetry, exception details или request-body logs.
3. Continuation хранить в Integration зашифрованным: cookie jar, разрешённый action,
   hidden fields и необходимый protocol context. В браузер — только непрозрачный
   reference, связанный с login attempt и browser binding.
4. Переиспользовать TTL, счётчики отказов, rate limits, DB locking и cleanup.
   Повторное MFA не продлевает попытку бесконечно; ошибки должны расходовать лимит
   даже при rollback ошибочного RPC. После успеха повтор не создаёт новый аккаунт.
5. OTP и повторный challenge обрабатывать по реально поддерживаемой форме upstream;
   не переносить слепо все предположения mock-кода. Не bypass MFA, CAPTCHA, required
   actions и настройку аккаунта. Неподдерживаемый сценарий — явный REQUIRED_ACTION.
6. Не ставить `mfaVerifiedAt=now` просто из факта authorized/GetMeInfo. Для renewal
   требуется подтверждённое подходящее событие MFA/step-up; SSO reuse может дать
   обычный вход без свежего MFA. `auth_time` отдельно не доказывает метод аутентификации.

**Проверка этапа:** неверный OTP, expiry, повторный challenge, рестарт сервиса,
конкурентное подтверждение, исчерпание лимита, required action, CSRF и log redaction.

### Этап E. Verified identity и привязка внешней сессии

После authorized GetMeInfo формировать verified identity по фиксированному Pulse
namespace и `userId`, полученному сервером по текущей сессии. Не принимать userId,
issuer, source или photo URL из браузерного payload как доказательство личности.

Предлагаемый устойчивый handshake:

1. Integration сохраняет зашифрованную pending session и verified tuple,
   связывает их с login attempt/browser binding и возвращает Identity короткий
   одноразовый reference. Университетские cookies/tokens остаются в Integration.
2. Identity устойчиво находит/создаёт локальный UUID по verified tuple и сохраняет
   pending login. На этом шаге новая локальная сессия ещё не активна.
3. Приватный idempotent BindExternalSession связывает reference с локальным UUID
   от доверенного Identity caller. Integration проверяет attempt, TTL, binding,
   tuple и отсутствие связывания с другим UUID. Точный повтор возвращает receipt
   уже выполненной привязки, не выполняя второе связывание.
4. Только после подтверждения Identity активирует/ротирует локальную сессию,
   связывает account consent и выдаёт browser cookie UniBio.

Точная реализация должна учитывать имеющиеся транзакционные границы. Не пытаться
объявить операции двух БД атомарными и не удерживать длинную DB transaction во время
внешнего SSO. Нужны durable состояния, компенсация/expiry и восстановление после
падения или потери ответа каждого шага. Привязанную сессию не перезаписывать
старым login/cleanup/logout: использовать согласованное session binding/version.

Добавить отдельные реальные source в внутренних контрактах без перенумерации
старых protobuf fields/enums. Не включать реальный режим простой заменой MOCK
везде и не объединять реальные external links с mock-записями.

**Проверка этапа:** тот же Pulse ID → тот же UUID, другой ID → другой UUID,
mock/real separation, конфликт reference/UUID, повтор bind после потери ответа,
crash между шагами, подмена browser binding и отсутствие активной local session
при незавершённой привязке.

### Этап F. Использование внешней сессии после входа

- Принимать внешнюю сессию только после completed bind и проверки текущей связи
  локального UUID, Pulse userId и session binding/version.
- Перед read-only или mutation операцией учитывать expiry. `notAuthorized`/отказ
  upstream переводить в требование повторного входа, а не успех.
- Refresh реализовать только по подтверждённому протоколу. Не обещать refresh token,
  если серверный Pulse flow возвращает только cookie session.
- Не повторять attendance mutation после переавторизации с прежним grant.
  UNKNOWN/reconciliation и запрет blind retry должны остаться в силе.
- Локальный logout должен отзывать local session; очистку соответствующей внешней
  сессии реализовать без удаления более новой сессии пользователя. Университетский
  remote logout вызывать только при подтверждённой семантике и разрешённом URL.
- Секреты и continuation по expiry удалять существующим механизмом bounded cleanup;
  anti-repeat receipts и нужный аудит удерживать согласно политике.

**Проверка этапа:** истечение внешней сессии, отказ refresh, повторный вход,
гонка old logout/new login, сохранение UNKNOWN и отсутствие повторной отметки.

## 8. План использования полученных данных

### 8.1. Какие данные и где нужны

| Данные | Использование | Хранение / ограничения |
| --- | --- | --- |
| Pulse namespace + `userId` | External account link → локальный UUID | Минимальная проверенная связь в Identity; связь с внешней сессией в Integration |
| Имя/фамилия | Отображаемое имя при необходимости | Минимальный профиль; не ключ и не доказательство личности |
| Email | Только если есть конкретная продуктовая необходимость | Не использовать как subject и не сохранять автоматически «на будущее» |
| Role/feature flags | Только явно согласованный mapping разрешений | Не копировать в локальные административные роли |
| `auth_time`, сведения MFA | Политика свежей аутентификации после проверки семантики | Не считать достаточным доказательством MFA без подтверждения метода |
| `jti`, `sid` | Технический контекст upstream | Не ключ аккаунта, не metric labels, не обычные logs |
| Cookies/tokens | Серверные обращения к Pulse | Только зашифрованный Integration storage, без выдачи в браузер/Identity |
| `photoUrl` | Однократное получение фото после разрешения enrollment | Короткое время в памяти; не постоянное поле профиля и не событие Kafka |
| Изображение | Извлечение кандидата Biometric/Engine | Ограниченный memory buffer; дальнейшее хранение только по политике и в зашифрованном виде |
| `userPreferences` | Настройки самого Pulse | Для текущего UniBio login/enrollment не нужны |
| `loginUrl` / `logoutUrl` | Продолжение допустимого университетского протокола | Серверная allowlist; не произвольный redirect из браузера |

### 8.2. Реальное получение фото

1. Запрос инициирует Biometric после проверки согласия и текущей идентичности.
   Browser не передаёт произвольный URL/target user ID.
2. Integration проверяет authorized internal caller, локальную привязку и
   предусмотренное доверенное доказательство цели/разрешения от владельца consent.
   Политикой согласия владеет Biometric; чужую БД Integration не читает и клиентскому
   `accepted=true` не доверяет.
3. Получить актуальный GetMeInfo с внешней сессией именно этого пользователя и
   сверить возвращённый userId с сохранённой привязкой. При несовпадении не скачивать фото.
4. Проверить `photoUrl`: HTTPS, подтверждённый host/port, допустимый path и отсутствие
   userinfo/fragment/опасной нормализации. Для текущего наблюдаемого `/s3/b-photos/<ID>`
   проверять соответствие ID владельцу. Не угадывать URL по чужим UUID.
5. Не следовать произвольным redirects и не отправлять SSO cookie jar/Authorization
   другим хостам. Не менять signed query или параметры срока. Нужность cookies для
   download проверить отдельно; браузерное скачивание не доказывает доступ без cookies.
6. Использовать streaming size limit, deadline, проверку media type/сигнатуры и
   ограничений изображения. HTML error, expiry, отсутствие фото, oversized body
   и непригодное изображение должны давать явный отказ.
7. Передать bytes только в защищённый Biometric Plane через текущий private photo
   contract, добавив реальный source. Не публиковать URL/фото в Identity, Attendance,
   Kafka, audit, tracing, обычные logs или frontend API.
8. Не сохранять исходную фотографию на диск без отдельной необходимости и политики.
   Истёкшую ссылку обновлять через профиль в пределах deadline, без бесконечных retries.

**Проверка этапа:** чужой subject, отсутствующее/отозванное согласие, другой host,
подмена path, redirect, expiry, HTML вместо JPEG, превышение лимитов и log redaction.

### 8.3. Активация настоящего биометрического профиля

Наличие реального входа и скачанного фото не разрешает реальный grant автоматически.
Нужны действующий допустимый процесс consent, разрешённый источник, quality check
эталона, fresh capture, настоящий PAD и корректно откалиброванное сравнение 1:1.
Смена версии должна проходить существующий renewal flow и отзывать старые grants.

Не использовать synthetic consent, synthetic PAD PASS или mock threshold для реальных
лиц. Не менять source на MOCK ради обхода gate. Пока реальный PAD и допуск не готовы,
реальный login может работать отдельно, а реальный enrollment/dispatch остаётся
закрытым с понятной причиной. Проверка авторизации не должна вызывать отметку посещаемости.

## 9. Последовательность проверок и критерии готовности

1. Baseline mock tests и существующий E2E остаются рабочими.
2. Локальный HTTP-стенд воспроизводит SSO, MFA, callback и binary GetMeInfo без
   университетских credentials, лиц и запросов к настоящему Pulse.
3. PostgreSQL-тесты подтверждают continuation/bind/expiry/одноразовость и гонки.
   Использовать уже имеющийся в проекте способ запуска PostgreSQL/Testcontainers.
4. Контракты/OpenAPI/protobuf, CSRF, TLS-настройки, cleanup и secret redaction проверены.
5. На разрешённом тестовом аккаунте отдельно проверены server login/MFA,
   authorized GetMeInfo, тот же account ID после повторного входа и local logout.
6. Реальное скачивание фото проверяется отдельно при допустимом процессе consent;
   оно не активирует шаблон само по себе и не означает проверенную отметку Pulse.
7. В README и BACKEND_STATUS.md разделены implemented, tested locally,
   tested on upstream и blocked. Отсутствие аккаунта/подключения/PAD — конкретный
   внешний блокер, а не основание объявить непроверенный реальный сценарий готовым.

В проект не добавляются реальные cookies, account IDs, ответы профиля, фотографии
и signed URLs из переписки. Для контрактов достаточно восстановленной схемы и
полностью синтетических fixtures. Пароль и OTP вводятся пользователем только через
допустимый интерфейс тестирования, не через чат, git или логи.
