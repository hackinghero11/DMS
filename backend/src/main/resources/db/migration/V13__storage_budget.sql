-- NULL inherits the deployment budget. Zero explicitly disables the logical cap.
ALTER TABLE dms.organizations ADD COLUMN storage_quota_bytes bigint CHECK (storage_quota_bytes >= 0);
CREATE INDEX storage_budget ON dms.documents(organization_id) INCLUDE (size_bytes)
    WHERE status <> 'DELETED';
CREATE INDEX version_payload_lookup ON dms.document_versions(organization_id,object_id,document_id);
