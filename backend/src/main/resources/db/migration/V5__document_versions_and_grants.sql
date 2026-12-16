ALTER TABLE dms.documents DROP CONSTRAINT documents_status_check;
ALTER TABLE dms.documents ADD CHECK (status IN ('UPLOADING','AVAILABLE','DELETING','DELETED','VERSION','ARCHIVED'));

-- Each immutable payload retains its own existing storage reservation and recovery lifecycle.
CREATE TABLE dms.document_versions (
    organization_id uuid NOT NULL,
    document_id uuid NOT NULL,
    object_id uuid NOT NULL,
    version_number integer NOT NULL CHECK (version_number > 0),
    submitted_by uuid NOT NULL,
    request_key uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, document_id, version_number),
    UNIQUE (organization_id, object_id),
    UNIQUE (organization_id, document_id, submitted_by, request_key),
    FOREIGN KEY (organization_id, document_id) REFERENCES dms.documents(organization_id,id),
    FOREIGN KEY (organization_id, object_id) REFERENCES dms.documents(organization_id,id),
    FOREIGN KEY (organization_id, submitted_by) REFERENCES dms.organization_memberships(organization_id,user_id)
);
INSERT INTO dms.document_versions (organization_id, document_id, object_id, version_number, submitted_by, created_at)
SELECT organization_id,id,id,1,owner_id,created_at FROM dms.documents WHERE status='AVAILABLE';

CREATE TABLE dms.document_grants (
    organization_id uuid NOT NULL,
    document_id uuid NOT NULL,
    user_id uuid NOT NULL,
    permission text CHECK (permission IN ('READ','EDIT')),
    PRIMARY KEY (organization_id,document_id,user_id),
    FOREIGN KEY (organization_id,document_id) REFERENCES dms.documents(organization_id,id),
    FOREIGN KEY (organization_id,user_id) REFERENCES dms.organization_memberships(organization_id,user_id)
);
CREATE INDEX document_grants_by_member ON dms.document_grants(organization_id,user_id,document_id) WHERE permission IS NOT NULL;

CREATE FUNCTION dms.close_member_grants() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.document_grants SET permission=NULL WHERE organization_id=NEW.organization_id AND user_id=NEW.user_id;
    RETURN NEW;
END $$;
CREATE TRIGGER close_member_grants AFTER UPDATE OF active ON dms.organization_memberships
FOR EACH ROW WHEN (OLD.active AND NOT NEW.active) EXECUTE FUNCTION dms.close_member_grants();

CREATE VIEW dms.visible_documents AS
SELECT d.organization_id, d.id, a.actor_id, a.permission,
       CASE WHEN a.permission='OWNER' THEN d.folder_id END AS folder_id,
       d.filename, d.original_filename, b.content_type, b.size_bytes, b.sha256,
       d.created_at, d.modified_at, d.status, b.storage_provider, b.storage_key
FROM dms.documents d
JOIN LATERAL (
    SELECT d.owner_id AS actor_id, 'OWNER' AS permission
    UNION ALL
    SELECT g.user_id,g.permission FROM dms.document_grants g
    WHERE g.organization_id=d.organization_id AND g.document_id=d.id AND g.permission IS NOT NULL
) a ON true
JOIN dms.organization_memberships m ON m.organization_id=d.organization_id AND m.user_id=a.actor_id AND m.active
JOIN dms.users u ON u.id=m.user_id AND u.enabled
JOIN LATERAL (SELECT v.object_id FROM dms.document_versions v
    WHERE v.organization_id=d.organization_id AND v.document_id=d.id ORDER BY version_number DESC LIMIT 1) latest ON true
JOIN dms.documents b ON b.organization_id=d.organization_id AND b.id=latest.object_id
WHERE d.status='AVAILABLE';
