package com.dms.document.infrastructure;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.DocumentStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresDocuments implements DocumentStore {
    private static final String OWNED = " organization_id = :org AND owner_id = :owner ";
    private static final String ITEM = """
            id, folder_id, filename, original_filename, content_type, size_bytes, sha256, created_at, modified_at, status, permission
            """;
    private static final String LOCATION = "organization_id, id, storage_provider, storage_key";

    private final JdbcClient jdbc;

    PostgresDocuments(JdbcClient jdbc) { this.jdbc = jdbc; }

    private JdbcClient.StatementSpec owned(String sql, Scope scope) {
        return jdbc.sql(sql.replace("@owned", OWNED)).param("org", scope.organization()).param("owner", scope.owner());
    }

    @Override
    public Optional<Folder> folder(Scope scope, UUID id) {
        return owned("SELECT id, parent_id, name FROM dms.folders WHERE @owned AND id = :id AND active", scope)
                .param("id", id).query(Folder.class).optional();
    }

    @Override
    public List<Folder> folders(Scope scope, UUID parent, int limit, int offset) {
        return owned("""
                SELECT id, parent_id, name FROM dms.folders
                WHERE @owned AND active AND parent_id IS NOT DISTINCT FROM CAST(:parent AS uuid)
                ORDER BY lower(name), id LIMIT :limit OFFSET :offset
                """, scope).param("parent", parent).param("limit", limit).param("offset", offset)
                .query(Folder.class).list();
    }

    @Override
    public List<Folder> breadcrumbs(Scope scope, UUID folder) {
        return owned("""
                WITH RECURSIVE tree AS (
                    SELECT id, parent_id, name, 1 AS depth FROM dms.folders
                    WHERE @owned AND id = :id AND active
                    UNION ALL
                    SELECT f.id, f.parent_id, f.name, tree.depth + 1 FROM dms.folders f
                    JOIN tree ON f.id = tree.parent_id
                    WHERE @owned AND f.active AND tree.depth < 32
                )
                SELECT id, parent_id, name FROM tree ORDER BY depth DESC
                """, scope).param("id", folder).query(Folder.class).list();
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
                    """).param("org", scope.organization()).param("owner", scope.owner()).param("id", id)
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
        return jdbc.sql(sql.replace("@visible", " dms.visible_documents WHERE organization_id=:org AND actor_id=:actor "))
                .param("org",scope.organization()).param("actor",scope.owner());
    }

    @Override
    public Optional<Item> document(Scope scope, UUID id) {
        return visible("SELECT " + ITEM + " FROM @visible AND id=:id", scope)
                .param("id", id).query(Item.class).optional();
    }

    @Override
    public Optional<FileLocation> availableFile(Scope scope, UUID id) {
        return visible("SELECT " + LOCATION + " FROM @visible AND id=:id", scope)
                .param("id", id).query(FileLocation.class).optional();
    }

    @Override
    public List<Item> documents(Scope scope, UUID folder, String search, Sort sort, int limit, int offset) {
        String criteria = search.isEmpty() ? "folder_id IS NOT DISTINCT FROM CAST(:folder AS uuid)"
                : "position(lower(:search) in lower(filename)) > 0";
        String order = switch (sort) {
            case NAME -> "lower(filename), id";
            case NEWEST -> "created_at DESC, id DESC";
            case OLDEST -> "created_at, id";
            case SIZE -> "size_bytes DESC, id";
        };
        var query = visible("SELECT " + ITEM + " FROM @visible AND "
                + criteria + " ORDER BY " + order + " LIMIT :limit OFFSET :offset", scope)
                .param("limit", limit).param("offset", offset);
        if (search.isEmpty()) query.param("folder", folder);
        else query.param("search", search);
        return query.query(Item.class).list();
    }

    @Override
    public void reserve(Scope scope, FileLocation object, UUID folder, String filename,
                        String type, long size, String checksum, OffsetDateTime deadline) {
        jdbc.sql("""
                INSERT INTO dms.documents (organization_id, owner_id, id, folder_id, original_filename, filename,
                    storage_provider, storage_key, content_type, size_bytes, sha256, status, cleanup_after)
                VALUES (:org, :owner, :id, :folder, :name, :name, :provider, :key, :type, :size, :checksum, 'UPLOADING', :deadline)
                """).param("org", scope.organization()).param("owner", scope.owner())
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
    public void archive(Scope scope, UUID id) {
        owned("UPDATE dms.documents SET status='ARCHIVED',modified_at=now() WHERE @owned AND id=:id AND status='AVAILABLE'",scope)
                .param("id",id).update();
    }

    private static final String VERSION_ROWS = """
            FROM dms.document_versions v
            JOIN dms.documents b ON b.organization_id=v.organization_id AND b.id=v.object_id
            JOIN dms.visible_documents d ON d.organization_id=v.organization_id AND d.id=v.document_id
            WHERE v.organization_id=:org AND v.document_id=:doc AND d.actor_id=:actor
            """;
    private static final String VERSION = """
            SELECT v.object_id AS id,v.version_number,b.original_filename AS filename,b.content_type,b.size_bytes,b.sha256,v.created_at
            """;

    private JdbcClient.StatementSpec versionQuery(String sql, Scope scope, UUID document) {
        return jdbc.sql(sql).param("org",scope.organization()).param("actor",scope.owner()).param("doc",document);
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
                INSERT INTO dms.document_versions(organization_id,document_id,object_id,submitted_by,request_key,version_number)
                SELECT :org,:doc,:object,:actor,:key,coalesce(max(version_number),0)+1 FROM dms.document_versions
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
        return versionQuery(VERSION + VERSION_ROWS + " AND v.object_id=:version",scope,document)
                .param("version",version).query(Version.class).optional();
    }

    @Override
    public Optional<FileLocation> versionFile(Scope scope, UUID document, UUID version) {
        return versionQuery("SELECT b.organization_id,b.id,b.storage_provider,b.storage_key " + VERSION_ROWS
                + " AND v.object_id=:version",scope,document).param("version",version).query(FileLocation.class).optional();
    }

    @Override
    public void setGrant(Scope scope, UUID document, UUID recipient, Permission permission) {
        if (recipient.equals(scope.owner())) throw new Rejected(Failure.INVALID);
        if (permission==null) {
            jdbc.sql("UPDATE dms.document_grants SET permission=NULL WHERE organization_id=:org AND document_id=:doc AND user_id=:user")
                    .param("org",scope.organization()).param("doc",document).param("user",recipient).update();
            return;
        }
        int count=jdbc.sql("""
                INSERT INTO dms.document_grants(organization_id,document_id,user_id,permission)
                SELECT m.organization_id,:doc,m.user_id,:perm FROM dms.organization_memberships m JOIN dms.users u ON u.id=m.user_id
                WHERE m.organization_id=:org AND m.user_id=:user AND m.active AND u.enabled
                ON CONFLICT (organization_id,document_id,user_id) DO UPDATE SET permission=excluded.permission
                """).param("org",scope.organization()).param("doc",document).param("user",recipient)
                .param("perm",permission.name()).update();
        if (count==0) throw new Rejected(Failure.HIDDEN);
    }

    @Override
    public List<Grant> grants(Scope scope, UUID document, int limit, int offset) {
        return jdbc.sql("""
                SELECT g.user_id,u.email,g.permission FROM dms.document_grants g JOIN dms.users u ON u.id=g.user_id
                WHERE g.organization_id=:org AND g.document_id=:doc AND g.permission IS NOT NULL AND u.enabled
                ORDER BY g.user_id LIMIT :limit OFFSET :offset
                """).param("org",scope.organization()).param("doc",document).param("limit",limit).param("offset",offset)
                .query(Grant.class).list();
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
