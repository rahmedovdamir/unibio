ALTER TABLE attendance.attempts ADD COLUMN reconciliation_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE attendance.attempts ADD COLUMN reconciliation_due TIMESTAMP WITH TIME ZONE;
CREATE INDEX idx_attempts_reconciliation ON attendance.attempts (state, reconciliation_due);
CREATE TABLE attendance.reconciliation_audit (
    attempt_id UUID PRIMARY KEY REFERENCES attendance.attempts (id),
    result_state VARCHAR(32) NOT NULL,
    resolved_at TIMESTAMP WITH TIME ZONE NOT NULL
);
