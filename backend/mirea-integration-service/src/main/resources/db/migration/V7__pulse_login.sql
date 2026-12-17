CREATE TABLE pulse_login_attempts (
    attempt_hash VARCHAR(64) PRIMARY KEY,
    browser_hash VARCHAR(64) NOT NULL,
    account_hash VARCHAR(64) NOT NULL,
    context_id UUID NOT NULL,
    encrypted_context BYTEA NOT NULL,
    key_ref VARCHAR(128) NOT NULL,
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    lease_id UUID,
    lease_until TIMESTAMP WITH TIME ZONE,
    failures INTEGER NOT NULL DEFAULT 0,
    pending_hash VARCHAR(64) UNIQUE,
    user_id UUID,
    generation BIGINT,
    receipt_id UUID UNIQUE,
    session_expires_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_pulse_login_account ON pulse_login_attempts(account_hash, created_at);
CREATE INDEX idx_pulse_login_expiry ON pulse_login_attempts(expires_at);
CREATE TABLE pulse_binding_owners (
    tuple_hash VARCHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL UNIQUE,
    last_generation BIGINT NOT NULL
);
