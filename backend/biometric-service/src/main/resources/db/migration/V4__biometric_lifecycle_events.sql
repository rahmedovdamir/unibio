ALTER TABLE biometric.profiles ADD COLUMN lifecycle_event_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE biometric.lifecycle_outbox (
    id UUID PRIMARY KEY,
    profile_id UUID NOT NULL REFERENCES biometric.profiles (id),
    aggregate_version BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL,
    claim_id UUID,
    attempts INTEGER NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL,
    UNIQUE (profile_id, aggregate_version)
);
CREATE INDEX idx_lifecycle_outbox_due ON biometric.lifecycle_outbox (state, available_at, id);

CREATE TABLE biometric.lifecycle_inbox (
    event_id UUID PRIMARY KEY,
    profile_id UUID NOT NULL,
    aggregate_version BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL
);
