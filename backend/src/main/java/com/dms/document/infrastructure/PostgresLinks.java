package com.dms.document.infrastructure;

import java.time.OffsetDateTime;
import java.util.*;
import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.ShareLinks.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresLinks implements Store {
    private final JdbcClient db;
    PostgresLinks(JdbcClient db) { this.db=db; }

    public void lock(UUID org) {
        db.sql("SELECT id FROM dms.organizations WHERE id=:org FOR SHARE").param("org",org).query(UUID.class).single();
    }

    private JdbcClient.StatementSpec scoped(String sql, Scope scope, UUID doc) {
        return db.sql(sql).param("org",scope.organization()).param("doc",doc).param("actor",scope.actor());
    }

    public void insert(Scope scope, UUID doc, UUID id, byte[] digest, String hash, OffsetDateTime until,
                       boolean external, boolean download) {
        scoped("""
                INSERT INTO dms.share_links(id,organization_id,document_id,issuer_id,token_hash,
                    password_hash,external,allow_download,expires_at)
                VALUES (:id,:org,:doc,:actor,:digest,:hash,:external,:download,:until)
                """,scope,doc).param("id",id).param("digest",digest).param("hash",hash)
                .param("external",external).param("download",download).param("until",until).update();
    }

    public boolean revoke(Scope scope, UUID doc, UUID id) {
        return scoped("""
                UPDATE dms.share_links SET revoked_at=clock_timestamp()
                WHERE organization_id=:org AND document_id=:doc AND issuer_id=:actor AND id=:id AND revoked_at IS NULL
                """,scope,doc).param("id",id).update()==1;
    }

    public List<Link> list(Scope scope, UUID doc, int limit, int offset) {
        return scoped("""
                SELECT id,expires_at,external,allow_download,(password_hash IS NOT NULL) AS protected_by_password
                FROM dms.share_links WHERE organization_id=:org AND document_id=:doc AND issuer_id=:actor
                  AND revoked_at IS NULL AND expires_at>statement_timestamp()
                ORDER BY expires_at,id LIMIT :limit OFFSET :offset
                """,scope,doc).param("limit",limit).param("offset",offset).query(Link.class).list();
    }

    public Optional<Target> resolve(byte[] digest, UUID actor) {
        return db.sql("""
                SELECT l.organization_id,l.document_id,l.external,l.id AS link_id,l.password_hash,l.allow_download
                FROM dms.share_links l
                JOIN dms.organizations o ON o.id=l.organization_id
                JOIN dms.documents d ON d.organization_id=o.id AND d.id=l.document_id AND d.owner_id=l.issuer_id
                JOIN dms.organization_memberships issuer ON issuer.organization_id=o.id AND issuer.user_id=l.issuer_id
                JOIN dms.users u ON u.id=issuer.user_id
                WHERE l.token_hash=:digest AND l.revoked_at IS NULL AND l.expires_at>statement_timestamp()
                  AND d.status='AVAILABLE' AND issuer.active AND u.enabled
                  AND ((l.external AND o.external_sharing AND d.classification='PUBLIC')
                    OR (NOT l.external AND d.classification IN ('PUBLIC','INTERNAL') AND EXISTS (
                        SELECT 1 FROM dms.organization_memberships m JOIN dms.users a ON a.id=m.user_id
                        WHERE m.organization_id=o.id AND m.user_id=:actor AND m.active AND a.enabled)))
                """).param("digest",digest).param("actor",actor).query(Target.class).optional();
    }

    private JdbcClient.StatementSpec current(Target target, String fields) {
        return db.sql("SELECT "+fields+"""
                 FROM dms.documents d JOIN dms.document_versions v
                   ON v.organization_id=d.organization_id AND v.document_id=d.id
                 JOIN dms.documents b ON b.organization_id=v.organization_id AND b.id=v.object_id
                 JOIN dms.share_links l ON l.organization_id=d.organization_id AND l.document_id=d.id
                 WHERE d.organization_id=:org AND d.id=:doc AND d.status='AVAILABLE'
                   AND l.id=:link AND l.revoked_at IS NULL AND l.expires_at>statement_timestamp()
                 ORDER BY v.version_number DESC LIMIT 1
                """).param("org",target.organizationId()).param("doc",target.documentId()).param("link",target.linkId());
    }

    public Optional<Info> info(Target target) {
        return current(target,"d.filename,b.content_type,b.size_bytes,l.allow_download").query(Info.class).optional();
    }

    public Optional<FileLocation> location(Target target) {
        return current(target,"b.organization_id,b.id,b.storage_provider,b.content_key AS storage_key").query(FileLocation.class).optional();
    }
}
