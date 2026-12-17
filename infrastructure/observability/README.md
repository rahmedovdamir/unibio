# Наблюдаемость mock-стенда

Четыре Java-сервиса опционально экспортируют HTTP spans и бизнес-метрики по OTLP/HTTP.
По умолчанию сеть для телеметрии выключена. Настройки: UNIBIO_TELEMETRY_ENABLED,
UNIBIO_TRACE_SAMPLE (доля 0..1), UNIBIO_OTLP_TRACES_URL и UNIBIO_OTLP_METRICS_URL —
приватные endpoints /v1/traces и /v1/metrics вашего коллектора. В Compose
используйте доступные из контейнеров адреса; loopback относится к самому контейнеру.
Не направляйте чувствительные данные на внешние коллекторы.

Назначение бизнес-измерений: подтверждения и неопределённые исходы Attendance,
сверка UNKNOWN, успех renewal после commit, работа batch и доставка outbox. Метки
исходов фиксированные, без QR, user ID, scores и секретов. Cookie, payload, фактический URL с параметрами пути и исходные SQL-ошибки
не экспортируются в добавленных spans. HTTP-трассы используют шаблоны маршрутов. Экспорт логов выключен. Единственная
связанная gRPC граница — Integration → Biometric `AuthorizeDispatch`. Клиентский
и серверный span разделяют trace ID и сохраняют связь parent/child. Передаётся
только одиночный валидный W3C `traceparent` после service-auth на приёмнике.
`tracestate`, baggage, тела, секреты и детали ошибок не записываются;
невалидный, повторяющийся или отсутствующий заголовок не ломает RPC.
Для проверки с локальным OTLP-приёмником:
`python3 tools/mock_e2e.py --engine-mtls --verification-mtls --dispatch-trace`.
Остальные gRPC-каналы, Kafka и Python Engine не охвачены propagation.
Открывать Actuator на внешнем proxy не надо.

В opt-in Kafka контуре дополнительно экспортируются размеры due/expired-lease/dead
outbox (снимок через 15 секунд, максимум 10 001 на состояние), исходы DLQ,
ошибки чтения gauge и dead/retry/sent. Это очередь приложения, не broker consumer lag.
Диагностика не несёт identifiers или payloads; тест проверяет локальный meter.
Условия предупреждений сохранены, фактическое срабатывание в Prometheus не проверялось.

Коллектор можно связать с приватным Prometheus, который применяет alerts.yml,
а unibio-dashboard.json импортировать в Grafana для выбранного Prometheus datasource.
Пороги стартовые для тестового контура. Dashboard/alerts не развернуты автоматически.
Smoke-тест ObservabilityExportTests использует отдельный loopback HTTP receiver
и проверяет настоящую передачу spans и метрик без внешнего коллектора.
