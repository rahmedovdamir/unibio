-- Ранее созданные сессии не подтверждают свежую MFA.
ALTER TABLE identity.local_sessions ADD COLUMN mfa_verified_at TIMESTAMP WITH TIME ZONE;
