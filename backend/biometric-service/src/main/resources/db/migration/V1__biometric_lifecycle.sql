CREATE SCHEMA IF NOT EXISTS biometric;

CREATE TABLE biometric.profiles (
    id UUID PRIMARY KEY,
    subject_id UUID NOT NULL UNIQUE,
    state VARCHAR(32) NOT NULL,
    active_version_id UUID,
    pending_enrollment_id UUID,
    pending_expires_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_profiles_pending_expiry ON biometric.profiles (pending_expires_at);

CREATE TABLE biometric.consents (
    id UUID PRIMARY KEY,
    subject_id UUID NOT NULL,
    purpose VARCHAR(64) NOT NULL,
    policy_version VARCHAR(64) NOT NULL,
    document_hash VARCHAR(64) NOT NULL,
    evidence_reference VARCHAR(100) NOT NULL,
    granted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_consents_subject_time ON biometric.consents (subject_id, granted_at);

CREATE TABLE biometric.template_versions (
    id UUID PRIMARY KEY,
    profile_id UUID NOT NULL REFERENCES biometric.profiles (id),
    consent_id UUID NOT NULL REFERENCES biometric.consents (id),
    model_version VARCHAR(100) NOT NULL,
    pad_model_version VARCHAR(100) NOT NULL,
    dimension INTEGER NOT NULL,
    source VARCHAR(32) NOT NULL,
    ciphertext BYTEA,
    wrapped_dek BYTEA,
    nonce BYTEA,
    key_version VARCHAR(100) NOT NULL,
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CHECK (dimension > 0 AND dimension <= 4096)
);
CREATE INDEX idx_templates_profile ON biometric.template_versions (profile_id);

CREATE TABLE biometric.enrollments (
    id UUID PRIMARY KEY,
    profile_id UUID NOT NULL REFERENCES biometric.profiles (id),
    consent_id UUID NOT NULL REFERENCES biometric.consents (id),
    session_binding VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    challenge_hash VARCHAR(64),
    version_id UUID NOT NULL REFERENCES biometric.template_versions (id),
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0,
    UNIQUE (profile_id, idempotency_key)
);
CREATE INDEX idx_enrollments_profile_time ON biometric.enrollments (profile_id, created_at);

CREATE TABLE biometric.audit (
    id UUID PRIMARY KEY,
    subject_id UUID NOT NULL,
    event VARCHAR(64) NOT NULL,
    resource_id UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_audit_resource_time ON biometric.audit (resource_id, event, created_at);
