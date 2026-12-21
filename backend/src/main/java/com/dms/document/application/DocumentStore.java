package com.dms.document.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dms.document.application.DocumentModels.FileLocation;
import com.dms.document.application.DocumentModels.Folder;
import com.dms.document.application.DocumentModels.Item;
import com.dms.document.application.DocumentModels.Scope;
import com.dms.document.application.DocumentModels.Sort;

public interface DocumentStore {
    boolean fitsBudget(UUID organization, long defaultLimit, long bytes);
    long ownedBytes(Scope scope);
    Optional<Folder> folder(Scope scope, UUID id);
    List<Folder> folders(Scope scope, UUID parent, boolean shared, int limit, int offset);
    List<Folder> breadcrumbs(Scope scope, UUID folder);
    int subtreeHeight(Scope scope, UUID root);
    void insertFolder(Scope scope, UUID id, UUID parent, String name);
    void updateFolder(Scope scope, UUID id, UUID parent, String name);
    boolean folderHasContents(Scope scope, UUID id);
    void deactivateFolder(Scope scope, UUID id);

    Optional<Item> document(Scope scope, UUID id);
    Optional<DocumentModels.DownloadSource> downloadSource(Scope scope, UUID id);
    List<Item> documents(Scope scope, UUID folder, String search, DocumentModels.Filters filters, Sort sort, boolean shared, int limit, int offset);
    void reserve(Scope scope, FileLocation object, UUID folder, String filename,
                 String type, long size, String checksum, OffsetDateTime deadline);
    boolean lockUpload(Scope scope, UUID id, OffsetDateTime now);
    boolean publish(Scope scope, UUID id, OffsetDateTime now);
    void updateDocument(Scope scope, UUID id, UUID folder, String name);
    void abandonUpload(Scope scope, UUID id, OffsetDateTime retryAt);
    void archive(Scope scope, UUID id, int days);
    List<DocumentModels.Trash> trash(Scope scope, int limit, int offset);
    List<DocumentModels.Activity> activity(Scope scope, int limit, int offset);
    boolean recover(Scope scope, UUID id, OffsetDateTime archivedAt);
    boolean purge(Scope scope, UUID id, boolean expired, OffsetDateTime archivedAt);
    boolean expireOne();
    void restoreVersion(Scope scope, UUID document, UUID version, UUID newId);
    void addVersion(Scope scope, UUID document, UUID object, UUID requestKey);
    Optional<DocumentModels.Version> replay(Scope scope, UUID document, UUID key);
    List<DocumentModels.Version> history(Scope scope, UUID document, int limit, int offset);
    Optional<DocumentModels.Version> version(Scope scope, UUID document, UUID version);
    Optional<FileLocation> versionFile(Scope scope, UUID document, UUID version);
    Optional<DocumentModels.Access> access(Scope scope, DocumentModels.Resource kind, UUID id);
    void setGrant(Scope scope, DocumentModels.Resource kind, UUID id, DocumentModels.Subject type,
                  UUID subject, int rights, boolean owner, boolean legacy, OffsetDateTime expiresAt, boolean download);
    List<DocumentModels.Grant> grants(Scope scope, DocumentModels.Resource kind, UUID id,
                                     boolean owner, boolean legacy, int limit, int offset);
    int govern(Scope scope, UUID id, DocumentModels.Classification classification, List<String> tags);
    void renameDocument(Scope scope, UUID id, String name);
    Optional<FileLocation> claimCleanup(OffsetDateTime now);
    Optional<FileLocation> claimDeletion(Scope scope, UUID id, OffsetDateTime now);
    void markCleanup(FileLocation object, boolean deleted, OffsetDateTime retryAt);
}
