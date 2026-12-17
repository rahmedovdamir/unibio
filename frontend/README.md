# UniBio frontend

Рабочий интерфейс на React + Vite, только на существующих REST-контрактах. Белая
деловая тема, локальная навигация, сроки и состояния берутся из backend. Учтены
клавиатура, focus, уменьшение движения и ширина от 360 px.

[Структура папок и границы модулей](docs/STRUCTURE.md).

## Запуск тестового стенда

Нужны Node.js 22.12+/24 и Java 21 / Python для backend. Установите зависимости фронтенда
через `cd frontend && npm ci --ignore-scripts`. Из корня репозитория:

```sh
# Один раз, если infrastructure/https/dev-certs ещё не существует:
sh tools/local_tls.sh

ENGINE_PROVIDER=synthetic docker compose --env-file .env.example \
  -f docker-compose.yaml -f docker-compose.https.yaml \
  --profile biometric up --build
```

Откройте `https://localhost:8443` в доверяющем вашему **тестовому** CA браузерном
профиле. Nginx публикует один loopback origin для SPA и `/api/v1`, без host-портов
внутренних gRPC и БД. Ошибки неизвестных API не превращаются в HTML. Не выключайте
проверку TLS, Secure cookie или CSRF. Скрипт CA не меняет системное доверие.

Для разработки с локальными Java HTTP-портами Identity 8081, Biometric 8083,
Attendance 8084 (все в MOCK) и выпущенным тестовым сертификатом:

```sh
cd frontend
npm run dev
# https://localhost:5173 — относительные API проксируются на loopback backend.
```

`npm run build:mock` собирает отдельный тестовый вариант для HTTPS loopback.
`npm run build` собирает рабочий интерфейс с формой Pulse. Синтетические credentials
и кадры в production bundle не включаются. Реальный вход требует Identity и
Integration с `MIREA_AUTH_MODE=pulse`. Настройка HTTPS proxy описана ниже.

## Сценарии и ограничения

- Вход Pulse с ручным вводом credentials/MFA и отдельный MOCK с fixtures.
  Account consent, локальная HttpOnly-сессия, expired/required action и logout.
- Профиль: запрос актуального consent, регистрация, самостоятельный renewal
  с проверкой ожидаемой версии и недавнего MFA на сервере. До результата capture
  профиля не считаем активным. После перезагрузки в URL остаётся только UUID
  операции, а не одноразовое подтверждение; можно читать реальный статус данного
  enrollment. Захват продлевается только имеющимся server workflow, не таймером.
- Камера спрашивается по действию и без микрофона. Сканер использует native
  BarcodeDetector, где доступно, иначе jsQR, с инертным вводом тестового QR
  как запасным вариантом. Для биометрии доступен локальный предпросмотр,
  но на сервер идут только встроенные процедурные MOCK кадры, уполномоченные
  тестовым Engine. Нет загрузки фото или передачи кадров реальной камеры.
- Посещаемость: один key и точный исходный QR для логической попытки. В случае
  потери ответа confirm клиент после таймаута переходит на read-only статус
  известного ID. UNKNOWN не выдаётся за успех и не создаёт новую запись.
  Приложение не восстанавливает QR и grants из браузерного storage.
- Расписание: даты дня/недели, московская зона, отдельные loading/empty/error.
  Реальная история/статистика и список старых незавершённых попыток не
  отображаются, потому что их нет в текущих API.
- Настройки: документы берутся с сервера, отзыв биометрического consent и
  удаление профиля идут только после явного подтверждения. HTTP 202 сам по себе
  не считается завершённым удалением. Даты квитанции отображаются, если сервер
  их вернул; отдельного просмотра/отзыва account receipt API пока нет.
- Пакеты: интерфейс появляется лишь для серверного ADMIN и явного локального
  флага (Compose `BIOMETRIC_BATCH_ENABLED=true`, вручную `UNIBIO_FRONTEND_BATCH=true npm run build:mock`).
  Умеет создать пакет и запросить агрегаты по ID, свежий MFA проверяет backend.
  Нет списка задач, отмены или redrive в UI: сервис не раскрывает оператору ID
  отдельных событий/задач в текущем контракте списка.

