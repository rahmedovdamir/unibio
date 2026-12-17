-- По одной строке на проверенную пару issuer/subject; блокировка также защищает первое создание UUID.
CREATE TABLE identity.login_generations (
    tuple_hash VARCHAR(64) PRIMARY KEY,
    issued BIGINT NOT NULL,
    activated BIGINT NOT NULL,
    CHECK (activated <= issued)
);

CREATE TABLE identity.pending_login_bindings (
    attempt_hash VARCHAR(64) PRIMARY KEY REFERENCES identity.login_attempts(state_hash) ON DELETE CASCADE,
    pending_reference UUID NOT NULL UNIQUE,
    issuer VARCHAR(200) NOT NULL,
    external_subject VARCHAR(512) NOT NULL,
    user_id UUID NOT NULL REFERENCES identity.users(id),
    generation BIGINT NOT NULL,
    resume_count INTEGER NOT NULL DEFAULT 0,
    bind_until TIMESTAMP WITH TIME ZONE NOT NULL,
    mfa_verified_at TIMESTAMP WITH TIME ZONE
);

-- Старые локальные сессии и закрытый legacy-путь не имели внешнего proof.
ALTER TABLE identity.local_sessions ADD COLUMN bind_receipt UUID UNIQUE;
ALTER TABLE identity.local_sessions ADD COLUMN bind_generation BIGINT;
ALTER TABLE identity.local_sessions ADD CONSTRAINT ck_local_session_bind
    CHECK ((bind_receipt IS NULL AND bind_generation IS NULL)
        OR (bind_receipt IS NOT NULL AND bind_generation IS NOT NULL AND bind_generation > 0));
