-- Результат тестовой внешней операции остаётся доступен, даже если локальная запись DISPATCHING не завершилась.
CREATE TABLE mock_attendance_receipts (
    operation_id UUID PRIMARY KEY REFERENCES upstream_operations (attempt_id),
    user_id UUID NOT NULL,
    request_digest VARCHAR(43) NOT NULL,
    receipt VARCHAR(512) NOT NULL
);
