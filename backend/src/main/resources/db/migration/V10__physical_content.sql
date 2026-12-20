-- storage_key stays the immutable, unique reservation key. content_key is the
-- current physical reference. Each published payload row contributes one ref,
-- even if several restored revisions refer to that payload.
CREATE TABLE dms.stored_content (
    organization_id uuid NOT NULL REFERENCES dms.organizations(id),
    provider varchar(5) NOT NULL CHECK (provider IN ('LOCAL','S3')),
    object_key uuid NOT NULL,
    sha256 char(64) NOT NULL,
    size_bytes bigint NOT NULL CHECK (size_bytes>0),
    refs bigint NOT NULL,
    state text NOT NULL CHECK (state IN ('PENDING','CANONICAL','RETIRED','DELETED')),
    due_at timestamptz,
    PRIMARY KEY (organization_id,provider,object_key),
    UNIQUE (provider,object_key),
    UNIQUE (organization_id,provider,object_key,sha256,size_bytes),
    CHECK ((state='PENDING' AND refs=1) OR (state='CANONICAL' AND refs>0)
        OR (state IN ('RETIRED','DELETED') AND refs=0)),
    CHECK ((state IN ('PENDING','RETIRED'))=(due_at IS NOT NULL))
);
CREATE UNIQUE INDEX content_canonical ON dms.stored_content(organization_id,provider,sha256,size_bytes)
    WHERE state='CANONICAL';
CREATE INDEX content_work ON dms.stored_content(state,due_at,object_key) WHERE due_at IS NOT NULL;
ALTER TABLE dms.documents ADD COLUMN content_key uuid;
INSERT INTO dms.stored_content
SELECT organization_id,storage_provider,storage_key,sha256,size_bytes,1,'PENDING',now()
FROM dms.documents WHERE status IN ('AVAILABLE','ARCHIVED','VERSION');
UPDATE dms.documents SET content_key=storage_key WHERE status IN ('AVAILABLE','ARCHIVED','VERSION');
ALTER TABLE dms.documents ADD FOREIGN KEY (organization_id,storage_provider,content_key,sha256,size_bytes)
    REFERENCES dms.stored_content(organization_id,provider,object_key,sha256,size_bytes) ON UPDATE CASCADE,
    ADD CHECK (status NOT IN ('AVAILABLE','ARCHIVED','VERSION') OR content_key IS NOT NULL);
CREATE INDEX document_content_refs ON dms.documents(organization_id,storage_provider,content_key)
    WHERE content_key IS NOT NULL;

-- Publishing always does the same work, independent of previous uploads.
-- No synchronous lookup of another user's checksum or object.
CREATE FUNCTION dms.track_payload() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status='UPLOADING' AND NEW.status IN ('AVAILABLE','VERSION') THEN
        INSERT INTO dms.stored_content
        VALUES(NEW.organization_id,NEW.storage_provider,NEW.storage_key,NEW.sha256,NEW.size_bytes,1,'PENDING',now());
        NEW.content_key := NEW.storage_key;
    ELSIF NEW.status='DELETED' AND OLD.content_key IS NOT NULL THEN
        UPDATE dms.stored_content SET refs=refs-1,
            state=CASE WHEN refs=1 THEN 'RETIRED' ELSE state END,
            due_at=CASE WHEN refs=1 THEN now() ELSE due_at END
        WHERE organization_id=OLD.organization_id AND provider=OLD.storage_provider
          AND object_key=OLD.content_key AND refs>0;
        IF NOT FOUND THEN RAISE EXCEPTION 'Missing content reference'; END IF;
        NEW.content_key := NULL;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER track_payload BEFORE UPDATE OF status ON dms.documents
FOR EACH ROW WHEN (NEW.status IS DISTINCT FROM OLD.status) EXECUTE FUNCTION dms.track_payload();

CREATE INDEX expired_link_work ON dms.share_links(expires_at,id) WHERE revoked_at IS NULL;

-- Every security or catalog mutation advances this transactionally. Old Redis
-- keys expire naturally, even if Redis was unavailable at commit.
ALTER TABLE dms.organizations ADD COLUMN catalog_revision bigint NOT NULL DEFAULT 0;
CREATE FUNCTION dms.invalidate_catalog() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE dms.organizations SET catalog_revision=catalog_revision+1 WHERE id=NEW.organization_id;
    RETURN NEW;
END $$;
CREATE TRIGGER invalidate_catalog AFTER INSERT ON dms.organization_events
FOR EACH ROW WHEN (NEW.organization_id IS NOT NULL AND NEW.outcome='SUCCESS'
    AND NEW.action NOT IN ('DOWNLOAD_AUTHORIZED','DOCUMENT_LINK_DOWNLOAD','DOCUMENT_LINK_OPENED',
        'DOCUMENT_RETENTION_EXPIRED','AUDIT_EXPORTED'))
EXECUTE FUNCTION dms.invalidate_catalog();
