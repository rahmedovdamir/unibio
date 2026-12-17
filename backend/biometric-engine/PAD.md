# CPU PAD для локального MVP

Выбрана MiniFASNetV2 в ONNX. Runtime использует существующий OpenCV DNN на CPU,
без PyTorch, CUDA и дополнительного inference-сервера. Весовой файл занимает
1 743 581 байт. Источник и SHA-256 закреплены в `src/unibio_engine/pad-model.json`.
Лицензия Apache-2.0 сохранена в `PAD_LICENSE.txt`.

Загрузка и запуск

```sh
python tools/download_models.py --pad
ENGINE_PROVIDER=opencv ENGINE_PAD_PROVIDER=minifasnet ENGINE_WORKERS=1 unibio-engine
```

Сохраняются YuNet и SFace. PAD получает BGR crop масштаба 2.7 размером 80×80,
значения пикселей 0..255. Live — класс 1 после softmax. Проверяются три кадра,
одно лицо, качество и конечность чисел. Неуверенный ответ возвращает INCONCLUSIVE.

Предварительные локальные пороги PAD — 0.9 для PASS на всех кадрах и 0.1 для FAIL
хотя бы на одном кадре. Между ними — INCONCLUSIVE. SFace в локальном режиме
сравнивается с порогом 0.5. Это настройки прототипа, отдельная калибровка остаётся
необходимой для оценки ошибок на целевой камере и данных.

Локальная проверка отдельного графа на процедурном входе показала p50 1.12 мс,
p95 1.19 мс за 100 запусков. Это измерение на компьютере разработки.
Открытые примеры автора `image_T1`, `image_F1`, `image_F2` дали live scores
1.0000, 0.0036 и 0.0041. Все прошли базовую проверку качества YuNet.
Три демонстрационных изображения не образуют независимую оценочную выборку.

Для PULSE enrollment локальный запуск явно включает
`BIOMETRIC_PULSE_LOCAL_TEST_ENABLED=true`. Шаблоны сохраняют источник LOCAL_TEST.
Они не допускаются существующим VerificationService к внешнему dispatch.
В `docker-compose.pulse.yaml` запись Attendance дополнительно запрещена
`ATTENDANCE_READ_ONLY=true` на HTTP-уровне и в бизнес-логике.

Источники

- https://github.com/yakhyo/face-anti-spoofing
- https://github.com/minivision-ai/Silent-Face-Anti-Spoofing
