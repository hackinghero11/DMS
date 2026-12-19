-- Version identity is separate from immutable payload identity. Preserve all V5 URLs.
ALTER TABLE dms.document_versions ADD COLUMN version_id uuid, ADD COLUMN restored_from uuid;
UPDATE dms.document_versions SET version_id=object_id;
ALTER TABLE dms.document_versions
    DROP CONSTRAINT document_versions_organization_id_object_id_key,
    ALTER COLUMN version_id SET NOT NULL,
    ADD UNIQUE (organization_id,version_id),
    ADD UNIQUE (organization_id,document_id,version_id,object_id),
    ADD FOREIGN KEY (organization_id,document_id,restored_from,object_id)
        REFERENCES dms.document_versions(organization_id,document_id,version_id,object_id),
    ADD CHECK ((restored_from IS NULL AND version_id=object_id)
        OR (restored_from IS NOT NULL AND restored_from<>version_id AND version_id<>object_id));

-- Pre-upgrade archives have no deadline. Never silently expire them.
ALTER TABLE dms.documents ADD COLUMN archived_at timestamptz, ADD COLUMN purge_at timestamptz;
UPDATE dms.documents SET archived_at=modified_at WHERE status='ARCHIVED';
CREATE INDEX trash_view ON dms.documents(organization_id,owner_id,archived_at DESC,id) WHERE status='ARCHIVED';
CREATE INDEX trash_due ON dms.documents(purge_at) WHERE status='ARCHIVED' AND purge_at IS NOT NULL;

ALTER TABLE dms.resource_grants ADD COLUMN expires_at timestamptz,
    ADD COLUMN allow_download boolean NOT NULL DEFAULT true,
    ADD CHECK (allow_download OR rights IN (0,1));

ALTER TABLE dms.organizations ADD COLUMN external_sharing boolean NOT NULL DEFAULT false;
CREATE TABLE dms.share_links (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    document_id uuid NOT NULL,
    issuer_id uuid NOT NULL,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash)=32),
    password_hash text,
    external boolean NOT NULL,
    allow_download boolean NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    FOREIGN KEY (organization_id,document_id) REFERENCES dms.documents(organization_id,id),
    FOREIGN KEY (organization_id,issuer_id) REFERENCES dms.organization_memberships(organization_id,user_id)
);
CREATE INDEX active_document_links ON dms.share_links(organization_id,document_id,expires_at) WHERE revoked_at IS NULL;

-- An old link must never publish a replacement revision or reappear on a policy change.
CREATE FUNCTION dms.invalidate_document_links() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.share_links SET revoked_at=clock_timestamp()
    WHERE organization_id=NEW.organization_id AND document_id=NEW.id AND revoked_at IS NULL;
    RETURN NEW;
END $$;
CREATE TRIGGER invalidate_document_links AFTER UPDATE OF status,classification,filename ON dms.documents
FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status OR OLD.classification IS DISTINCT FROM NEW.classification
    OR OLD.filename IS DISTINCT FROM NEW.filename) EXECUTE FUNCTION dms.invalidate_document_links();

CREATE FUNCTION dms.invalidate_issuer_links() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.share_links SET revoked_at=clock_timestamp()
    WHERE organization_id=NEW.organization_id AND issuer_id=NEW.user_id AND revoked_at IS NULL;
    RETURN NEW;
END $$;
CREATE TRIGGER invalidate_issuer_links AFTER UPDATE OF active ON dms.organization_memberships
FOR EACH ROW WHEN (OLD.active AND NOT NEW.active) EXECUTE FUNCTION dms.invalidate_issuer_links();

