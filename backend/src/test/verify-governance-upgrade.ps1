# Run from the repository root against a disposable Compose stack only.
# The test uses the separate postgres database and rolls all changes back.
param([Parameter(Mandatory)][ValidatePattern('^[a-z0-9][a-z0-9_-]*$')][string]$Project)
$ErrorActionPreference = 'Stop'
$migrations = 'backend/src/main/resources/db/migration'
$base = (Get-Content "$migrations/V[12345]__*" -Raw) -join "`n"
$old = @'
WITH ids AS (SELECT gen_random_uuid() AS id FROM generate_series(1,4))
INSERT INTO dms.users(id,email,password_hash,created_at)
SELECT id,id::text||'@example.invalid',gen_random_uuid()::text,now() FROM ids;
INSERT INTO dms.organizations VALUES (gen_random_uuid(),'test',now());
INSERT INTO dms.organization_memberships(organization_id,user_id,role)
SELECT o.id,u.id,CASE WHEN row_number() OVER ()=1 THEN 'OWNER' ELSE 'MEMBER' END
FROM dms.organizations o CROSS JOIN dms.users u;
INSERT INTO dms.documents(organization_id,owner_id,id,filename,original_filename,storage_provider,storage_key,content_type,size_bytes,sha256,status)
SELECT organization_id,user_id,gen_random_uuid(),'one.txt','one.txt','LOCAL',gen_random_uuid(),'text/plain',42,repeat('a',64),'AVAILABLE'
FROM dms.organization_memberships WHERE role='OWNER';
INSERT INTO dms.document_versions(organization_id,document_id,object_id,version_number,submitted_by)
SELECT organization_id,id,id,1,owner_id FROM dms.documents;
INSERT INTO dms.document_grants
SELECT d.organization_id,d.id,m.user_id,CASE row_number() OVER () WHEN 1 THEN 'EDIT' WHEN 2 THEN 'READ' END
FROM dms.documents d JOIN dms.organization_memberships m USING(organization_id) WHERE role='MEMBER';
'@
$check = @'
DO $$
DECLARE
  row record;
BEGIN
  FOR row IN SELECT * FROM dms.legacy_document_grants LOOP
    IF coalesce((SELECT rights FROM dms.visible_documents(row.organization_id,row.user_id) WHERE id=row.document_id),0)
       <> (CASE row.permission WHEN 'EDIT' THEN 33 WHEN 'READ' THEN 1 ELSE 0 END) THEN
       RAISE EXCEPTION 'rights changed';
    END IF;
  END LOOP;
  IF (SELECT count(*) FROM dms.documents WHERE classification='INTERNAL' AND tags='{}')<>2 THEN RAISE EXCEPTION 'bad metadata'; END IF;
  IF NOT EXISTS (SELECT 1 FROM dms.document_versions WHERE version_id=object_id) THEN RAISE EXCEPTION 'version ID changed'; END IF;
  IF NOT EXISTS (SELECT 1 FROM dms.documents WHERE status='ARCHIVED' AND archived_at IS NOT NULL AND purge_at IS NULL)
    THEN RAISE EXCEPTION 'legacy archive not preserved'; END IF;
  IF EXISTS (SELECT 1 FROM dms.organizations WHERE external_sharing) THEN RAISE EXCEPTION 'unsafe external policy'; END IF;
  IF EXISTS (SELECT 1 FROM dms.organizations WHERE storage_quota_bytes IS NOT NULL) THEN
    RAISE EXCEPTION 'legacy tenant must inherit the deployment budget';
  END IF;
  BEGIN
    UPDATE dms.organizations SET storage_quota_bytes=-1;
    RAISE EXCEPTION 'negative storage budget accepted';
  EXCEPTION WHEN check_violation THEN NULL;
  END;
  IF (SELECT count(*) FROM dms.resource_grants)<>2 THEN RAISE EXCEPTION 'bad count'; END IF;
END $$;
DO $$
DECLARE blocked boolean := false;
BEGIN
  BEGIN
    UPDATE dms.organization_events SET outcome='SUCCESS' WHERE false;
  EXCEPTION WHEN raise_exception THEN
    blocked := SQLERRM='Audit events are append only';
  END;
  IF NOT blocked THEN RAISE EXCEPTION 'update trigger missing'; END IF;
  blocked := false;
  BEGIN
    DELETE FROM dms.organization_events WHERE false;
  EXCEPTION WHEN raise_exception THEN
    blocked := SQLERRM='Audit events are append only';
  END;
  IF NOT blocked THEN RAISE EXCEPTION 'delete trigger missing'; END IF;
END $$;
DO $$
BEGIN
  BEGIN
    UPDATE dms.document_versions SET created_at=created_at WHERE false;
    RAISE EXCEPTION 'version history update allowed';
  EXCEPTION WHEN raise_exception THEN
    IF SQLERRM <> 'Version history is append only' THEN RAISE; END IF;
  END;
END $$;
DO $$
BEGIN
  IF (SELECT count(*) FROM dms.stored_content WHERE refs=1 AND state='PENDING')<>2 OR
     EXISTS(SELECT 1 FROM dms.documents WHERE content_key IS DISTINCT FROM storage_key)
    THEN RAISE EXCEPTION 'physical content backfill failed'; END IF;
  IF (SELECT count(*) FROM dms.visible_documents((SELECT id FROM dms.organizations),
      (SELECT user_id FROM dms.organization_memberships WHERE role='OWNER')))<>1
    THEN RAISE EXCEPTION 'owner visibility changed'; END IF;
END $$;
DO $$
BEGIN
    BEGIN
        UPDATE dms.stored_content SET sha256=repeat('b',64);
        RAISE EXCEPTION 'physical checksum update allowed';
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM <> 'Payload identity is immutable' THEN RAISE; END IF;
    END;
    BEGIN
        UPDATE dms.documents SET storage_key=gen_random_uuid();
        RAISE EXCEPTION 'reservation key update allowed';
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM <> 'Payload identity is immutable' THEN RAISE; END IF;
    END;
END $$;
SELECT 'Populated V5 through V13 and append-only checks passed';
ROLLBACK;
'@
$script = @(
    "BEGIN; CREATE SCHEMA dms;"
    $base
    $old
    (Get-Content "$migrations/V6__*" -Raw)
    (Get-Content "$migrations/V7__*" -Raw)
    "INSERT INTO dms.documents(organization_id,owner_id,id,filename,original_filename,storage_provider,storage_key,content_type,size_bytes,sha256,status)
     SELECT organization_id,owner_id,gen_random_uuid(),filename,original_filename,storage_provider,gen_random_uuid(),content_type,size_bytes,sha256,'ARCHIVED' FROM dms.documents;"
    (Get-Content "$migrations/V8__*" -Raw)
    (Get-Content "$migrations/V9__*" -Raw)
    (Get-Content "$migrations/V10__*" -Raw)
    (Get-Content "$migrations/V11__*" -Raw)
    (Get-Content "$migrations/V12__*" -Raw)
    (Get-Content "$migrations/V13__*" -Raw)
    $check
) -join "`n"
$script | docker compose -p $Project exec -T postgres sh -ec 'psql -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres'
if ($LASTEXITCODE -ne 0) { throw 'Governance migration checks failed' }
