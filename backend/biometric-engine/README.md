# Biometric Engine

### Взаимный TLS тестового Engine

`python3 tools/mock_e2e.py --engine-mtls` из корня поднимает локальный стенд,
отдельный CA, server/client сертификаты и тот же синтетический сценарий.
Engine мандатно проверяет CA сертификата клиента и URI SAN
spiffe://unibio.mock/biometric-service, отдельно продолжая проверку service JWT.
Java сверяет CA и DNS/IP имя Engine по SAN, без переназначения authority.
Для standalone Engine `ENGINE_MTLS_REQUIRED=true` требует три абсолютных пути:
`ENGINE_MTLS_CA`, `ENGINE_MTLS_CERT` и `ENGINE_MTLS_KEY`. Для healthcheck дополнительно
нужны probe CA/CRT/KEY (переменные `ENGINE_MTLS_PROBE_CA/CERT/KEY`); сертификат probe
с собственным URI SAN может вызывать только GetModelInfo. Java принимает такие же
пути через `BIOMETRIC_ENGINE_MTLS_{CA,CERT,KEY}`, с `BIOMETRIC_ENGINE_MTLS_REQUIRED=true`.
Ключи готовит `python3 tools/dev_engine_mtls.py <новый каталог>`; не добавляйте их в Git.
Verification Service документирует отдельную mTLS границу Attendance/Integration → Biometric. Остальные каналы не перешли на production PKI.

### Измерение вычислительных блоков на CPU

Из каталога Engine: `.venv/bin/python tools/benchmark_inference.py --models models --iterations 50`.
Скрипт сверяет хеши моделей, использует процедурные массивы без реальных лиц и
раздельно измеряет настоящий вызов YuNet на отрицательном примере и вызов
SFace feature на числовом массиве 112×112 (без align). Есть одиночный и
конкурентный режим общей блокировки, p50/p95/p99, throughput, ошибки/отказы и peak RSS.
Это не end-to-end enrollment, сравнение лиц, оценка точности, нагрузка очереди
Kafka или PAD. В рабочем контуре реальная биометрия остаётся закрытой.

### Офлайн-оценка качества по scores

`python tools/evaluate_scores.py scores.csv --face-fmr 0.01 --pad-apcer 0.01
--model-version <version> --pad-version <version> --data-purpose approved-evaluation`
работает только с локальной CSV, без сети, кадров и embeddings. Поля в порядке:

```csv
split,task,label,sample_id,subject_ids,species,score
```

