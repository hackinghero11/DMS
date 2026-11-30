CREATE TABLE dms.folders (
    organization_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    parent_id uuid,
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (organization_id, owner_id, id),
    FOREIGN KEY (organization_id, owner_id) REFERENCES dms.organization_memberships (organization_id, user_id),
    FOREIGN KEY (organization_id, owner_id, parent_id) REFERENCES dms.folders (organization_id, owner_id, id),
    CHECK (parent_id <> id)
);

CREATE UNIQUE INDEX private_folder_name
    ON dms.folders (organization_id, owner_id, parent_id, lower(name)) NULLS NOT DISTINCT WHERE active;

CREATE TABLE dms.documents (
    organization_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    id uuid NOT NULL,
    folder_id uuid,
    original_filename varchar(200) NOT NULL,
    filename varchar(200) NOT NULL,
    storage_provider varchar(5) NOT NULL CHECK (storage_provider IN ('LOCAL', 'S3')),
    storage_key uuid NOT NULL,
    content_type varchar(80) NOT NULL,
    size_bytes bigint NOT NULL CHECK (size_bytes > 0),
    sha256 char(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status varchar(10) NOT NULL CHECK (status IN ('UPLOADING', 'AVAILABLE', 'DELETING', 'DELETED')),
    cleanup_after timestamptz,
    PRIMARY KEY (organization_id, id),
    UNIQUE (storage_provider, storage_key),
    FOREIGN KEY (organization_id, owner_id) REFERENCES dms.organization_memberships (organization_id, user_id),
    FOREIGN KEY (organization_id, owner_id, folder_id) REFERENCES dms.folders (organization_id, owner_id, id),
    CHECK ((cleanup_after IS NOT NULL) = (status IN ('UPLOADING', 'DELETING')))
);

CREATE INDEX private_documents_by_folder
    ON dms.documents (organization_id, owner_id, folder_id, lower(filename), id)
    WHERE status IN ('AVAILABLE', 'UPLOADING');
CREATE INDEX private_documents_by_created
    ON dms.documents (organization_id, owner_id, created_at, id) WHERE status = 'AVAILABLE';
CREATE INDEX documents_for_cleanup
    ON dms.documents (cleanup_after, organization_id, id) WHERE status IN ('UPLOADING', 'DELETING');
