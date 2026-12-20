package com.dms.document.infrastructure;

import java.util.Optional;
import java.util.UUID;
import com.dms.document.application.ContentStore;
import com.dms.document.application.DocumentModels.FileLocation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresContent implements ContentStore {
    private final JdbcClient jdbc;

    PostgresContent(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Pending> claim() {
        return jdbc.sql("""
            SELECT c.organization_id,d.id,c.provider,c.object_key AS key,c.sha256,c.size_bytes
            FROM dms.stored_content c JOIN dms.documents d
              ON d.organization_id=c.organization_id AND d.storage_provider=c.provider AND d.content_key=c.object_key
            WHERE c.state='PENDING' AND c.due_at<=now() AND d.status IN ('AVAILABLE','ARCHIVED','VERSION')
            ORDER BY c.due_at,c.object_key LIMIT 1 FOR UPDATE OF d,c SKIP LOCKED
            """).query(Pending.class).optional();
    }

    private JdbcClient.StatementSpec object(String sql, FileLocation file) {
        return jdbc.sql(sql).param("org",file.organizationId()).param("provider",file.storageProvider().name())
                .param("key",file.storageKey());
    }

    public Optional<UUID> canonical(Pending job) {
        return jdbc.sql("""
            SELECT object_key FROM dms.stored_content
            WHERE organization_id=:org AND provider=:provider AND sha256=:hash AND size_bytes=:size
              AND state='CANONICAL' FOR UPDATE
            """).param("org",job.organizationId()).param("provider",job.provider().name())
                .param("hash",job.sha256()).param("size",job.sizeBytes()).query(UUID.class).optional();
    }

    public boolean lockPending(Pending job) {
        // A competing purge or another worker may have completed during verification.
        return object("""
            SELECT 1 FROM dms.stored_content c JOIN dms.documents d
              ON d.organization_id=c.organization_id AND d.storage_provider=c.provider AND d.content_key=c.object_key
            WHERE c.organization_id=:org AND c.provider=:provider AND c.object_key=:key AND c.state='PENDING'
              AND d.id=:id AND d.status IN ('AVAILABLE','ARCHIVED','VERSION')
            FOR UPDATE OF d,c
            """,job.at(job.key())).param("id",job.id()).query(Integer.class).optional().isPresent();
    }

    public void promote(Pending job) {
        // Partial unique index arbitrates simultaneous first promotions. A loser
        // rolls back its claim and will find the winner on the next pass.
        requireOne(object("""
            UPDATE dms.stored_content SET state='CANONICAL',due_at=NULL
            WHERE organization_id=:org AND provider=:provider AND object_key=:key AND state='PENDING'
            """,job.at(job.key())).update());
    }

    public void consolidate(Pending job, UUID target) {
        requireOne(object("""
            UPDATE dms.stored_content SET refs=refs+1
            WHERE organization_id=:org AND provider=:provider AND object_key=:key AND state='CANONICAL'
            """,job.at(target)).update());
        requireOne(object("""
            UPDATE dms.documents SET content_key=:target
            WHERE organization_id=:org AND storage_provider=:provider AND content_key=:key AND id=:id
            """,job.at(job.key())).param("target",target).param("id",job.id()).update());
        // Allow readers that just resolved the former location to open their stream.
        requireOne(object("""
            UPDATE dms.stored_content SET state='RETIRED',refs=0,due_at=now()+interval '1 minute'
            WHERE organization_id=:org AND provider=:provider AND object_key=:key AND state='PENDING'
            """,job.at(job.key())).update());
    }

    public boolean tracked(FileLocation file) {
        return jdbc.sql("SELECT content_key IS NOT NULL FROM dms.documents WHERE organization_id=:org AND id=:id")
                .param("org",file.organizationId()).param("id",file.id()).query(Boolean.class).single();
    }

    public Optional<FileLocation> retired() {
        return jdbc.sql("""
            SELECT organization_id,object_key AS id,provider AS storage_provider,object_key AS storage_key
            FROM dms.stored_content c WHERE state='RETIRED' AND due_at<=now() AND refs=0
              AND NOT EXISTS (SELECT 1 FROM dms.documents d WHERE d.organization_id=c.organization_id
                 AND d.storage_provider=c.provider AND d.content_key=c.object_key)
            ORDER BY due_at,object_key LIMIT 1 FOR UPDATE OF c SKIP LOCKED
            """).query(FileLocation.class).optional();
    }

    public void finish(FileLocation file) {
        requireOne(object("""
            UPDATE dms.stored_content SET state='DELETED',due_at=NULL
            WHERE organization_id=:org AND provider=:provider AND object_key=:key AND state='RETIRED' AND refs=0
            """,file).update());
    }

    public void defer(FileLocation file) {
        requireOne(object("""
            UPDATE dms.stored_content SET due_at=now()+interval '5 minutes'
            WHERE organization_id=:org AND provider=:provider AND object_key=:key AND state IN ('PENDING','RETIRED')
            """,file).update());
    }

    public void expireLinks() {
        jdbc.sql("""
            WITH due AS (SELECT id FROM dms.share_links WHERE revoked_at IS NULL AND expires_at<=now()
                         ORDER BY expires_at,id LIMIT 100 FOR UPDATE SKIP LOCKED)
            UPDATE dms.share_links SET revoked_at=now(),password_hash=NULL WHERE id IN (SELECT id FROM due)
            """).update();
    }

    private static void requireOne(int count) {
        if (count!=1) throw new IllegalStateException("Content transition failed");
    }
}