## Проверки

```sh
cd frontend
npm run lint
npm test
npm run build -- --outDir dist-production
npm run build:mock
cd ..
# Нужны обе сборки из команд выше, Firefox, NSS certutil,
# результаты Maven verify всех четырёх сервисов и .venv Engine.
python3 tools/frontend_browser_check.py --lose-confirm-response
python3 tools/frontend_browser_check.py --production
```

Браузерный тест запускает настоящий MOCK Java/Python на отдельных loopback
портах и собственный HTTPS proxy с временным CA, добавленным только во
временный Firefox-профиль. При необходимости укажите полный путь к Firefox
в `FIREFOX_BINARY`. Не требуется Docker. На физическую камеру тест не выходит:
использован процедурный QR без реальных данных и контролируемый MediaStream.
Тест задерживает ответ после единственного confirm и моделирует временный
UNKNOWN, а затем читает фактическое серверное подтверждение. Проверяет
точный QR, CSRF, idempotency и отсутствие повторного POST. При доступном Docker
проверяйте Compose + Nginx отдельно; браузерный smoke использует изолированный
тестовый proxy, а не установленный Nginx.

## Вход Pulse и ручная проверка

Рабочий frontend доступен в production-режиме по HTTPS. Источник документа
аккаунта определяет форму входа. Для PULSE пользователь вводит login/password/MFA,
для MOCK fixtures доступны только в явно выбранной mock-сборке.

Для подключения к стенду `tools/pulse_auth_check.py --live` задайте пути,
которые вывел стенд, и запустите в каталоге frontend

```sh
UNIBIO_TLS_DIR=/absolute/path/to/stand/tls \
UNIBIO_IDENTITY_ORIGIN=https://127.0.0.1:8443 \
UNIBIO_IDENTITY_CA=/absolute/path/to/stand/tls/ca.crt \
npm exec -- vite --mode production
```

Frontend публикуется на `https://localhost:5173`, API идёт через same-origin proxy.
Сертификат upstream проверяется локальным CA. Cookie, пароль и MFA не записываются
в localStorage. PULSE разделы биометрии/расписания показывают фактическую готовность
интеграции. Список оставшихся задач обновлён в корневом BACKEND_STATUS.md.

Дополнительный браузерный тест PULSE-кабинета с синтетическими API-ответами

```sh
node tests/browser/pulse.mjs /path/to/isolated/firefox/profile https://localhost:5173
```

## Единый локальный PULSE MVP

`docker-compose.pulse.yaml` накладывается после HTTPS overlay. В нём встроены
отдельные согласия аккаунта и биометрии, включены CPU PAD и локальный enrollment.
Attendance работает только на чтение. Веса PAD загружаются явной командой
`python tools/download_models.py --pad` в каталоге Engine.

Для Vite можно проксировать все API в один HTTPS gateway

```sh
UNIBIO_TLS_DIR=/path/to/frontend/tls \
UNIBIO_API_ORIGIN=https://127.0.0.1:18444 \
UNIBIO_IDENTITY_CA=/path/to/gateway/ca.crt \
npm exec -- vite --mode production
```

Согласие на аккаунт отзывается в «Данные» и завершает локальные сессии.
Биометрическое согласие имеет отдельный отзыв. LOCAL_TEST enrollment использует
предварительные пороги, условия и ограничения описаны в Engine/PAD.md.

Текущий локальный PULSE-контур использует `.env.pulse.local` со случайными ключами.
Файл исключён из Git. Повторный запуск с сохранением PostgreSQL данных

```sh
docker compose -p unibio-pulse --env-file .env.pulse.local \
  -f docker-compose.yaml -f docker-compose.https.yaml -f docker-compose.pulse.yaml \
  --profile biometric up -d --build
```

Основной gateway доступен на `https://localhost:18444`. Vite 5173 может использовать
его через `UNIBIO_API_ORIGIN`. В этом overlay Attendance принудительно read-only.
