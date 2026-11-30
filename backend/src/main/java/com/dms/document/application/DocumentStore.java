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
    Optional<Folder> folder(Scope scope, UUID id);
    List<Folder> folders(Scope scope, UUID parent, int limit, int offset);
    List<Folder> breadcrumbs(Scope scope, UUID folder);
    int subtreeHeight(Scope scope, UUID root);
    void insertFolder(Scope scope, UUID id, UUID parent, String name);
    void updateFolder(Scope scope, UUID id, UUID parent, String name);
    boolean folderHasContents(Scope scope, UUID id);
    void deactivateFolder(Scope scope, UUID id);

    Optional<Item> document(Scope scope, UUID id);
    Optional<FileLocation> availableFile(Scope scope, UUID id);
    List<Item> documents(Scope scope, UUID folder, String search, Sort sort, int limit, int offset);
    void reserve(Scope scope, FileLocation object, UUID folder, String filename,
                 String type, long size, String checksum, OffsetDateTime deadline);
    boolean lockUpload(Scope scope, UUID id, OffsetDateTime now);
    boolean publish(Scope scope, UUID id, OffsetDateTime now);
    void updateDocument(Scope scope, UUID id, UUID folder, String name);
    void abandonUpload(Scope scope, UUID id, OffsetDateTime retryAt);
    void deleteDocument(Scope scope, UUID id, OffsetDateTime retryAt);
    Optional<FileLocation> claimCleanup(OffsetDateTime now);
    Optional<FileLocation> claimDeletion(Scope scope, UUID id, OffsetDateTime now);
    void markCleanup(FileLocation object, boolean deleted, OffsetDateTime retryAt);
}
