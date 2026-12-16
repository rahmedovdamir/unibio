CREATE SCHEMA IF NOT EXISTS identity;

CREATE TABLE identity.users (
    id UUID PRIMARY KEY,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE identity.user_roles (
    user_id UUID NOT NULL REFERENCES identity.users (id) ON DELETE CASCADE,
    role VARCHAR(32) NOT NULL,
    PRIMARY KEY (user_id, role)
);

CREATE TABLE identity.external_account_links (
    issuer VARCHAR(200) NOT NULL,
    external_subject VARCHAR(512) NOT NULL,
    user_id UUID NOT NULL REFERENCES identity.users (id),
    linked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    display_name VARCHAR(200) NOT NULL,
    source VARCHAR(32) NOT NULL,
    PRIMARY KEY (issuer, external_subject),
    CONSTRAINT uk_external_account_link_issuer_subject UNIQUE (issuer, external_subject)
);

CREATE INDEX idx_external_account_links_user_id ON identity.external_account_links (user_id);

CREATE TABLE identity.local_sessions (
    token_hash VARCHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES identity.users (id),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX idx_local_sessions_user_id ON identity.local_sessions (user_id);
CREATE INDEX idx_local_sessions_expires_at ON identity.local_sessions (expires_at);

CREATE TABLE identity.login_attempts (
    state_hash VARCHAR(64) PRIMARY KEY,
    browser_binding_hash VARCHAR(64) NOT NULL,
    redirect_uri VARCHAR(1000) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX idx_login_attempts_expires_at ON identity.login_attempts (expires_at);
