ALTER TABLE biometric.lifecycle_outbox ADD COLUMN redrive_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE biometric.enrollment_jobs ADD COLUMN redrive_count INTEGER NOT NULL DEFAULT 0;
