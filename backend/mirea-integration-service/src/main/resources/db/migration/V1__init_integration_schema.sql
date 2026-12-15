CREATE TABLE external_sessions (
    user_id UUID PRIMARY KEY,
    encrypted_token_bundle BYTEA NOT NULL,
    key_ref VARCHAR(128) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE upstream_operations (
    attempt_id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    state VARCHAR(32) NOT NULL,
    source VARCHAR(32) NOT NULL,
    result_code VARCHAR(64) NOT NULL,
    external_receipt VARCHAR(512),
    result_message VARCHAR(500),
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_upstream_operations_user_id ON upstream_operations (user_id);

