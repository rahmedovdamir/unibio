CREATE TABLE biometric.verifications (
    id UUID PRIMARY KEY,
    profile_id UUID NOT NULL REFERENCES biometric.profiles (id),
    consent_id UUID NOT NULL REFERENCES biometric.consents (id),
    version_id UUID NOT NULL REFERENCES biometric.template_versions (id),
    operation_id UUID NOT NULL,
    operation_digest VARCHAR(43) NOT NULL,
    session_binding VARCHAR(64) NOT NULL,
    challenge_hash VARCHAR(64),
    grant_hash VARCHAR(64),
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    grant_expires_at TIMESTAMP WITH TIME ZONE,
    failures INTEGER NOT NULL DEFAULT 0,
    UNIQUE (profile_id, operation_id),
    CHECK (failures BETWEEN 0 AND 5)
);
CREATE INDEX idx_verifications_profile_time ON biometric.verifications (profile_id, created_at);
CREATE INDEX idx_verifications_expiry ON biometric.verifications (state, expires_at);
