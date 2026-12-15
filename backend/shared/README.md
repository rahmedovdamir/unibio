# Shared protobuf contracts

Здесь находятся только protobuf-контракты внутренних API UniBio. Общих доменных моделей, Spring-зависимостей и бизнес-логики в `shared` нет.

## Integration v1

- `com/unibio/integration/v1/attendance_service.proto` — внутренний `UniversityIntegrationService`.
- `com/unibio/integration/v1/attendance.proto` — статусы, источники и результат отметки.

Java-сервисы самостоятельно генерируют stubs через `protobuf-maven-plugin`. Путь к исходникам:

```text
${project.basedir}/../shared/src/main/proto
```

## Правила совместимости

- protobuf package содержит версию: `unibio.integration.v1`;
- новые поля добавляются с новыми номерами;
- номера и имена удалённых полей резервируются через `reserved`;
- существующие номера полей, типы и RPC не меняются;
- `UNSPECIFIED = 0` не используется как успешный доменный результат;
- `dispatch_assertion` и `qr_payload` не попадают в логи;
- сервисная аутентификация передаётся отдельно от пользовательской и будет добавлена в gRPC-адаптер.

