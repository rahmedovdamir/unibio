CREATE TABLE identity.account_consent_revocations (
    user_id UUID PRIMARY KEY REFERENCES identity.users(id),
    revoked_at TIMESTAMP WITH TIME ZONE NOT NULL
);
