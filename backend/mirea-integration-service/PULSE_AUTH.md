# Подключение авторизации МИРЭА

Проверено 16.12.2026. Исследованы публичные страницы и начальный redirect без
учётных данных. Вход, MFA и запросы от имени пользователя не выполнялись.

## Что подтверждено

- `https://pulse.mirea.ru/services` возвращает HTML приложения, а не документацию API.
- [OIDC discovery](https://sso.mirea.ru/realms/mirea/.well-known/openid-configuration)
  доступен; issuer — `https://sso.mirea.ru/realms/mirea`.
- Authorization endpoint: `/realms/mirea/protocol/openid-connect/auth` на SSO.
- Token endpoint: `/realms/mirea/protocol/openid-connect/token` на SSO.
- UserInfo endpoint: `/realms/mirea/protocol/openid-connect/userinfo` на SSO.
- JWKS: `/realms/mirea/protocol/openid-connect/certs` на SSO.
- Discovery объявляет Authorization Code, refresh token, PKCE S256 и PAR.
  Наличие grant в discovery не доказывает, что он разрешён конкретному клиенту.
- Публичный GET
  `https://pulse.mirea.ru/api/auth/login?redirectUri=https%3A%2F%2Fpulse.mirea.ru%2F&rememberMe=False`
  вернул `302` на authorization endpoint с `client_id=attendance-app` и
  `request_uri`. Установлены cookies семейств `.AspNetCore.OpenIdConnect.Nonce`
  и `.AspNetCore.Correlation`. Значения не включены в этот документ.

JavaScript chunk приложения не удалось скачать из-за timeout. Поэтому список
методов API профиля, их схемы и способ получения verified subject не подтверждены.
Прямой обмен кода от имени `attendance-app` для UniBio также не подтверждён.

## Что сообщает сторонний клиент

[pymirea/auth.py](https://github.com/muskhnv/pymirea/blob/main/pymirea/auth.py) и
[pulse_session.py](https://github.com/muskhnv/pymirea/blob/main/pymirea/pulse_session.py)
— неофициальные технические ориентиры, не контракт Pulse.

Текущий основной поток клиента начинает вход через `/api/auth/login` Pulse,
передаёт credentials форме SSO, сохраняет cookies между запросами и MFA,
обрабатывает callback через HTML form POST. По его реализации, PAR, PKCE и обмен
кода принадлежат серверу Pulse. Результат — cookie `Pulse.Auth.Cookie`
(legacy `.AspNetCore.Cookies`, возможны части `C1`, `C2`).

Этот клиент считает получение cookie успешным входом, но его основной Pulse-поток
не возвращает проверенную пару issuer/subject. Этого недостаточно для связывания
университетского аккаунта с пользователем UniBio. Нельзя подставлять логин,
email или неподтверждённый JWT вместо verified subject.

## Сопоставление с проектом

| Участок | Сейчас | Для реального входа |
| --- | --- | --- |
| Identity REST | Credentials/MFA, browser binding, локальная сессия | Сохранить публичную границу, обработать реальные статусы |
| Integration login | `MockCredentialLoginService`; gRPC controller включён только в `mock` | Реальный адаптер и подключение контроллера в выбранном режиме |
| MFA continuation | Хеши references, TTL, лимиты и consumed в БД | Зашифрованные cookies с domain/path/secure/expiry, action URL, hidden fields и состояние callback |
| Идентификатор | Настроенные mock issuer/subject | Проверенный subject из согласованного OIDC или подтверждённого authenticated API |
| Контракты | Только source `MOCK`; результат use case — boolean | Реальный source; явные challenge, authenticated, required action, failure |
| Внешняя сессия | AES-GCM хранилище по UUID, `Map<String,String>` credentials | Изолированное хранение cookie jar и привязка полученной сессии после проверки личности |
| Связывание UUID | Login не сохраняет полученную внешнюю сессию | Одноразовая внутренняя операция привязки к созданному/найденному Identity user |
| Pulse attendance | Потребляет заранее сохранённую сессию | Получать её из завершённого входа; проверить контракт на тестовом аккаунте |
| Истечение сессии | Отметка возвращает `SESSION_EXPIRED` | Повторный вход; refresh — только при реально доступном токене и подтверждённом протоколе |

Переключение `MIREA_INTEGRATION_MODE=pulse` не включает реальную авторизацию.
Оно выбирает адаптер посещаемости, которому уже нужна внешняя сессия.

## Варианты подключения

**Собственный OIDC client UniBio.** При регистрации клиента и callback можно
использовать Authorization Code + PKCE S256, state/nonce и проверку подписи,
issuer, audience и сроков ID token по JWKS. Это даёт verified identity без
разбора HTML SSO. Потребуется согласовать изменение текущего требования
ARCHITECTURE.md о форме credentials внутри UniBio. Вход в UniBio через OIDC
сам по себе не выдаёт сессию Pulse или права на его API: это отдельная интеграция.

**Серверный поток Pulse согласно текущей архитектуре.** Integration начинает
через Pulse, сохраняет cookies корреляции, отправляет данные только разрешённым
SSO action URL, продолжает MFA и передаёт callback обратно Pulse. Протокол
зависит от форм upstream; неизвестные required actions завершаются явным
отказом с предложением закончить настройку аккаунта на сайте МИРЭА.
Для завершения этого варианта нужно подтвердить API verified identity и
возможность использования интерфейса сторонним приложением.

Для Java-адаптера достаточно существующего HTTP-клиента и HTML parser;
отдельный Python-сервис для авторизации сейчас не обоснован.

## Порядок реализации серверного потока

1. Подтвердить authenticated API, который возвращает стабильный subject,
   и условия подключения. Без него не выдавать локальную сессию UniBio.
2. Реализовать HTTP transport с отдельным cookie jar на попытку, allowlist
   HTTPS hosts/paths, ограниченными redirects и timeouts. Не пересылать пароль
   через произвольные 307/308. Callback form разрешать только на проверенный
   адрес Pulse с сохранённой корреляцией. Не выполнять JavaScript из форм.
3. Расширить сохранённую попытку зашифрованным continuation, сохранив текущие
   TTL, лимиты, browser binding и защиту от конкурентного потребления.
   Пароль/OTP не сохранять и не журналировать.
4. Добавить реальные статусы/source в use case, protobuf и Identity mapper.
   Mock и реальные аккаунты/сессии должны оставаться разделены.
5. После verified identity вернуть Identity короткоживущий одноразовый reference
   внешней сессии. Identity находит/создаёт UUID по issuer/subject и вызывает
   внутреннюю идемпотентную привязку reference к этому UUID. Проверять caller,
   subject и повторное потребление; университетские cookies остаются в Integration.
6. Проверить на локальном HTTP-стенде redirects, MFA, callback form POST,
   cookie scope/chunks, истечение, неверную корреляцию, required actions,
   повторное потребление и гонки привязки. Затем отдельно выполнить вход и MFA
   на разрешённом тестовом аккаунте, не вызывая отметку посещаемости.

Получение фото СДО и допуск настоящего пользователя к биометрии остаются
отдельными задачами: существующая biometric boundary принимает только MOCK.
