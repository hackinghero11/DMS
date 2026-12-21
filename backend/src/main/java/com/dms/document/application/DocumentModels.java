package com.dms.document.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Arrays;
import java.util.Set;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

public final class DocumentModels {
    private DocumentModels() { }

    public record Scope(UUID organization, UUID actor) { }

    public enum Permission {
        READ(1), WRITE(2), DELETE(4), SHARE(8), MANAGE_PERMISSIONS(16), EDIT(32);

        public final int bit;
        Permission(int bit) { this.bit = bit; }

        static List<Permission> decode(int rights) {
            return Arrays.stream(values()).filter(p -> (rights & p.bit) != 0).toList();
        }

        public static int encode(Set<Permission> permissions) {
            int rights = READ.bit;
            for (Permission permission : permissions) rights |= permission.bit;
            return rights;
        }
    }

    public enum Subject { USER, TEAM, DEPARTMENT, ORGANIZATION }
    public enum Resource {
        folders, documents
    }

    public record Access(UUID ownerId, int rights, int directRights) {
        boolean allows(Permission permission) { return (rights & permission.bit) != 0; }
        public boolean ownedBy(Scope scope) { return ownerId.equals(scope.actor()); }
    }

    public interface Visible {
        boolean owned();
        @JsonIgnore int rights();
        @JsonProperty default List<Permission> permissions() { return Permission.decode(rights()); }
        @JsonProperty default String permission() {
            if (owned()) return "OWNER";
            return (rights() & (Permission.WRITE.bit | Permission.EDIT.bit)) != 0 ? "EDIT" : "READ";
        }
    }

    public record Folder(UUID id, UUID parentId, String name, boolean owned, @JsonIgnore int rights) implements Visible { }
    public enum Classification {
        PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED;
        boolean privateRoot() { return this == CONFIDENTIAL || this == RESTRICTED; }
    }
    public record Filters(@jakarta.validation.constraints.Size(max=32) String tag,
                          @jakarta.validation.constraints.Size(max=254) String owner,
                          @jakarta.validation.constraints.Size(max=80) String fileType,
                          Classification classification,
                          java.time.LocalDate createdFrom, java.time.LocalDate createdTo,
                          java.time.LocalDate modifiedFrom, java.time.LocalDate modifiedTo) {
        public boolean active() {
            return tag != null || owner != null || fileType != null || classification != null
                    || createdFrom != null || createdTo != null || modifiedFrom != null || modifiedTo != null;
        }
    }
    public record Item(UUID id, UUID folderId, String filename, String originalFilename,
                       String contentType, long sizeBytes, String sha256, OffsetDateTime createdAt,
                       OffsetDateTime modifiedAt, String status, boolean owned, @JsonIgnore int rights,
                       Classification classification, @JsonIgnore String tagText) implements Visible {
        @JsonProperty public boolean allowDownload() { return (rights & 64) == 0; }
        @JsonProperty public List<String> tags() {
            return tagText.isEmpty() ? List.of() : List.of(tagText.split(","));
        }
    }
    public record Trash(UUID id, String filename, OffsetDateTime archivedAt, OffsetDateTime purgeAt) { }
    public record Activity(UUID id, UUID documentId, String filename, String action, OffsetDateTime occurredAt) { }
    public record Version(UUID id, int versionNumber, String filename, String contentType, long sizeBytes,
                          String sha256, OffsetDateTime createdAt) { }
    public record Grant(Subject subjectType, UUID subjectId, String label, @JsonIgnore int rights,
                        boolean editable, boolean delegated, OffsetDateTime expiresAt, boolean allowDownload) {
        @JsonProperty public List<Permission> permissions() { return Permission.decode(rights); }
        @JsonProperty public UUID userId() { return subjectType == Subject.USER ? subjectId : null; }
        @JsonProperty public String email() { return subjectType == Subject.USER ? label : null; }
        @JsonProperty public String permission() { return (rights & 34) != 0 ? "EDIT" : "READ"; }
    }
    public record PermissionPage(List<Grant> items, Integer nextOffset, List<Permission> delegable) { }
    public record Usage(long ownedBytes, long maxUploadBytes) { }
    public record Page<T>(List<T> items, Integer nextOffset) {
        public static <T> Page<T> from(List<T> items, int limit, int offset) {
            if (items.size() <= limit) return new Page<>(items, null);
            int next = offset + limit;
            return new Page<>(items.subList(0, limit), next <= 1_000_000 ? next : null);
        }
    }
    // Internal projection, never returned from an HTTP handler.
    public record DownloadSource(String filename, String contentType, long sizeBytes, UUID organizationId,
                                 UUID id, StorageService.Provider storageProvider, UUID storageKey) {
        public FileLocation location() { return new FileLocation(organizationId,id,storageProvider,storageKey); }
    }
    public record FileLocation(UUID organizationId, UUID id, StorageService.Provider storageProvider, UUID storageKey) { }
    public enum Sort { NAME, NEWEST, OLDEST, SIZE }
    public enum Failure { QUOTA, HIDDEN, INVALID, CONFLICT, TOO_LARGE, UNSUPPORTED, BLOCKED }

    public static final class Rejected extends RuntimeException {
        private final Failure failure;
        public Rejected(Failure failure) { super(failure.name()); this.failure = failure; }
        public Failure failure() { return failure; }
    }
}
