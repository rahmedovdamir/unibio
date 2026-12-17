ALTER TABLE credential_login_locks ADD COLUMN touched_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX idx_credential_login_expiry ON credential_login_attempts (expires_at);
CREATE INDEX idx_credential_locks_age ON credential_login_locks (touched_at);
CREATE INDEX idx_external_sessions_expiry ON external_sessions (expires_at);
CREATE INDEX idx_upstream_operations_update ON upstream_operations (updated_at);
