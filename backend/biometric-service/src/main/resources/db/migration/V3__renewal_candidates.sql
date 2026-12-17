-- Кандидат привязан к активной на момент старта версии.
ALTER TABLE biometric.enrollments ADD COLUMN previous_version_id UUID REFERENCES biometric.template_versions (id);
