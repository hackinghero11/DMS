package com.dms.document.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class DocumentModels {
    private DocumentModels() { }

    public record Scope(UUID organization, UUID owner) { }
    public record Folder(UUID id, UUID parentId, String name) { }
    public record Item(UUID id, UUID folderId, String filename, String originalFilename,
                       String contentType, long sizeBytes, String sha256,
                       OffsetDateTime createdAt, OffsetDateTime modifiedAt, String status, String permission) { }
    public record Version(UUID id, int versionNumber, String filename, String contentType, long sizeBytes,
                          String sha256, OffsetDateTime createdAt) { }
    public enum Permission { READ, EDIT }
    public record Grant(UUID userId, String email, Permission permission) { }
    public record Page<T>(List<T> items, Integer nextOffset) {
        public static <T> Page<T> from(List<T> items, int limit, int offset) {
            if (items.size() <= limit) return new Page<>(items, null);
            int next = offset + limit;
            return new Page<>(items.subList(0, limit), next <= 1_000_000 ? next : null);
        }
    }
    public record FileLocation(UUID organizationId, UUID id, StorageService.Provider storageProvider, UUID storageKey) { }
    public enum Sort { NAME, NEWEST, OLDEST, SIZE }
    public enum Failure { HIDDEN, INVALID, CONFLICT, TOO_LARGE, UNSUPPORTED }

    public static final class Rejected extends RuntimeException {
        private final Failure failure;
        public Rejected(Failure failure) { super(failure.name()); this.failure = failure; }
        public Failure failure() { return failure; }
    }
}