-- During traversal bit 64 means at least one source permits download. In the
-- returned mask it flags metadata-only access, preserving existing ACL values.
CREATE OR REPLACE FUNCTION dms.resource_access(tenant uuid, actor uuid)
RETURNS TABLE(kind text, resource_id uuid, owner_id uuid, visible_parent uuid, rights integer, direct_rights integer)
LANGUAGE sql STABLE AS $$
WITH RECURSIVE
eligible AS (
    SELECT m.user_id FROM dms.organization_memberships m JOIN dms.users u ON u.id=m.user_id
    WHERE m.organization_id=tenant AND m.active AND u.enabled
),
departments AS (
    SELECT dm.department_id FROM dms.department_memberships dm
    JOIN dms.departments d ON d.organization_id=dm.organization_id AND d.id=dm.department_id
    WHERE dm.organization_id=tenant AND dm.user_id=actor AND dm.active AND d.active
),
principals AS (
    SELECT 'USER' AS category, actor AS id
    UNION ALL SELECT 'ORGANIZATION', tenant
    UNION ALL SELECT 'DEPARTMENT', department_id FROM departments
    UNION ALL SELECT 'TEAM', tm.team_id FROM dms.team_memberships tm
        JOIN departments dep ON dep.department_id=tm.department_id
        JOIN dms.teams t ON t.organization_id=tm.organization_id AND t.department_id=tm.department_id AND t.id=tm.team_id
        WHERE tm.organization_id=tenant AND tm.user_id=actor AND tm.active AND t.active
),
matched AS (
    SELECT g.document_id,g.folder_id,bit_or(g.rights | CASE WHEN g.allow_download THEN 64 ELSE 0 END) AS allowed,
           coalesce(bit_or(g.rights) FILTER (WHERE g.subject_type='USER' AND NOT g.delegated),0) AS personal
    FROM dms.resource_grants g JOIN principals p ON g.subject_type=p.category AND g.subject_id=p.id
    WHERE g.organization_id=tenant AND g.rights>0 AND (g.expires_at IS NULL OR g.expires_at>statement_timestamp())
      AND (NOT g.delegated OR EXISTS (SELECT 1 FROM eligible e WHERE e.user_id=g.issuer_id))
    GROUP BY g.document_id,g.folder_id
),
tree AS (
    SELECT f.id,f.owner_id,NULL::uuid AS visible_parent,coalesce(m.allowed,0) AS allowed,
           coalesce(m.personal,0) AS personal,1 AS depth
    FROM dms.folders f LEFT JOIN matched m ON m.folder_id=f.id
    WHERE f.organization_id=tenant AND f.active AND f.parent_id IS NULL
    UNION ALL
    SELECT f.id,f.owner_id,CASE WHEN p.allowed>0 OR p.owner_id=actor THEN p.id END,
           (p.allowed & 71) | coalesce(m.allowed,0),coalesce(m.personal,0),p.depth+1
    FROM tree p JOIN dms.folders f ON f.organization_id=tenant AND f.owner_id=p.owner_id AND f.parent_id=p.id
    LEFT JOIN matched m ON m.folder_id=f.id WHERE f.active AND p.depth<32
),
resources AS (
    SELECT 'folders' AS kind,t.id,t.owner_id,t.visible_parent,t.allowed,t.personal FROM tree t
    UNION ALL
    SELECT 'documents',d.id,d.owner_id,CASE WHEN t.allowed>0 OR d.owner_id=actor THEN t.id END,
           (coalesce(t.allowed,0) & 71) | coalesce(m.allowed,0),coalesce(m.personal,0)
    FROM dms.documents d LEFT JOIN tree t ON t.id=d.folder_id AND t.owner_id=d.owner_id
    LEFT JOIN matched m ON m.document_id=d.id
    WHERE d.organization_id=tenant AND d.status='AVAILABLE'
)
SELECT r.kind,r.id,r.owner_id,r.visible_parent,
       CASE WHEN r.owner_id=actor THEN 31 ELSE r.allowed # 64 END,r.personal
FROM resources r
WHERE (r.owner_id=actor OR r.allowed>0) AND EXISTS (SELECT 1 FROM eligible e WHERE e.user_id=actor)
$$;

CREATE FUNCTION dms.invalidate_revision_links() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.share_links SET revoked_at=clock_timestamp()
    WHERE organization_id=NEW.organization_id AND document_id=NEW.document_id AND revoked_at IS NULL;
    RETURN NEW;
END $$;
CREATE TRIGGER invalidate_revision_links AFTER INSERT ON dms.document_versions
FOR EACH ROW EXECUTE FUNCTION dms.invalidate_revision_links();
