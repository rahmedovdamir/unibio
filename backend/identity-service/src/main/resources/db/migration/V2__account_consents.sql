CREATE TABLE identity.account_consents (
    attempt_hash VARCHAR(64) PRIMARY KEY REFERENCES identity.login_attempts (state_hash),
    user_id UUID REFERENCES identity.users (id),
    document_version VARCHAR(64) NOT NULL,
    document_hash VARCHAR(64) NOT NULL,
    purpose VARCHAR(64) NOT NULL,
    accepted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    evidence_reference VARCHAR(64) NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX idx_account_consents_user_id ON identity.account_consents (user_id);
