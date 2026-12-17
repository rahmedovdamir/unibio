ALTER TABLE biometric.lifecycle_outbox ADD COLUMN job_id UUID REFERENCES biometric.enrollment_jobs (id);