Две части: calibration и evaluation, без пересечения псевдонимов субъектов.
Для face классы genuine/impostor (для impostor два псевдонима через точку с запятой),
для pad — bona_fide/attack (для attack обязателен species). Один score в [-1, 1],
где больший означает совпадение/bona fide; пустое значение — неответ и отказ.
Пороги выбираются до оценки, на calibration; для PAD ограничение применяется
к каждому представленному виду отдельно. Отчёт содержит числители, знаменатели,
долю ошибок, число неответов и SHA-256 исходной таблицы. Метрики с неответами
интерпретируются как политика fail-closed этого инструмента. Ориентиры:
[NIST FRTE 1:1](https://pages.nist.gov/frvt/html/frvt11.html)
и [NIST PAD evaluation](https://pages.nist.gov/frvt/api/FRVT_pad_api_v1.1.pdf#page=6).
Одинаковые псевдонимы должны обозначать одного человека; скрипт не может
подтвердить разбиение, согласие и лицензию вместо владельца набора.
Подготовьте версии, источник, лицензии и ограничения перед оценкой.
Результаты fixtures не подтверждают настоящий PAD, а запуск инструмента не
разблокирует production. Разрешённых данных и настоящего PAD пока нет.

Stateless Python 3.12 gRPC-сервис вычислений внутри Biometric Plane. Основной провайдер —
**OpenCV + YuNet + SFace на CPU**; CUDA, видеокарта и отдельный ONNX Runtime не требуются.
Сервис не владеет пользователями, согласиями, шаблонами в БД, challenges или grants.

## Что реализовано

- `Extract`: PNG/JPEG → EXIF orientation → RGB/BGR → YuNet → одно пригодное лицо →
  SFace `alignCrop` → embedding → L2 normalization.
- `Compare`: cosine similarity только совместимых версий и источников; решение по порогу
  остаётся в Java Biometric Service. Порог из демонстрации OpenCV не копируется в бизнес-логику.
- `EvaluatePresentation`: отдельный технический результат. **Для OpenCV всегда INCONCLUSIVE**:
  YuNet/SFace не выполняют PAD. Пропускать обязательный PAD при регистрации/отметке нельзя.
- `GetModelInfo`: readiness после загрузки/прогрева, версии, размерность, источник,
  наличие PAD, лимиты запросов.
- JWT service identity, deadline до 30 с, ограниченная параллельность, отказ при перегрузке,
  лимиты сообщения, изображения, пикселей и числа кадров.
- Без записи изображений/векторов/токенов в логи или постоянное хранилище.

## Установка и запуск

Из каталога `backend/biometric-engine` с установленным `uv`:

```bash
uv sync --locked --no-install-project --group codegen
uv run --no-sync python tools/generate_proto.py
uv sync --locked --group codegen
uv run --no-sync python tools/download_models.py
```

Весов в Git нет. Команда загружает только два файла из OpenCV Zoo, проверяет их размер и
SHA-256 из `src/unibio_engine/opencv-model.json`; повреждённые или другие веса не принимаются.
При запуске checksum проверяется повторно. Во время обычной работы Engine ничего не скачивает.

```bash
export ENGINE_SERVICE_IDENTITY_SIGNING_KEY='<отдельный Base64-ключ не короче 32 байт>'
ENGINE_BIND_ADDRESS=127.0.0.1:9092 uv run --no-sync unibio-engine
```

Для локального стенда dummy-ключ есть в корневом `.env.example`. `ENGINE_MODEL_DIR` по умолчанию
`models`, `ENGINE_PROVIDER=opencv`, `ENGINE_WORKERS=2`. Без весов OpenCV-провайдер не запускается;
автоматического переключения на synthetic нет.

Контейнер из корня репозитория после загрузки весов:

```bash
docker compose --profile biometric up --build biometric-engine
```

Контейнер non-root, с read-only FS и read-only mount весов, без host ports, в отдельной
`internal` сети. Веса читаются пользователем `10001`; download tool устанавливает для них
права `0644`. Runtime не имеет доступа к публичной сети. Healthcheck вызывает защищённый
`GetModelInfo` через loopback. `ENGINE_PROVIDER=synthetic` позволяет запустить только тестовый
провайдер без ONNX-файлов.

## Модели и качество

| Компонент | Зафиксированный артефакт | Назначение |
|---|---|---|
| YuNet | `face_detection_yunet_2023mar.onnx`, MIT | Детекция лица и пяти ключевых точек |
| SFace | `face_recognition_sface_2021dec.onnx`, Apache-2.0 | Вектор 128 float32 |
| PAD | Не подключён | Всегда `INCONCLUSIVE` у OpenCV-провайдера |

Источник, ссылки на лицензии, SHA-256, preprocessing и технические quality thresholds
записаны в manifest; его JSON Schema — `../../contracts/models/engine-manifest.schema.json`.
Веса весят суммарно около 37 MiB. При передаче/распространении весов сохраняйте их лицензии:
[YuNet MIT](https://github.com/opencv/opencv_zoo/blob/main/models/face_detection_yunet/LICENSE),
[SFace Apache-2.0](https://github.com/opencv/opencv_zoo/blob/main/models/face_recognition_sface/LICENSE).

Quality gate проверяет число лиц, минимальный размер, резкость, освещение и наклон линии глаз.
Детекция ограничена стороной 640 px, CPU threads — 1. Общие detector/recognizer защищены
mutex: mutable OpenCV instances не используются конкурентно. Число принятых RPC ограничено
workers; бесконечной очереди нет. Числа в quality policy — начальные инженерные значения,
`calibrated=false`; полная оценка позы, FMR/FNMR и настройка на независимом наборе ещё нужны.
Задержка и пропускная способность для пользовательских кадров пока не измерены.

## Изоляция тестового контура

OpenCV возвращает `source=LOCAL_TEST`, synthetic — `source=MOCK`. Это разные источники и
версии: смешивание в `Compare` отклоняется. Production/approved source в контракте отсутствует;
`ENGINE_MODE` поддерживает только изолированный `mock` контур. Локальный gRPC plaintext и
HMAC-ключи не предназначены для реального контура. Для него нужны согласованный провайдер,
PAD, mTLS и ключи среды.

Synthetic-провайдер принимает только программно сгенерированные геометрические PNG fixtures,
возвращает 512-мерные тестовые векторы и проверяет последовательность трёх известных fixtures.
Это не распознавание лиц и не настоящий PAD. Произвольные изображения не дают шаблон;
неизвестные кадры дают `INCONCLUSIVE`. OpenCV-провайдер не принимает synthetic PASS за PAD.

Связывание capture с пользователем, сессией, enrollment/operation, TTL и одноразовость
challenge реализует будущий Biometric Service. `challenge_context` в Engine не доказывает
свежесть браузерной камеры. Никаких пользовательских разрешений Engine не выдаёт.

## gRPC contract

`../shared/src/main/proto/com/unibio/engine/v1/biometric_engine.proto`; Python-код генерируется
в `src/com/` и не коммитится. Java stubs генерируют существующие Maven-сервисы.

Каждый вызов, включая readiness, требует `authorization: Bearer <JWT HS256>`:
`iss=unibio-internal`, `aud=biometric-engine-mock`, `sub=biometric-service`, обязательные
integer `iat`, `exp`, TTL ≤ 60 с. Используется отдельный Engine signing key.
Неверная подпись/истечение — UNAUTHENTICATED, другой сервис — PERMISSION_DENIED.

- Входящее protobuf-сообщение: ≤ 5 MiB, изображение: ≤ 1 MiB, ≤ 2048 px на сторону и 4 MP.
- До 5 кадров, только RGB PNG/JPEG; анимация и неподдерживаемые форматы отклоняются.
- Вектор имеет размерность выбранной модели, конечные значения и ненулевую норму.
- Некорректный ввод — INVALID_ARGUMENT; другая модель/источник — FAILED_PRECONDITION;
  перегрузка — RESOURCE_EXHAUSTED; вычислительный сбой — INTERNAL без входных данных.

## Проверки

```bash
uv run --no-sync python -m pytest -q
ENGINE_TEST_MODEL_DIR=models uv run --no-sync python -m pytest -q
uv run --no-sync ruff check src/unibio_engine tests tools
uv run --no-sync ruff format --check src/unibio_engine tests tools
```

Первый запуск использует synthetic/fake adapters и не требует весов. Второй дополнительно
загружает настоящие ONNX-модели локально, прогревает detector/recognizer на CPU и проверяет
отказ на синтетическом кадре без лица. Реальные фотографии для тестов не скачиваются.
Точность распознавания лиц и PAD этими тестами не подтверждается.

Для обновления Docker lock exports после изменения зависимостей:

```bash
uv export --locked --no-dev --no-emit-project --format requirements-txt --output-file requirements.lock
uv export --locked --only-group codegen --no-emit-project --format requirements-txt --output-file codegen-requirements.lock
```

Docker устанавливает зависимости с `--require-hashes` и генерирует protobuf на этапе сборки.
Базовый образ закреплён на Python 3.12.16, Python-зависимости — в `uv.lock` и lock exports.

Основа API моделей: [OpenCV DNN face detection/recognition](https://docs.opencv.org/4.x/d0/dd4/tutorial_dnn_face.html),
[YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet),
[SFace](https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface).
