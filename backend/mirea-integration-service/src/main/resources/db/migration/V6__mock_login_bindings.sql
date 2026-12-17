-- Попытку, созданную при другом issuer/subject либо без fingerprint, нельзя завершить.
ALTER TABLE credential_login_attempts ADD COLUMN mock_tuple_hash VARCHAR(64);

-- Эти данные никогда не подставляются в external_sessions или запросы Pulse.
CREATE TABLE mock_login_bindings (
    reference_hash VARCHAR(64) PRIMARY KEY,
    attempt_hash VARCHAR(64) NOT NULL UNIQUE,
    encrypted_context BYTEA NOT NULL,
    key_ref VARCHAR(128) NOT NULL,
    bind_until TIMESTAMP WITH TIME ZONE NOT NULL,
    user_id UUID,
    generation BIGINT,
    receipt_id UUID UNIQUE,
    session_expires_at TIMESTAMP WITH TIME ZONE,
    CHECK ((user_id IS NULL AND generation IS NULL AND receipt_id IS NULL AND session_expires_at IS NULL)
        OR (user_id IS NOT NULL AND generation IS NOT NULL AND generation > 0
            AND receipt_id IS NOT NULL AND session_expires_at IS NOT NULL))
);
CREATE INDEX idx_mock_login_until ON mock_login_bindings(bind_until);
CREATE INDEX idx_mock_session_expiry ON mock_login_bindings(session_expires_at);

-- Устойчивый high-water mark: удаление receipt не разрешает старую версию.
CREATE TABLE mock_binding_owners (
    tuple_hash VARCHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL UNIQUE,
    last_generation BIGINT NOT NULL
);
