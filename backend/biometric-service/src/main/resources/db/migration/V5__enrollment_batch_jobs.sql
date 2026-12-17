ALTER TABLE biometric.profiles ADD COLUMN batch_blocked BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE biometric.batch_gate (id INTEGER PRIMARY KEY);
INSERT INTO biometric.batch_gate (id) VALUES (1);

CREATE TABLE biometric.enrollment_batches (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL,
    request_key VARCHAR(64) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    requested_count INTEGER NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (owner_id, request_key)
);
CREATE TABLE biometric.enrollment_jobs (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES biometric.enrollment_batches (id),
    profile_id UUID NOT NULL REFERENCES biometric.profiles (id),
    consent_id UUID NOT NULL REFERENCES biometric.consents (id),
    model_version VARCHAR(100) NOT NULL,
    source_version VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    claim_id UUID,
    candidate_id UUID REFERENCES biometric.template_versions (id),
    available_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (profile_id, consent_id, model_version, source_version)
);
CREATE INDEX idx_enrollment_jobs_batch ON biometric.enrollment_jobs (batch_id, state);
CREATE INDEX idx_enrollment_jobs_due ON biometric.enrollment_jobs (state, available_at, id);
CREATE INDEX idx_enrollment_jobs_expiry ON biometric.enrollment_jobs (state, expires_at, id);
