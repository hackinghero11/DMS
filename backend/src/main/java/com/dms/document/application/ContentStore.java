package com.dms.document.application;

import com.dms.document.application.DocumentModels.FileLocation;
import java.util.Optional;
import java.util.UUID;

/** Lock transitions in short transactions. Revalidate pending work after storage I/O. */
public interface ContentStore {
    record Pending(UUID organizationId, UUID id, StorageService.Provider provider,
                   UUID key, String sha256, long sizeBytes) {
        public FileLocation at(UUID object) { return new FileLocation(organizationId,id,provider,object); }
    }
    Optional<Pending> claim();
    Optional<UUID> canonical(Pending job);
    boolean lockPending(Pending job);
    void promote(Pending job);
    void consolidate(Pending job, UUID target);
    boolean tracked(FileLocation object);
    Optional<FileLocation> retired();
    void finish(FileLocation object);
    void defer(FileLocation object);
    void expireLinks();
}
