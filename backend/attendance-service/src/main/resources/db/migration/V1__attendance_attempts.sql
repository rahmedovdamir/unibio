CREATE SCHEMA IF NOT EXISTS attendance;
CREATE TABLE attendance.subject_locks (subject_id UUID PRIMARY KEY);
CREATE TABLE attendance.attempts (
    id UUID PRIMARY KEY,
    subject_id UUID NOT NULL,
    session_binding VARCHAR(64) NOT NULL,
    key_hash VARCHAR(64) NOT NULL,
    operation_digest VARCHAR(43) NOT NULL,
    qr_fingerprint VARCHAR(64) NOT NULL,
    state VARCHAR(32) NOT NULL,
    verification_id UUID,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    code VARCHAR(64),
    receipt VARCHAR(512),
    confirmed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (subject_id, key_hash)
);
CREATE INDEX idx_attempts_subject_time ON attendance.attempts (subject_id, created_at);
CREATE INDEX idx_attempts_recovery ON attendance.attempts (state, updated_at);
