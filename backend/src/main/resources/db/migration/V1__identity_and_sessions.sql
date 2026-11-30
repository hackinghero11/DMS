CREATE TABLE dms.users (
    id uuid PRIMARY KEY,
    email varchar(254) NOT NULL UNIQUE CHECK (email = lower(email)),
    password_hash text NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL
);

CREATE TABLE dms.auth_sessions (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES dms.users (id),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    revoked_at timestamptz,
    revoke_reason varchar(24),
    CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL)),
    CHECK (revoke_reason IN ('LOGOUT', 'TOKEN_REUSE', 'REPLACED'))
);

CREATE INDEX auth_sessions_user_idx ON dms.auth_sessions (user_id);

CREATE TABLE dms.refresh_tokens (
    token_hash bytea PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    session_id uuid NOT NULL REFERENCES dms.auth_sessions (id),
    issued_at timestamptz NOT NULL,
    consumed_at timestamptz,
    CHECK (consumed_at >= issued_at)
);

CREATE UNIQUE INDEX one_unconsumed_refresh_per_session
    ON dms.refresh_tokens (session_id) WHERE consumed_at IS NULL;
