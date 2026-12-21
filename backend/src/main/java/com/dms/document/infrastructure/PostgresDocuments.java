package com.dms.document.infrastructure;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dms.document.application.DocumentModels;
import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.DocumentStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresDocuments implements DocumentStore {
    // Caller owns the tenant write lock. Include pending reservations and
    // payloads queued for deletion until cleanup actually releases them.
    public boolean fitsBudget(UUID organization, long defaultLimit, long bytes) {
        return jdbc.sql("""
                SELECT CASE WHEN cap=0 THEN true ELSE
                   :bytes + (SELECT coalesce(sum(size_bytes),0) FROM dms.documents
                             WHERE organization_id=:org AND status <> 'DELETED') <= cap END
                FROM (SELECT coalesce(storage_quota_bytes,:fallback) AS cap
                      FROM dms.organizations WHERE id=:org) budget
                """).param("org",organization).param("fallback",defaultLimit)
                .param("bytes",bytes).query(Boolean.class).single();
    }

    public long ownedBytes(Scope scope) {
        // An editor may submit a version for another owner. Count distinct
        // payload rows by root ownership, never by uploader or restoration count.
        return scoped("""
                SELECT coalesce(sum(p.size_bytes),0) FROM dms.documents p
                WHERE p.organization_id=:org AND EXISTS (
                    SELECT 1 FROM dms.document_versions v JOIN dms.documents root
                      ON root.organization_id=v.organization_id AND root.id=v.document_id
                    WHERE v.organization_id=:org AND v.object_id=p.id
                      AND root.owner_id=:actor AND root.status IN ('AVAILABLE','ARCHIVED'))
                """,scope).query(Long.class).single();
    }

    private static final String OWNED = " organization_id = :org AND owner_id = :owner ";
    private static final String ITEM = """
            id, folder_id, filename, original_filename, content_type, size_bytes, sha256, created_at, modified_at, status, owned, rights, classification, array_to_string(tags, ',') AS tag_text
            """;
    private static final String LOCATION = "organization_id, id, storage_provider, storage_key";

    private final JdbcClient jdbc;

    PostgresDocuments(JdbcClient jdbc) { this.jdbc = jdbc; }

    private JdbcClient.StatementSpec owned(String sql, Scope scope) {
        return jdbc.sql(sql.replace("@owned", OWNED)).param("org", scope.organization()).param("owner", scope.actor());
    }

    private JdbcClient.StatementSpec scoped(String sql, Scope scope) {
        return jdbc.sql(sql).param("org", scope.organization()).param("actor", scope.actor());
    }

    @Override
    public Optional<Access> access(Scope scope, Resource kind, UUID id) {
        return scoped("""
                SELECT owner_id, rights, direct_rights FROM dms.resource_access(:org,:actor)
                WHERE kind=:kind AND resource_id=:id
                """, scope).param("kind", kind.name()).param("id", id).query(Access.class).optional();
    }

    private static final String FOLDERS = """
            SELECT f.id, a.visible_parent AS parent_id, f.name, a.owner_id=:actor AS owned, a.rights
            FROM dms.resource_access(:org,:actor) a
            JOIN dms.folders f ON f.organization_id=:org AND f.id=a.resource_id
            WHERE a.kind='folders'
            """;

    @Override
    public Optional<Folder> folder(Scope scope, UUID id) {
        return scoped(FOLDERS + " AND f.id=:id",scope).param("id",id).query(Folder.class).optional();
    }

    @Override
    public List<Folder> folders(Scope scope, UUID parent, boolean shared, int limit, int offset) {
        return scoped(FOLDERS + """
                AND a.visible_parent IS NOT DISTINCT FROM CAST(:parent AS uuid)
                AND (NOT :shared OR a.owner_id<>:actor)
                ORDER BY lower(f.name), f.id LIMIT :limit OFFSET :offset
                """,scope).param("parent",parent).param("shared",shared)
                .param("limit",limit).param("offset",offset).query(Folder.class).list();
    }

    @Override
    public List<Folder> breadcrumbs(Scope scope, UUID folder) {
        return scoped("WITH RECURSIVE visible AS (" + FOLDERS + """
                ), tree AS (
                    SELECT v.*, 1 AS depth FROM visible v WHERE v.id=:id
                    UNION ALL
                    SELECT v.*, tree.depth+1 FROM visible v JOIN tree ON v.id=tree.parent_id
                    WHERE tree.depth<32
                )
                SELECT id,parent_id,name,owned,rights FROM tree ORDER BY depth DESC
                """,scope).param("id",folder).query(Folder.class).list();
    }

    @Override
    public int subtreeHeight(Scope scope, UUID root) {
        return owned("""
                WITH RECURSIVE tree AS (
                    SELECT id, 1 AS depth FROM dms.folders WHERE @owned AND id = :id AND active
                    UNION ALL
                    SELECT f.id, tree.depth + 1 FROM dms.folders f JOIN tree ON f.parent_id = tree.id
                    WHERE @owned AND f.active AND tree.depth < 32
                )
                SELECT max(depth) FROM tree
                """, scope).param("id", root).query(Integer.class).single();
    }

    @Override
    public void insertFolder(Scope scope, UUID id, UUID parent, String name) {
        try {
            jdbc.sql("""
                    INSERT INTO dms.folders (organization_id, owner_id, id, parent_id, name)
                    VALUES (:org, :owner, :id, :parent, :name)
                    """).param("org", scope.organization()).param("owner", scope.actor()).param("id", id)
                    .param("parent", parent).param("name", name).update();
        } catch (DuplicateKeyException ex) {
            throw new Rejected(Failure.CONFLICT);
        }
    }

    @Override
    public void updateFolder(Scope scope, UUID id, UUID parent, String name) {
        try {
            owned("UPDATE dms.folders SET parent_id = :parent, name = :name WHERE @owned AND id = :id AND active", scope)
                    .param("parent", parent).param("name", name).param("id", id).update();
        } catch (DuplicateKeyException ex) {
            throw new Rejected(Failure.CONFLICT);
        }
    }

    @Override
    public boolean folderHasContents(Scope scope, UUID id) {
        return owned("""
                SELECT EXISTS (SELECT 1 FROM dms.folders WHERE @owned AND parent_id = :id AND active)
                    OR EXISTS (SELECT 1 FROM dms.documents WHERE @owned AND folder_id = :id
                               AND status IN ('AVAILABLE', 'UPLOADING'))
                """, scope).param("id", id).query(Boolean.class).single();
    }

    @Override
    public void deactivateFolder(Scope scope, UUID id) {
        owned("UPDATE dms.folders SET active = false WHERE @owned AND id = :id", scope).param("id", id).update();
    }

    private JdbcClient.StatementSpec visible(String sql, Scope scope) {
        return jdbc.sql(sql.replace("@visible", """
                (SELECT v.*, m.classification, m.tags, u.email AS owner_email
                 FROM dms.visible_documents(:org,:actor) v
                 JOIN dms.documents m ON m.organization_id=:org AND m.id=v.id AND m.status='AVAILABLE'
                 JOIN dms.users u ON u.id=m.owner_id) catalog WHERE true
                """))
                .param("org",scope.organization()).param("actor",scope.actor());
    }

    @Override
    public Optional<Item> document(Scope scope, UUID id) {
        return visible("SELECT " + ITEM + " FROM @visible AND id=:id", scope)
                .param("id", id).query(Item.class).optional();
    }

    @Override
    public Optional<DocumentModels.DownloadSource> downloadSource(Scope scope, UUID id) {
        return scoped("""
                SELECT filename,content_type,size_bytes,organization_id,id,storage_provider,storage_key
                FROM dms.visible_documents(:org,:actor) WHERE id=:id AND (rights & 64)=0
                """,scope).param("id",id).query(DocumentModels.DownloadSource.class).optional();
    }

    @Override
    public List<Item> documents(Scope scope, UUID folder, String search, Filters filters, Sort sort, boolean shared, int limit, int offset) {
        var criteria = new StringBuilder("true");
        var args = new java.util.HashMap<String,Object>();
        if (search.isEmpty() && !filters.active()) {
            criteria.append(" AND folder_id IS NOT DISTINCT FROM CAST(:folder AS uuid)");
            args.put("folder", folder);
        }
        if (!search.isEmpty()) {
            criteria.append(" AND lower(filename) LIKE lower(:pattern) ESCAPE '!'");
            args.put("pattern", "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (filters.tag()!=null) {
            criteria.append(" AND tags @> ARRAY[lower(:tag)]");
            args.put("tag", filters.tag().strip());
        }
        if (filters.owner()!=null) {
            criteria.append(" AND owner_email=lower(:ownerEmail)");
            args.put("ownerEmail", filters.owner().strip());
        }
        if (filters.classification()!=null) {
            criteria.append(" AND classification=:tier");
            args.put("tier", filters.classification().name());
        }
        if (filters.fileType()!=null) {
            criteria.append(" AND content_type=:mime");
            args.put("mime", filters.fileType());
        }
        dates(criteria, args, "created_at", filters.createdFrom(), filters.createdTo());
        dates(criteria, args, "modified_at", filters.modifiedFrom(), filters.modifiedTo());
        String order = switch (sort) {
            case NAME -> "lower(filename), id";
            case NEWEST -> "created_at DESC, id DESC";
            case OLDEST -> "created_at, id";
            case SIZE -> "size_bytes DESC, id";
        };
        // Only size sorting or a MIME filter requires payload data before paging.
        // Keep hidden rows out of both OFFSET and the lookahead.
        if (sort != Sort.SIZE && filters.fileType() == null) {
            String sql = """
                WITH page AS MATERIALIZED (
                  SELECT * FROM (
                    SELECT d.id,a.visible_parent AS folder_id,d.filename,d.original_filename,
                      d.created_at,d.modified_at,d.status,d.owner_id=:actor AS owned,a.rights,
                      d.classification,d.tags,u.email AS owner_email
                    FROM dms.scoped_access(:org,:actor,true) a
                    JOIN dms.documents d ON d.organization_id=:org AND d.id=a.resource_id
                    JOIN dms.users u ON u.id=d.owner_id
                  ) catalog WHERE (NOT :shared OR NOT owned) AND @criteria
                  ORDER BY @order LIMIT :limit OFFSET :offset
                )
                SELECT page.*,array_to_string(page.tags,',') AS tag_text,
                       payload.content_type,payload.size_bytes,payload.sha256
                FROM page JOIN LATERAL (
                  SELECT b.content_type,b.size_bytes,b.sha256 FROM dms.document_versions v
                  JOIN dms.documents b ON b.organization_id=v.organization_id AND b.id=v.object_id
                  WHERE v.organization_id=:org AND v.document_id=page.id
                  ORDER BY v.version_number DESC LIMIT 1
                ) payload ON true ORDER BY @order
                """.replace("@order", order).replace("@criteria",criteria);
            return scoped(sql,scope).param("shared",shared).param("limit",limit)
                    .param("offset",offset).params(args).query(Item.class).list();
        }
        var query = visible("SELECT " + ITEM + " FROM @visible AND (NOT :shared OR NOT owned) AND "
                + criteria + " ORDER BY " + order + " LIMIT :limit OFFSET :offset", scope)
                .param("shared",shared).param("limit", limit).param("offset", offset);
        return query.params(args).query(Item.class).list();
    }

    private static void dates(StringBuilder sql, java.util.Map<String,Object> args, String column,
                              java.time.LocalDate from, java.time.LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) throw new Rejected(Failure.INVALID);
        if (from != null) {
            sql.append(" AND ").append(column).append(" >= :").append(column).append("_from");
            args.put(column+"_from",from.atStartOfDay().atOffset(java.time.ZoneOffset.UTC));
        }
        if (to != null) {
            sql.append(" AND ").append(column).append(" < :").append(column).append("_to");
            args.put(column+"_to",to.plusDays(1).atStartOfDay().atOffset(java.time.ZoneOffset.UTC));
        }
    }

    @Override
    public int govern(Scope scope, UUID id, Classification tier, List<String> tags) {
        int revoked = 0;
        if (tier == Classification.RESTRICTED || tier == Classification.CONFIDENTIAL) {
            revoked = scoped("""
                    UPDATE dms.resource_grants SET rights=0
                    WHERE organization_id=:org AND document_id=:id AND rights>0
                    AND (:restricted OR subject_type<>'USER' OR delegated OR (rights & 24)<>0)
                    """,scope).param("id",id).param("restricted",tier==Classification.RESTRICTED).update();
        }
        owned("""
                UPDATE dms.documents SET classification=:tier,tags=string_to_array(:labels,','),modified_at=now()
                WHERE @owned AND id=:id AND status='AVAILABLE'
                """,scope).param("id",id).param("tier",tier.name()).param("labels",String.join(",",tags)).update();
        return revoked;
    }

    @Override
    public void reserve(Scope scope, FileLocation object, UUID folder, String filename,
                        String type, long size, String checksum, OffsetDateTime deadline) {
        jdbc.sql("""
                INSERT INTO dms.documents (organization_id, owner_id, id, folder_id, original_filename, filename,
                    storage_provider, storage_key, content_type, size_bytes, sha256, status, cleanup_after)
                VALUES (:org, :owner, :id, :folder, :name, :name, :provider, :key, :type, :size, :checksum, 'UPLOADING', :deadline)
                """).param("org", scope.organization()).param("owner", scope.actor())
                .param("id", object.id()).param("folder", folder).param("name", filename)
                .param("provider", object.storageProvider().name()).param("key", object.storageKey())
                .param("type", type).param("size", size).param("checksum", checksum).param("deadline", deadline).update();
    }

    @Override
    public boolean lockUpload(Scope scope, UUID id, OffsetDateTime now) {
        return owned("""
                SELECT id FROM dms.documents WHERE @owned AND id = :id
                  AND status = 'UPLOADING' AND cleanup_after > :now FOR UPDATE
                """, scope).param("id", id).param("now", now).query(UUID.class).optional().isPresent();
    }

    @Override
    public boolean publish(Scope scope, UUID id, OffsetDateTime now) {
        return owned("""
                UPDATE dms.documents SET status = 'AVAILABLE', cleanup_after = NULL, modified_at = :now
                WHERE @owned AND id = :id AND status = 'UPLOADING' AND cleanup_after > :now
                """, scope).param("id", id).param("now", now).update() == 1;
    }

    @Override
    public void updateDocument(Scope scope, UUID id, UUID folder, String name) {
        owned("""
                UPDATE dms.documents SET folder_id = :folder, filename = :name, modified_at = CURRENT_TIMESTAMP
                WHERE @owned AND id = :id AND status = 'AVAILABLE'
                """, scope).param("id", id).param("folder", folder).param("name", name).update();
    }

    @Override
    public void abandonUpload(Scope scope, UUID id, OffsetDateTime retryAt) {
        transitionToDeleting(scope, id, retryAt, "UPLOADING");
    }

    @Override
    public void archive(Scope scope, UUID id, int days) {
        owned("""
                UPDATE dms.documents SET status='ARCHIVED',modified_at=now(),archived_at=now(),
                  purge_at=now()+make_interval(days => :days)
                WHERE @owned AND id=:id AND status='AVAILABLE'
                """,scope).param("id",id).param("days",days).update();
        clearGrants(scope,id);
    }

    private void clearGrants(Scope scope, UUID id) {
        scoped("""
                UPDATE dms.resource_grants SET rights=0
                WHERE organization_id=:org AND document_id=:id AND rights>0
                """,scope).param("id",id).update();
    }

    public List<Trash> trash(Scope scope, int limit, int offset) {
        return owned("""
                SELECT id,filename,archived_at,purge_at FROM dms.documents WHERE @owned AND status='ARCHIVED'
                  AND (purge_at IS NULL OR purge_at>statement_timestamp())
                ORDER BY archived_at DESC,id LIMIT :limit OFFSET :offset
                """,scope).param("limit",limit).param("offset",offset).query(Trash.class).list();
    }

    public List<Activity> activity(Scope scope, int limit, int offset) {
        return scoped("""
                SELECT e.id,d.id AS document_id,d.filename,e.action,e.occurred_at
                FROM dms.organization_events e JOIN dms.visible_documents(:org,:actor) d
                  ON e.organization_id=d.organization_id AND e.subject_id=d.id
                WHERE e.organization_id=:org AND e.resource_type='documents' AND e.outcome='SUCCESS'
                  AND e.action IN ('DOCUMENT_UPLOADED','VERSION_ADDED','DOCUMENT_VERSION_RESTORED',
                    'DOCUMENT_GRANT_SET','DOCUMENT_GRANT_REVOKED','DOCUMENT_GRANTS_REVOKED',
                    'DOCUMENT_LINK_CREATED','DOCUMENT_LINK_REVOKED','DOCUMENT_RECOVERED')
                ORDER BY e.occurred_at DESC,e.id DESC LIMIT :limit OFFSET :offset
                """,scope).param("limit",limit).param("offset",offset).query(Activity.class).list();
    }

    public boolean recover(Scope scope, UUID id, OffsetDateTime archivedAt) {
        int updated=owned("""
                UPDATE dms.documents SET status='AVAILABLE',folder_id=NULL,modified_at=now(),archived_at=NULL,purge_at=NULL
                WHERE @owned AND id=:id AND status='ARCHIVED' AND (purge_at IS NULL OR purge_at>clock_timestamp())
                  AND archived_at=coalesce(CAST(:expected AS timestamptz),archived_at)
                """,scope).param("id",id).param("expected",archivedAt).update();
        if (updated==1) clearGrants(scope,id); // includes archives from before V8
        return updated==1;
    }

    public boolean purge(Scope scope, UUID id, boolean expired, OffsetDateTime archivedAt) {
        int updated=owned("""
                UPDATE dms.documents SET status='DELETING',cleanup_after=now(),modified_at=now(),
                    filename='[deleted]',original_filename='[deleted]',tags='{}',folder_id=NULL
                WHERE @owned AND id=:id AND status='ARCHIVED' AND (NOT :expired OR purge_at<=now())
                  AND archived_at=coalesce(CAST(:expected AS timestamptz),archived_at)
                """,scope).param("id",id).param("expected",archivedAt).param("expired",expired).update();
        if (updated!=1) return false;
        clearGrants(scope,id);
        scoped("""
                UPDATE dms.share_links SET password_hash=NULL,revoked_at=coalesce(revoked_at,now())
                WHERE organization_id=:org AND document_id=:id
                """,scope).param("id",id).update();
        scoped("""
                UPDATE dms.documents SET status='DELETING',cleanup_after=now(),
                    filename='[deleted]',original_filename='[deleted]',tags='{}',folder_id=NULL
                WHERE organization_id=:org AND status='VERSION' AND id IN
                    (SELECT object_id FROM dms.document_versions WHERE organization_id=:org AND document_id=:id)
                """,scope).param("id",id).update();
        return true;
    }

    private record Due(UUID organizationId, UUID ownerId, UUID id) { }

    public boolean expireOne() {
        var due = jdbc.sql("""
                SELECT organization_id,owner_id,id FROM dms.documents
                WHERE status='ARCHIVED' AND purge_at<=now()
                ORDER BY purge_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query(Due.class).optional();
        if (due.isEmpty()) return false;
        var row=due.get();
        if (!purge(new Scope(row.organizationId(),row.ownerId()),row.id(),true,null)) return false;
        jdbc.sql("""
                INSERT INTO dms.organization_events(id,organization_id,subject_id,action,request_id)
                VALUES(gen_random_uuid(),:org,:doc,'DOCUMENT_RETENTION_EXPIRED',gen_random_uuid())
                """).param("org",row.organizationId()).param("doc",row.id()).update();
        return true;
    }

    public void restoreVersion(Scope scope, UUID document, UUID version, UUID newId) {
        int count=versionQuery("""
                INSERT INTO dms.document_versions(organization_id,document_id,object_id,version_id,
                    restored_from,submitted_by,version_number)
                SELECT :org,:doc,v.object_id,:newId,v.version_id,:actor,
                    (SELECT max(version_number)+1 FROM dms.document_versions WHERE organization_id=:org AND document_id=:doc)
                FROM dms.document_versions v WHERE v.organization_id=:org AND v.document_id=:doc AND v.version_id=:version
                """,scope,document).param("version",version).param("newId",newId).update();
        if (count!=1) throw new Rejected(Failure.HIDDEN);
        scoped("UPDATE dms.documents SET modified_at=now() WHERE organization_id=:org AND id=:doc",scope)
                .param("doc",document).update();
    }

    private static final String VERSION_ROWS = """
            FROM dms.document_versions v
            JOIN dms.documents b ON b.organization_id=v.organization_id AND b.id=v.object_id
            JOIN dms.visible_documents(:org,:actor) d ON d.organization_id=v.organization_id AND d.id=v.document_id
            WHERE v.organization_id=:org AND v.document_id=:doc
            """;
    private static final String VERSION = """
            SELECT v.version_id AS id,v.version_number,b.original_filename AS filename,b.content_type,b.size_bytes,b.sha256,v.created_at
            """;

    private JdbcClient.StatementSpec versionQuery(String sql, Scope scope, UUID document) {
        return jdbc.sql(sql).param("org",scope.organization()).param("actor",scope.actor()).param("doc",document);
    }

    @Override
    public Optional<Version> replay(Scope scope, UUID document, UUID key) {
        return versionQuery(VERSION + VERSION_ROWS + " AND v.submitted_by=:actor AND v.request_key=:key",scope,document)
                .param("key",key).query(Version.class).optional();
    }

    @Override
    public void addVersion(Scope scope, UUID document, UUID object, UUID requestKey) {
        if (!document.equals(object)) {
            int changed = owned("""
                    UPDATE dms.documents SET status='VERSION',cleanup_after=NULL
                    WHERE @owned AND id=:object AND status='UPLOADING' AND cleanup_after>clock_timestamp()
                    """,scope).param("object",object).update();
            if (changed!=1) throw new Rejected(Failure.CONFLICT);
            jdbc.sql("UPDATE dms.documents SET modified_at=now() WHERE organization_id=:org AND id=:doc")
                    .param("org",scope.organization()).param("doc",document).update();
        }
        versionQuery("""
                INSERT INTO dms.document_versions(organization_id,document_id,object_id,version_id,submitted_by,request_key,version_number)
                SELECT :org,:doc,:object,:object,:actor,:key,coalesce(max(version_number),0)+1 FROM dms.document_versions
                WHERE organization_id=:org AND document_id=:doc
                """,scope,document).param("object",object).param("key",requestKey).update();
    }

    @Override
    public List<Version> history(Scope scope, UUID document, int limit, int offset) {
        return versionQuery(VERSION + VERSION_ROWS + " ORDER BY v.version_number DESC LIMIT :limit OFFSET :offset",scope,document)
                .param("limit",limit).param("offset",offset).query(Version.class).list();
    }

    @Override
    public Optional<Version> version(Scope scope, UUID document, UUID version) {
        return versionQuery(VERSION + VERSION_ROWS + " AND v.version_id=:version",scope,document)
                .param("version",version).query(Version.class).optional();
    }

    @Override
    public Optional<FileLocation> versionFile(Scope scope, UUID document, UUID version) {
        return versionQuery("SELECT b.organization_id,b.id,b.storage_provider,b.content_key AS storage_key " + VERSION_ROWS
                + " AND v.version_id=:version",scope,document).param("version",version).query(FileLocation.class).optional();
    }

    @Override
    public void renameDocument(Scope scope, UUID id, String name) {
        owned("UPDATE dms.documents SET filename=:name, modified_at=now() WHERE @owned AND id=:id AND status='AVAILABLE'",scope)
                .param("id",id).param("name",name).update();
    }

    private JdbcClient.StatementSpec assignments(String sql, Scope scope, Resource kind, UUID id) {
        String column = kind == Resource.folders ? "folder_id" : "document_id";
        return jdbc.sql(sql.replace("@resource", column)).param("org",scope.organization()).param("id",id);
    }

    @Override
    public void setGrant(Scope scope, Resource kind, UUID id, Subject type, UUID subject, int rights, boolean owner,
                         boolean legacy, OffsetDateTime expiresAt, boolean download) {
        if (!owner && rights>0) {
            // A delegate can only pass on access while their direct authority lasts.
            var ceiling = assignments("""
                    SELECT expires_at FROM dms.resource_grants WHERE organization_id=:org AND @resource=:id
                    AND member_id=:actor AND NOT delegated AND (rights & 24)<>0
                    AND (expires_at IS NULL OR expires_at>statement_timestamp())
                    """,scope,kind,id).param("actor",scope.actor()).query((rs,n)->new Ceiling(
                        rs.getObject(1,OffsetDateTime.class))).optional().orElseThrow(()->new Rejected(Failure.HIDDEN));
            if (ceiling.until()!=null && (expiresAt==null || expiresAt.isAfter(ceiling.until()))) expiresAt=ceiling.until();
        }
        var current = assignments("""
                SELECT rights, issuer_id, delegated, expires_at, allow_download,
                       expires_at IS DISTINCT FROM CAST(:expiry AS timestamptz) AS expiry_changed
                FROM dms.resource_grants
                WHERE organization_id=:org AND @resource=:id AND subject_type=:type AND subject_id=:subject AND rights>0
                """, scope,kind,id).param("type",type.name()).param("subject",subject)
                .param("expiry",expiresAt).query(Existing.class).optional();
        if (current.isPresent()) {
            var grant = current.get();
            // The compatibility body has no fields to express either restriction.
            if (legacy && rights != 0 && (grant.expiresAt() != null || !grant.allowDownload())) {
                throw new Rejected(Failure.CONFLICT);
            }
            if (!owner && (!grant.delegated() || !grant.issuerId().equals(scope.actor()))) throw new Rejected(Failure.HIDDEN);
            if (owner && type == Subject.USER && (grant.rights()!=rights || grant.expiryChanged())) {
                // Invalidate dependent shares atomically when their authority changes.
                assignments("""
                        UPDATE dms.resource_grants SET rights=0
                        WHERE organization_id=:org AND @resource=:id AND issuer_id=:subject AND delegated AND rights>0
                        """,scope,kind,id).param("subject",subject).update();
            }
        }
        if (rights == 0) {
            assignments("""
                    UPDATE dms.resource_grants SET rights=0
                    WHERE organization_id=:org AND @resource=:id AND subject_type=:type AND subject_id=:subject
                    """,scope,kind,id).param("type",type.name()).param("subject",subject).update();
            return;
        }

        String eligible = switch (type) {
            case USER -> """
                    SELECT 1 FROM dms.organization_memberships m JOIN dms.users u ON u.id=m.user_id
                    WHERE m.organization_id=:org AND m.user_id=:subject AND m.active AND u.enabled
                    """;
            case TEAM -> """
                    SELECT 1 FROM dms.teams t JOIN dms.departments d ON d.organization_id=t.organization_id AND d.id=t.department_id
                    WHERE t.organization_id=:org AND t.id=:subject AND t.active AND d.active
                    """;
            case DEPARTMENT -> "SELECT 1 FROM dms.departments WHERE organization_id=:org AND id=:subject AND active";
            case ORGANIZATION -> "SELECT 1 WHERE CAST(:org AS uuid)=CAST(:subject AS uuid)";
        };
        int count = assignments("""
                INSERT INTO dms.resource_grants(organization_id,@resource,subject_type,subject_id,issuer_id,delegated,rights,expires_at,allow_download)
                SELECT :org,:id,:type,:subject,:actor,:delegated,:rights,:expires,:download WHERE EXISTS (@eligible)
                ON CONFLICT (organization_id,document_id,folder_id,subject_type,subject_id)
                DO UPDATE SET rights=excluded.rights,issuer_id=excluded.issuer_id,delegated=excluded.delegated,
                    expires_at=excluded.expires_at,allow_download=excluded.allow_download
                """.replace("@eligible",eligible),scope,kind,id)
                .param("subject",subject).param("type",type.name()).param("actor",scope.actor())
                .param("expires",expiresAt).param("download",download).param("delegated",!owner).param("rights",rights).update();
        if (count!=1) throw new Rejected(Failure.HIDDEN);
    }

    private record Ceiling(OffsetDateTime until) { }
    private record Existing(int rights, UUID issuerId, boolean delegated, OffsetDateTime expiresAt,
                            boolean allowDownload, boolean expiryChanged) { }

    @Override
    public List<Grant> grants(Scope scope, Resource kind, UUID id, boolean owner, boolean legacy, int limit, int offset) {
        return assignments("""
                SELECT g.subject_type,g.subject_id,coalesce(u.email,t.name,d.name,'All organization members') AS label,
                       g.rights,(:owner OR (g.delegated AND g.issuer_id=:actor)) AS editable,g.delegated,g.expires_at,g.allow_download
                FROM dms.resource_grants g
                LEFT JOIN dms.users u ON u.id=g.member_id
                LEFT JOIN dms.teams t ON t.organization_id=g.organization_id AND t.id=g.team_id
                LEFT JOIN dms.departments d ON d.organization_id=g.organization_id AND d.id=g.department_id
                WHERE g.organization_id=:org AND g.@resource=:id AND g.rights>0
                  AND (g.expires_at IS NULL OR g.expires_at>statement_timestamp())
                  AND (NOT :legacy OR g.subject_type='USER')
                  AND (g.member_id IS NULL OR u.enabled)
                  AND (g.team_id IS NULL OR t.active) AND (g.department_id IS NULL OR d.active)
                ORDER BY g.subject_type,g.subject_id LIMIT :limit OFFSET :offset
                """,scope,kind,id).param("owner",owner).param("actor",scope.actor()).param("legacy",legacy)
                .param("limit",limit).param("offset",offset).query(Grant.class).list();
    }

    private void transitionToDeleting(Scope scope, UUID id, OffsetDateTime retryAt, String state) {
        owned("""
                UPDATE dms.documents SET status = 'DELETING', cleanup_after = :retryAt, modified_at = CURRENT_TIMESTAMP
                WHERE @owned AND id = :id AND status = :state
                """, scope).param("id", id).param("retryAt", retryAt).param("state", state).update();
    }

    @Override
    public Optional<FileLocation> claimCleanup(OffsetDateTime now) {
        return jdbc.sql("SELECT " + LOCATION + """
                 FROM dms.documents WHERE status IN ('UPLOADING', 'DELETING') AND cleanup_after <= :now
                 ORDER BY cleanup_after, organization_id, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).param("now", now).query(FileLocation.class).optional();
    }

    @Override
    public Optional<FileLocation> claimDeletion(Scope scope, UUID id, OffsetDateTime now) {
        return owned("SELECT " + LOCATION + """
                 FROM dms.documents WHERE @owned AND id = :id
                   AND status = 'DELETING' AND cleanup_after <= :now FOR UPDATE SKIP LOCKED
                """, scope).param("id", id).param("now", now).query(FileLocation.class).optional();
    }

    @Override
    public void markCleanup(FileLocation object, boolean deleted, OffsetDateTime retryAt) {
        jdbc.sql("""
                UPDATE dms.documents SET status = :status, cleanup_after = :retryAt, modified_at = CURRENT_TIMESTAMP
                WHERE organization_id = :org AND id = :id AND status IN ('UPLOADING', 'DELETING')
                """).param("status", deleted ? "DELETED" : "DELETING").param("retryAt", retryAt)
                .param("org", object.organizationId()).param("id", object.id()).update();
    }
}
