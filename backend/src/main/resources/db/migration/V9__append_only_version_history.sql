-- Version rows are append-only. Purge updates the underlying object rows, not history.
REVOKE UPDATE ON dms.document_versions FROM PUBLIC;
DO $$
DECLARE
    grantee_name text;
BEGIN
    FOR grantee_name IN
        SELECT grantee FROM information_schema.role_table_grants
        WHERE table_schema='dms' AND table_name='document_versions'
          AND privilege_type='UPDATE' AND grantee<>current_user
    LOOP
        EXECUTE format('REVOKE UPDATE ON dms.document_versions FROM %I', grantee_name);
    END LOOP;
END $$;

CREATE FUNCTION dms.protect_version_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Version history is append only';
END $$;
CREATE TRIGGER immutable_versions BEFORE UPDATE OR DELETE OR TRUNCATE ON dms.document_versions
FOR EACH STATEMENT EXECUTE FUNCTION dms.protect_version_history();
