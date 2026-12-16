ALTER TABLE dms.users ADD COLUMN email_verified_at timestamptz;
-- Preserve existing access without asserting past proof of mailbox ownership.
ALTER TABLE dms.users ADD COLUMN legacy_login boolean NOT NULL DEFAULT true;
ALTER TABLE dms.users ALTER COLUMN legacy_login SET DEFAULT false;
CREATE TABLE dms.account_links (
    user_id uuid NOT NULL REFERENCES dms.users(id),
    purpose text NOT NULL CHECK (purpose IN ('VERIFY','RESET')),
    requested_at timestamptz NOT NULL DEFAULT now(),
    deliver_after timestamptz DEFAULT now(),
    token_hash bytea UNIQUE CHECK (octet_length(token_hash) = 32),
    expires_at timestamptz,
    PRIMARY KEY (user_id, purpose)
);
CREATE INDEX account_mail_queue ON dms.account_links(deliver_after) WHERE deliver_after IS NOT NULL;
ALTER TABLE dms.auth_sessions DROP CONSTRAINT auth_sessions_revoke_reason_check;
ALTER TABLE dms.auth_sessions ADD CHECK (revoke_reason IN ('LOGOUT','TOKEN_REUSE','REPLACED','PASSWORD_RESET'));
