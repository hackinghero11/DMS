-- Operator only. Counts bytes, not object locators or file names.
WITH logical AS (
 SELECT organization_id,
   sum(size_bytes) FILTER (WHERE status IN ('AVAILABLE','VERSION','ARCHIVED')) published,
   sum(size_bytes) FILTER (WHERE status IN ('UPLOADING','DELETING')) reserved
 FROM dms.documents WHERE status <> 'DELETED' GROUP BY organization_id
), physical AS (
 SELECT organization_id,
   sum(size_bytes) FILTER (WHERE state IN ('CANONICAL','PENDING')) live,
   sum(size_bytes) FILTER (WHERE state='RETIRED') awaiting_delete,
   min(due_at) oldest_due
 FROM dms.stored_content WHERE state <> 'DELETED' GROUP BY organization_id
)
SELECT o.id, o.storage_quota_bytes AS override_bytes, coalesce(l.published,0) logical_bytes,
 coalesce(l.reserved,0) reserved_bytes, coalesce(p.live,0) physical_bytes,
 coalesce(p.awaiting_delete,0) retiring_bytes,p.oldest_due
FROM dms.organizations o LEFT JOIN logical l ON l.organization_id=o.id
LEFT JOIN physical p ON p.organization_id=o.id;
