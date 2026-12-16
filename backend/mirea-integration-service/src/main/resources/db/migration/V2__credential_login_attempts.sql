CREATE TABLE credential_login_locks (
    account_hash VARCHAR(64) PRIMARY KEY
);

CREATE TABLE credential_login_attempts (
    reference_hash VARCHAR(64) PRIMARY KEY,
    browser_binding_hash VARCHAR(64) NOT NULL,
    account_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0,
    consumed BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX idx_credential_login_account_time
    ON credential_login_attempts (account_hash, created_at);
