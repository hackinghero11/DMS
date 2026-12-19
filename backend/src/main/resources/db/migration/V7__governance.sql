-- Existing documents keep their access. Higher tiers may never inherit folder rights.
ALTER TABLE dms.documents
    ADD COLUMN classification varchar(12) NOT NULL DEFAULT 'INTERNAL'
        CHECK (classification IN ('PUBLIC','INTERNAL','CONFIDENTIAL','RESTRICTED')),
    ADD COLUMN tags text[] NOT NULL DEFAULT '{}' CHECK (cardinality(tags)<=12),
    ADD CHECK (folder_id IS NULL OR classification IN ('PUBLIC','INTERNAL'));
CREATE INDEX available_class ON dms.documents(organization_id,classification,id) WHERE status='AVAILABLE';
CREATE INDEX available_owner ON dms.documents(organization_id,owner_id,created_at,id) WHERE status='AVAILABLE';
CREATE INDEX available_modified ON dms.documents(organization_id,modified_at,id) WHERE status='AVAILABLE';
CREATE INDEX available_type ON dms.documents(organization_id,content_type,id) WHERE status='AVAILABLE';
CREATE INDEX available_tags ON dms.documents USING gin(tags) WHERE status='AVAILABLE';
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;
CREATE INDEX available_names ON dms.documents USING gin(lower(filename) public.gin_trgm_ops) WHERE status='AVAILABLE';

-- Fail closed even if another writer bypasses the grant service.
CREATE FUNCTION dms.check_classified_grant() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE tier text;
BEGIN
    SELECT classification INTO tier FROM dms.documents
    WHERE organization_id=NEW.organization_id AND id=NEW.document_id FOR UPDATE;
    IF tier='RESTRICTED' OR (tier='CONFIDENTIAL' AND
        (NEW.subject_type<>'USER' OR NEW.delegated OR (NEW.rights & 24)<>0)) THEN
        RAISE EXCEPTION 'Incompatible grant';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER classified_grant BEFORE INSERT OR UPDATE ON dms.resource_grants
FOR EACH ROW WHEN (NEW.document_id IS NOT NULL AND NEW.rights>0)
EXECUTE FUNCTION dms.check_classified_grant();

-- Authentication is tenant-independent. Never assign a guessed tenant to an event.
ALTER TABLE dms.organization_events
    ALTER COLUMN organization_id DROP NOT NULL,
    ALTER COLUMN actor_id DROP NOT NULL,
    ADD COLUMN request_id uuid,
    ADD COLUMN outcome varchar(8) NOT NULL DEFAULT 'SUCCESS' CHECK (outcome IN ('SUCCESS','DENIED','FAILURE')),
    ADD COLUMN resource_type text GENERATED ALWAYS AS (
        CASE WHEN action LIKE 'DOCUMENT#_%' ESCAPE '#' OR action IN ('VERSION_ADDED','DOWNLOAD_AUTHORIZED') THEN 'documents'
             WHEN action LIKE 'FOLDER#_%' ESCAPE '#' THEN 'folders'
             WHEN organization_id IS NULL THEN 'security'
             ELSE 'organization' END) STORED;
CREATE INDEX events_by_action ON dms.organization_events(organization_id,action,occurred_at DESC,id DESC);
CREATE INDEX events_by_actor ON dms.organization_events(organization_id,actor_id,occurred_at DESC,id DESC);
CREATE FUNCTION dms.protect_audit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Audit events are append only';
END $$;
CREATE TRIGGER immutable_events BEFORE UPDATE OR DELETE OR TRUNCATE ON dms.organization_events
FOR EACH STATEMENT EXECUTE FUNCTION dms.protect_audit();
