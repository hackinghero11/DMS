-- Existing folder and team identifiers were generated as UUIDs. Make the
-- organization-qualified identifiers enforceable references for ACLs.
ALTER TABLE dms.folders ADD UNIQUE (organization_id, id);
ALTER TABLE dms.teams ADD UNIQUE (organization_id, id);

CREATE TABLE dms.resource_grants (
    organization_id uuid NOT NULL,
    document_id uuid,
    folder_id uuid,
    subject_type text NOT NULL CHECK (subject_type IN ('USER','TEAM','DEPARTMENT','ORGANIZATION')),
    subject_id uuid NOT NULL,
    member_id uuid GENERATED ALWAYS AS (CASE WHEN subject_type='USER' THEN subject_id END) STORED,
    team_id uuid GENERATED ALWAYS AS (CASE WHEN subject_type='TEAM' THEN subject_id END) STORED,
    department_id uuid GENERATED ALWAYS AS (CASE WHEN subject_type='DEPARTMENT' THEN subject_id END) STORED,
    issuer_id uuid NOT NULL,
    delegated boolean NOT NULL,
    rights integer NOT NULL,
    CHECK (num_nonnulls(document_id,folder_id)=1),
    CHECK (subject_type <> 'ORGANIZATION' OR subject_id=organization_id),
    CHECK (member_id IS DISTINCT FROM issuer_id),
    CHECK (rights=0 OR (rights BETWEEN 1 AND 31 AND (rights & 1)=1) OR (rights=33 AND document_id IS NOT NULL)),
    CHECK (NOT delegated OR (subject_type='USER' AND rights<=7)),
    CHECK (subject_type='USER' OR rights<=7),
    UNIQUE NULLS NOT DISTINCT (organization_id,document_id,folder_id,subject_type,subject_id),
    FOREIGN KEY (organization_id,document_id) REFERENCES dms.documents(organization_id,id),
    FOREIGN KEY (organization_id,folder_id) REFERENCES dms.folders(organization_id,id),
    FOREIGN KEY (organization_id,member_id) REFERENCES dms.organization_memberships(organization_id,user_id),
    FOREIGN KEY (organization_id,issuer_id) REFERENCES dms.organization_memberships(organization_id,user_id),
    FOREIGN KEY (organization_id,team_id) REFERENCES dms.teams(organization_id,id),
    FOREIGN KEY (organization_id,department_id) REFERENCES dms.departments(organization_id,id)
);
CREATE INDEX grants_for_subject ON dms.resource_grants(organization_id,subject_type,subject_id) WHERE rights>0;
CREATE INDEX grants_by_issuer ON dms.resource_grants(organization_id,issuer_id) WHERE delegated AND rights>0;

INSERT INTO dms.resource_grants(organization_id,document_id,subject_type,subject_id,issuer_id,delegated,rights)
SELECT g.organization_id,g.document_id,'USER',g.user_id,d.owner_id,false,
       CASE g.permission WHEN 'EDIT' THEN 33 ELSE 1 END
FROM dms.document_grants g JOIN dms.documents d ON d.organization_id=g.organization_id AND d.id=g.document_id
WHERE g.permission IS NOT NULL;

-- Old readers must fail closed after cutover. Retain the V5 rows for migration history.
DROP VIEW dms.visible_documents;
ALTER TABLE dms.document_grants RENAME TO legacy_document_grants;
CREATE OR REPLACE FUNCTION dms.close_member_grants() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.resource_grants SET rights=0
    WHERE organization_id=NEW.organization_id AND rights>0
      AND (member_id=NEW.user_id OR (delegated AND issuer_id=NEW.user_id));
    RETURN NEW;
END $$;

-- Permission bits: READ 1, WRITE 2, DELETE 4, SHARE 8, MANAGE_PERMISSIONS 16,
-- legacy version-only EDIT 32. Only the first three propagate down the tree.
CREATE FUNCTION dms.resource_access(tenant uuid, actor uuid)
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
    SELECT g.document_id,g.folder_id,bit_or(g.rights) AS allowed,
           coalesce(bit_or(g.rights) FILTER (WHERE g.subject_type='USER' AND NOT g.delegated),0) AS personal
    FROM dms.resource_grants g JOIN principals p ON g.subject_type=p.category AND g.subject_id=p.id
    WHERE g.organization_id=tenant AND g.rights>0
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
           (p.allowed & 7) | coalesce(m.allowed,0),coalesce(m.personal,0),p.depth+1
    FROM tree p JOIN dms.folders f ON f.organization_id=tenant AND f.owner_id=p.owner_id AND f.parent_id=p.id
    LEFT JOIN matched m ON m.folder_id=f.id WHERE f.active AND p.depth<32
),
resources AS (
    SELECT 'folders' AS kind,t.id,t.owner_id,t.visible_parent,t.allowed,t.personal FROM tree t
    UNION ALL
    SELECT 'documents',d.id,d.owner_id,CASE WHEN t.allowed>0 OR d.owner_id=actor THEN t.id END,
           (coalesce(t.allowed,0) & 7) | coalesce(m.allowed,0),coalesce(m.personal,0)
    FROM dms.documents d LEFT JOIN tree t ON t.id=d.folder_id AND t.owner_id=d.owner_id
    LEFT JOIN matched m ON m.document_id=d.id
    WHERE d.organization_id=tenant AND d.status='AVAILABLE'
)
SELECT r.kind,r.id,r.owner_id,r.visible_parent,
       CASE WHEN r.owner_id=actor THEN 31 ELSE r.allowed END,r.personal
FROM resources r
WHERE (r.owner_id=actor OR r.allowed>0) AND EXISTS (SELECT 1 FROM eligible e WHERE e.user_id=actor)
$$;

CREATE FUNCTION dms.visible_documents(tenant uuid, actor uuid)
RETURNS TABLE(id uuid,folder_id uuid,filename varchar,original_filename varchar,content_type varchar,
              size_bytes bigint,sha256 char(64),created_at timestamptz,modified_at timestamptz,status varchar,
              owned boolean,rights integer,storage_provider varchar,storage_key uuid,organization_id uuid)
LANGUAGE sql STABLE AS $$
SELECT d.id,a.visible_parent,d.filename,d.original_filename,b.content_type,b.size_bytes,b.sha256,
       d.created_at,d.modified_at,d.status,d.owner_id=actor,a.rights,b.storage_provider,b.storage_key,tenant
FROM dms.resource_access(tenant,actor) a
JOIN dms.documents d ON d.organization_id=tenant AND d.id=a.resource_id
JOIN LATERAL (SELECT v.object_id FROM dms.document_versions v
    WHERE v.organization_id=tenant AND v.document_id=d.id ORDER BY version_number DESC LIMIT 1) latest ON true
JOIN dms.documents b ON b.organization_id=tenant AND b.id=latest.object_id
WHERE a.kind='documents'
$$;
