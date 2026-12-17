-- Фиксируется атомарно с удалением. В старом backup этой записи ещё нет.
CREATE TABLE biometric.revocation_replay_receipts (
    event_id UUID PRIMARY KEY,
    profile_id UUID NOT NULL,
    applied_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_revocation_receipts_profile ON biometric.revocation_replay_receipts (profile_id);
