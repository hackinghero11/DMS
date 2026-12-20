-- V10's composite foreign key cascades changes into all referencing payloads.
-- Only the content_key pointer may move during consolidation. Physical identity,
-- the original reservation and the integrity metadata must never be rewritten.
CREATE FUNCTION dms.reject_payload_rewrite() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Payload identity is immutable' USING ERRCODE='23514';
END $$;

CREATE TRIGGER immutable_stored_content BEFORE UPDATE OF
    organization_id,provider,object_key,sha256,size_bytes ON dms.stored_content
FOR EACH ROW WHEN (
    (OLD.organization_id,OLD.provider,OLD.object_key,OLD.sha256,OLD.size_bytes)
    IS DISTINCT FROM
    (NEW.organization_id,NEW.provider,NEW.object_key,NEW.sha256,NEW.size_bytes)
) EXECUTE FUNCTION dms.reject_payload_rewrite();

CREATE TRIGGER immutable_payload BEFORE UPDATE OF
    organization_id,id,storage_provider,storage_key,sha256,size_bytes,content_type ON dms.documents
FOR EACH ROW WHEN (
    (OLD.organization_id,OLD.id,OLD.storage_provider,OLD.storage_key,OLD.sha256,OLD.size_bytes,OLD.content_type)
    IS DISTINCT FROM
    (NEW.organization_id,NEW.id,NEW.storage_provider,NEW.storage_key,NEW.sha256,NEW.size_bytes,NEW.content_type)
) EXECUTE FUNCTION dms.reject_payload_rewrite();
