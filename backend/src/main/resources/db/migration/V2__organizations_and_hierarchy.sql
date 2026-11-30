CREATE TABLE dms.organizations (
    id uuid PRIMARY KEY,
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE dms.organization_memberships (
    organization_id uuid NOT NULL REFERENCES dms.organizations (id),
    user_id uuid NOT NULL REFERENCES dms.users (id),
    role varchar(6) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, user_id)
);
CREATE INDEX organization_memberships_by_user ON dms.organization_memberships (user_id, organization_id) WHERE active;
CREATE INDEX organization_owners ON dms.organization_memberships (organization_id) WHERE active AND role = 'OWNER';

CREATE TABLE dms.departments (
    organization_id uuid NOT NULL REFERENCES dms.organizations (id),
    id uuid NOT NULL,
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, id)
);
CREATE UNIQUE INDEX active_department_name ON dms.departments (organization_id, lower(name)) WHERE active;

CREATE TABLE dms.teams (
    organization_id uuid NOT NULL,
    department_id uuid NOT NULL,
    id uuid NOT NULL,
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, department_id, id),
    FOREIGN KEY (organization_id, department_id) REFERENCES dms.departments (organization_id, id)
);
CREATE UNIQUE INDEX active_team_name ON dms.teams (organization_id, department_id, lower(name)) WHERE active;

CREATE TABLE dms.department_memberships (
    organization_id uuid NOT NULL,
    department_id uuid NOT NULL,
    user_id uuid NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, department_id, user_id),
    FOREIGN KEY (organization_id, department_id) REFERENCES dms.departments (organization_id, id),
    FOREIGN KEY (organization_id, user_id) REFERENCES dms.organization_memberships (organization_id, user_id)
);
CREATE INDEX department_assignments_by_user ON dms.department_memberships (organization_id, user_id);

CREATE TABLE dms.team_memberships (
    organization_id uuid NOT NULL,
    department_id uuid NOT NULL,
    team_id uuid NOT NULL,
    user_id uuid NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, department_id, team_id, user_id),
    FOREIGN KEY (organization_id, department_id, team_id) REFERENCES dms.teams (organization_id, department_id, id),
    FOREIGN KEY (organization_id, department_id, user_id)
        REFERENCES dms.department_memberships (organization_id, department_id, user_id)
);
CREATE INDEX team_assignments_by_user ON dms.team_memberships (organization_id, user_id, department_id);

CREATE TABLE dms.organization_invitations (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    invited_by uuid NOT NULL,
    email varchar(254) NOT NULL CHECK (email = lower(email)),
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    expires_at timestamptz NOT NULL,
    closed_at timestamptz,
    FOREIGN KEY (organization_id, invited_by) REFERENCES dms.organization_memberships (organization_id, user_id)
);
CREATE UNIQUE INDEX open_invitation_by_email ON dms.organization_invitations (organization_id, email) WHERE closed_at IS NULL;
CREATE INDEX open_invitations_by_issuer ON dms.organization_invitations (organization_id, invited_by) WHERE closed_at IS NULL;

CREATE TABLE dms.organization_events (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES dms.organizations (id),
    actor_id uuid NOT NULL REFERENCES dms.users (id),
    action varchar(40) NOT NULL,
    subject_id uuid,
    occurred_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX organization_events_timeline ON dms.organization_events (organization_id, occurred_at, id);
REVOKE UPDATE ON dms.organization_events FROM PUBLIC;
DO $$
DECLARE
    grantee_name text;
BEGIN
    FOR grantee_name IN
        SELECT grantee FROM information_schema.role_table_grants
        WHERE table_schema = 'dms' AND table_name = 'organization_events'
          AND privilege_type = 'UPDATE' AND grantee <> current_user
    LOOP
        EXECUTE format('REVOKE UPDATE ON dms.organization_events FROM %I', grantee_name);
    END LOOP;
END $$;
