-- A document query needs the tree only if the actor has a live folder grant.
-- Keep the original two-argument API for combined folder/document projections.
-- During traversal bit 64 means at least one source permits download. In the
-- returned mask it flags metadata-only access, preserving existing ACL values.
CREATE OR REPLACE FUNCTION dms.scoped_access(tenant uuid, actor uuid, documents_only boolean)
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
      AND (NOT documents_only OR EXISTS (SELECT 1 FROM matched WHERE folder_id IS NOT NULL))
    UNION ALL
    SELECT f.id,f.owner_id,CASE WHEN p.allowed>0 OR p.owner_id=actor THEN p.id END,
           (p.allowed & 71) | coalesce(m.allowed,0),coalesce(m.personal,0),p.depth+1
    FROM tree p JOIN dms.folders f ON f.organization_id=tenant AND f.owner_id=p.owner_id AND f.parent_id=p.id
    LEFT JOIN matched m ON m.folder_id=f.id WHERE f.active AND p.depth<32
),
resources AS (
    SELECT 'folders' AS kind,t.id,t.owner_id,t.visible_parent,t.allowed,t.personal FROM tree t WHERE NOT documents_only
    UNION ALL
    SELECT 'documents',d.id,d.owner_id,CASE WHEN d.owner_id=actor THEN d.folder_id WHEN t.allowed>0 THEN t.id END,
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

-- During traversal bit 64 means at least one source permits download. In the
-- returned mask it flags metadata-only access, preserving existing ACL values.
CREATE OR REPLACE FUNCTION dms.resource_access(tenant uuid, actor uuid)
RETURNS TABLE(kind text, resource_id uuid, owner_id uuid, visible_parent uuid, rights integer, direct_rights integer)
LANGUAGE sql STABLE AS $$
SELECT * FROM dms.scoped_access(tenant,actor,false)
$$;

CREATE OR REPLACE FUNCTION dms.visible_documents(tenant uuid, actor uuid)
RETURNS TABLE(id uuid,folder_id uuid,filename varchar,original_filename varchar,content_type varchar,
              size_bytes bigint,sha256 char(64),created_at timestamptz,modified_at timestamptz,status varchar,
              owned boolean,rights integer,storage_provider varchar,storage_key uuid,organization_id uuid)
LANGUAGE sql STABLE AS $$
SELECT d.id,a.visible_parent,d.filename,d.original_filename,b.content_type,b.size_bytes,b.sha256,
       d.created_at,d.modified_at,d.status,d.owner_id=actor,a.rights,b.storage_provider,b.content_key,tenant
FROM dms.scoped_access(tenant,actor,true) a
JOIN dms.documents d ON d.organization_id=tenant AND d.id=a.resource_id
JOIN LATERAL (SELECT v.object_id FROM dms.document_versions v
    WHERE v.organization_id=tenant AND v.document_id=d.id ORDER BY version_number DESC LIMIT 1) latest ON true
JOIN dms.documents b ON b.organization_id=tenant AND b.id=latest.object_id
WHERE a.kind='documents'
$$;
