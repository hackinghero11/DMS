package com.dms.document.application;

import static com.dms.document.application.DocumentModels.Failure.*;

import java.io.InputStream;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.dms.document.application.DocumentModels.*;
import com.dms.organization.application.Organizations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Documents {
    private static final int MAX_DEPTH = 32;
    private final Organizations organizations;
    private final DocumentStore store;
    private final DocumentStorage storage;
    private final TransactionTemplate transactions;
    private final StorageSettings settings;
    private final Clock clock;
    private final UploadScanner scanner;
    private final int retentionDays;
    private final long quota;
    private final long minFree;

    Documents(Organizations organizations, DocumentStore store, DocumentStorage storage,
              @org.springframework.beans.factory.annotation.Value("${DMS_STORAGE_QUOTA_BYTES:0}") long quota,
              @org.springframework.beans.factory.annotation.Value("${DMS_MIN_FREE_BYTES:0}") long minFree,
              TransactionTemplate transactions, StorageSettings settings, Clock clock, UploadScanner scanner,
              @org.springframework.beans.factory.annotation.Value("${DMS_TRASH_RETENTION_DAYS:30}") int retentionDays) {
        if (retentionDays < 1 || retentionDays > 3650) throw new IllegalArgumentException("Trash retention must be 1..3650 days");
        if (quota<0 || minFree<0) throw new IllegalArgumentException("Negative storage budget");
        this.quota = quota;
        this.minFree = minFree;
        this.retentionDays = retentionDays;
        this.scanner = scanner;
        this.organizations = organizations;
        this.store = store;
        this.storage = storage;
        this.transactions = transactions;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional
    public Page<Folder> folders(Scope scope, UUID parent, boolean shared, int limit, int offset) {
        authorize(scope, false);
        requireFolder(scope, parent);
        return Page.from(store.folders(scope, parent, shared, limit + 1, offset), limit, offset);
    }

    @Transactional
    public List<Folder> breadcrumbs(Scope scope, UUID folder) {
        authorize(scope, false);
        return lineage(scope, folder);
    }

    @Transactional
    public Folder createFolder(Scope scope, UUID parent, String rawName) {
        authorize(scope, true);
        // A collaborator probing the depth limit could reconstruct the length of a private path.
        requireOwnedDestination(scope, parent);
        if (lineage(scope, parent).size() >= MAX_DEPTH) throw new Rejected(CONFLICT);
        String name = UploadPayload.safeName(rawName);
        UUID id = UUID.randomUUID();
        store.insertFolder(scope, id, parent, name);
        event(scope, "FOLDER_CREATED", id);
        return requireFolder(scope, id);
    }

    @Transactional
    public Folder renameFolder(Scope scope, UUID id, String rawName) {
        authorize(scope, true);
        Scope tree = writableTree(scope, id);
        Folder folder = requireFolder(scope, id);
        // Prevent duplicate-name conflicts from revealing hidden siblings.
        if (!folder.owned() && folder.parentId() == null) throw new Rejected(HIDDEN);
        String name = UploadPayload.safeName(rawName);
        store.updateFolder(tree, id, folder.parentId(), name);
        event(scope, "FOLDER_RENAMED", id);
        return requireFolder(scope, id);
    }

    @Transactional
    public Folder moveFolder(Scope scope, UUID id, UUID parent) {
        authorize(scope, true);
        Folder folder = requireFolder(scope, id);
        if (!folder.owned()) throw new Rejected(HIDDEN);
        requireOwnedDestination(scope, parent);
        List<Folder> ancestry = lineage(scope, parent);
        if (ancestry.stream().anyMatch(ancestor -> ancestor.id().equals(id))
                || ancestry.size() + store.subtreeHeight(scope, id) > MAX_DEPTH) throw new Rejected(CONFLICT);
        store.updateFolder(scope, id, parent, folder.name());
        event(scope, "FOLDER_MOVED", id);
        return requireFolder(scope, id);
    }

    @Transactional
    public void deleteFolder(Scope scope, UUID id) {
        authorize(scope, true);
        Scope tree = authorizedOwner(scope, Resource.folders, id, Permission.DELETE);
        if (store.folderHasContents(tree, id)) throw new Rejected(CONFLICT);
        store.deactivateFolder(tree, id);
        event(scope, "FOLDER_DELETED", id);
    }

    @Transactional
    public Page<Item> list(Scope scope, UUID folder, String search, Filters filters, Sort sort, boolean shared, int limit, int offset) {
        authorize(scope, false);
        requireFolder(scope, folder);
        if (java.util.stream.Stream.of(search,filters.tag(),filters.owner(),filters.fileType())
                .anyMatch(value -> value != null && value.codePoints().anyMatch(Character::isISOControl))
                || java.util.stream.Stream.of(filters.createdFrom(),filters.createdTo(),filters.modifiedFrom(),filters.modifiedTo())
                .anyMatch(date -> date != null && (date.getYear() < 1 || date.getYear() > 9999))) {
            throw new Rejected(INVALID);
        }
        return Page.from(store.documents(scope, folder, search.strip(), filters, sort, shared, limit + 1, offset), limit, offset);
    }

    @Transactional
    public Item metadata(Scope scope, UUID id) {
        authorize(scope, false);
        return item(scope, id);
    }

    @Transactional
    public Item govern(Scope scope, UUID id, Classification classification, List<String> input) {
        authorize(scope, true);
        Item before = ownedItem(scope, id);
        if (classification.privateRoot() && before.folderId() != null) throw new Rejected(CONFLICT);
        var tags = input.stream().map(t -> t.strip().toLowerCase(java.util.Locale.ROOT)).distinct().sorted().toList();
        if (before.classification() == classification && before.tags().equals(tags)) return before;
        int removed = store.govern(scope, id, classification, tags);
        if (removed > 0) event(scope, "DOCUMENT_GRANTS_REVOKED", id);
        if (before.classification() != classification) event(scope, "DOCUMENT_CLASS_" + classification.name(), id);
        if (!before.tags().equals(tags)) event(scope, "DOCUMENT_TAGS_CHANGED", id);
        return item(scope, id);
    }

    @Transactional
    public Item rename(Scope scope, UUID id, String rawName) {
        authorize(scope, true);
        Scope tree = authorizedOwner(scope, Resource.documents, id, Permission.WRITE);
        Item previous = item(scope, id);
        String name = UploadPayload.safeName(rawName);
        if (!UploadPayload.typeOf(name).equals(previous.contentType())) throw new Rejected(UNSUPPORTED);
        store.renameDocument(tree, id, name);
        event(scope, "DOCUMENT_RENAMED", id);
        return item(scope, id);
    }

    @Transactional
    public Item move(Scope scope, UUID id, UUID destination) {
        authorize(scope, true);
        Item previous = ownedItem(scope, id);
        if (destination != null && previous.classification().privateRoot()) throw new Rejected(CONFLICT);
        requireOwnedDestination(scope, destination);
        store.updateDocument(scope, id, destination, previous.filename());
        event(scope, "DOCUMENT_MOVED", id);
        return item(scope, id);
    }

    @Transactional
    public Usage usage(Scope scope) {
        authorize(scope,false);
        return new Usage(store.ownedBytes(scope), settings.maxUploadSize().toBytes());
    }

    public Item upload(Scope scope, UUID folder, String filename, InputStream input) {
        return upload(scope, folder, null, null, filename, input).item();
    }

    public Version uploadVersion(Scope scope, UUID document, UUID requestKey, String filename, InputStream input) {
        return upload(scope, null, document, requestKey, filename, input).version();
    }

    private Publication upload(Scope scope, UUID folder, UUID parent, UUID key, String filename, InputStream input) {
        Scope reservation = transactions.execute(tx -> {
            authorize(scope, false);
            if (parent == null) return writableTree(scope, folder);
            writable(scope, parent);
            return scope;
        });
        try (var payload = UploadPayload.stage(input, filename, settings.maxUploadSize().toBytes())) {
            boolean scanned = scanner.requireClean(payload.path());
            var object = new FileLocation(scope.organization(), UUID.randomUUID(), storage.defaultProvider(), UUID.randomUUID());
            // Check the volume outside the tenant lock. A replay needs no new storage.
            boolean lowSpace = object.storageProvider() == StorageService.Provider.LOCAL &&
                    settings.localDirectory().toFile().getUsableSpace() - payload.size() < minFree;
            var prior = transactions.execute(tx -> {
                authorize(scope, true);
                if (parent != null) {
                    var current = writable(scope, parent);
                    if (!current.contentType().equals(payload.contentType())) throw new Rejected(UNSUPPORTED);
                    var replay = replay(scope, parent, key, payload);
                    if (replay != null) return new Publication(current, replay);
                } else writableTree(scope, folder);
                if (lowSpace) throw new StorageService.Unavailable(null);
                if (!store.fitsBudget(scope.organization(), quota, payload.size())) throw new Rejected(QUOTA);
                store.reserve(reservation, object, folder, payload.filename(), payload.contentType(),
                        payload.size(), payload.sha256(), now().plusMinutes(15));
                return null;
            });
            if (prior != null) return prior;
            try {
                transactions.executeWithoutResult(tx -> {
                    if (!store.lockUpload(reservation, object.id(), now())) throw new Rejected(CONFLICT);
                    storage.save(object, payload);
                });
                return transactions.execute(tx -> {
                    authorize(scope, true);
                    UUID document = parent == null ? object.id() : parent;
                    if (parent == null) {
                        writableTree(scope, folder);
                        if (!store.publish(reservation, document, now())) throw new Rejected(CONFLICT);
                    } else {
                        var current = writable(scope, parent);
                        var replay = replay(scope, parent, key, payload);
                        if (replay != null) {
                            store.abandonUpload(scope, object.id(), now());
                            return new Publication(current, replay);
                        }
                    }
                    store.addVersion(scope, document, object.id(), key);
                    if (scanned) event(scope, "DOCUMENT_SCAN_CLEAN", document);
                    event(scope, parent == null ? "DOCUMENT_UPLOADED" : "VERSION_ADDED", document);
                    return new Publication(item(scope, document), findVersion(scope, document, object.id()));
                });
            } catch (RuntimeException ex) {
                try {
                    transactions.executeWithoutResult(tx -> store.abandonUpload(reservation, object.id(), now().plusMinutes(5)));
                } catch (RuntimeException cleanupFailure) { ex.addSuppressed(cleanupFailure); }
                throw ex;
            }
        }
    }

    private Version replay(Scope scope, UUID document, UUID key, UploadPayload payload) {
        var version = store.replay(scope, document, key).orElse(null);
        if (version != null && (!version.sha256().equals(payload.sha256()) || !version.filename().equals(payload.filename()))) {
            throw new Rejected(CONFLICT);
        }
        return version;
    }

    @Transactional
    public void delete(Scope scope, UUID id) {
        authorize(scope, true);
        Scope tree = authorizedOwner(scope, Resource.documents, id, Permission.DELETE);
        store.archive(tree, id, retentionDays);
        event(scope, "DOCUMENT_ARCHIVED", id);
    }

    public Version restoreVersion(Scope scope, UUID id, UUID source) {
        var candidate = transactions.execute(tx -> restoreCandidate(scope, id, source, false));
        // Historical objects may be missing or damaged. Never hold a tenant lock
        // or a database connection while reading from the storage provider.
        storage.verify(candidate.location(), candidate.version());
        return transactions.execute(tx -> {
            if (!candidate.equals(restoreCandidate(scope, id, source, true))) throw new Rejected(CONFLICT);
            UUID version = UUID.randomUUID();
            store.restoreVersion(scope,id,source,version);
            event(scope,"DOCUMENT_VERSION_RESTORED",id);
            return findVersion(scope,id,version);
        });
    }

    private record RestoreCandidate(Item current, Version version, FileLocation location) { }

    private RestoreCandidate restoreCandidate(Scope scope, UUID id, UUID source, boolean write) {
        authorize(scope, write);
        var current = writable(scope, id);
        var version = findVersion(scope, id, source);
        var location = store.versionFile(scope,id,source).orElseThrow(() -> new Rejected(HIDDEN));
        return new RestoreCandidate(current, version, location);
    }

    @Transactional
    public Page<Trash> trash(Scope scope, int limit, int offset) {
        authorize(scope,false);
        return Page.from(store.trash(scope,limit+1,offset),limit,offset);
    }

    @Transactional
    public Page<Activity> activity(Scope scope, int limit, int offset) {
        authorize(scope,false);
        return Page.from(store.activity(scope,limit+1,offset),limit,offset);
    }

    @Transactional
    public Item recover(Scope scope, UUID id, OffsetDateTime archivedAt) {
        authorize(scope,true);
        if (!store.recover(scope,id,archivedAt)) throw new Rejected(HIDDEN);
        event(scope,"DOCUMENT_RECOVERED",id);
        return item(scope,id);
    }

    @Transactional
    public void purge(Scope scope, UUID id, OffsetDateTime archivedAt) {
        authorize(scope,true);
        if (!store.purge(scope,id,false,archivedAt)) throw new Rejected(HIDDEN);
        event(scope,"DOCUMENT_PURGE_QUEUED",id);
    }

    @Transactional
    public Page<Version> history(Scope scope, UUID id, int limit, int offset) {
        authorize(scope, false);
        item(scope, id);
        return Page.from(store.history(scope, id, limit+1, offset), limit, offset);
    }

    @Transactional
    public Version version(Scope scope, UUID id, UUID version) {
        authorize(scope, false);
        return findVersion(scope,id,version);
    }

    private Version findVersion(Scope scope, UUID id, UUID version) {
        return store.version(scope,id,version).orElseThrow(() -> new Rejected(HIDDEN));
    }

    @Transactional
    public Folder folder(Scope scope, UUID id) {
        authorize(scope, false);
        return requireFolder(scope, id);
    }

    private void requireOwnedDestination(Scope scope, UUID folder) {
        if (folder != null && !requireFolder(scope, folder).owned()) throw new Rejected(HIDDEN);
    }

    private Scope writableTree(Scope scope, UUID folder) {
        return folder == null ? scope : authorizedOwner(scope, Resource.folders, folder, Permission.WRITE);
    }

    // Use the physical tree owner only for owner-qualified writes. Events and policy always use the session actor.
    private Scope authorizedOwner(Scope scope, Resource kind, UUID id, Permission permission) {
        Access access = store.access(scope, kind, id).orElseThrow(() -> new Rejected(HIDDEN));
        if (!access.allows(permission)) throw new Rejected(HIDDEN);
        return new Scope(scope.organization(), access.ownerId());
    }

    private Access sharing(Scope scope, Resource kind, UUID id, boolean legacy) {
        var access = store.access(scope, kind, id).orElseThrow(() -> new Rejected(HIDDEN));
        if (access.ownedBy(scope)) return access;
        if (legacy || !(access.allows(Permission.SHARE) || access.allows(Permission.MANAGE_PERMISSIONS))) {
            throw new Rejected(HIDDEN);
        }
        return access;
    }

    @Transactional
    public PermissionPage grants(Scope scope, Resource kind, UUID id, boolean legacy, int limit, int offset) {
        authorize(scope, false);
        var access = sharing(scope,kind,id,legacy);
        var page = Page.from(store.grants(scope, kind, id, access.ownedBy(scope), legacy, limit + 1, offset), limit, offset);
        int allowed = delegable(scope, access);
        if (kind == Resource.documents) {
            allowed = switch (item(scope,id).classification()) {
                case RESTRICTED -> 0;
                case CONFIDENTIAL -> allowed & 7;
                default -> allowed;
            };
        }
        return new PermissionPage(page.items(), page.nextOffset(), Permission.decode(allowed));
    }

    private int delegable(Scope scope, Access access) {
        if (access.ownedBy(scope)) return access.rights();
        return access.allows(Permission.MANAGE_PERMISSIONS) ? access.directRights() & 7 : Permission.READ.bit;
    }

    @Transactional
    public void grant(Scope scope, Resource kind, UUID id, Subject type, UUID subject, int rights, boolean legacy) {
        grant(scope,kind,id,type,subject,rights,legacy,null,true);
    }

    @Transactional
    public void grant(Scope scope, Resource kind, UUID id, Subject type, UUID subject, int rights, boolean legacy,
                      OffsetDateTime expiresAt, boolean download) {
        authorize(scope, true);
        var access = sharing(scope,kind,id,legacy);
        boolean owner = access.ownedBy(scope);
        if (type == Subject.USER && subject.equals(scope.actor())) throw new Rejected(INVALID);
        if (!owner && (type != Subject.USER || subject.equals(access.ownerId())
                || (rights & ~delegable(scope, access)) != 0)) throw new Rejected(HIDDEN);
        if (type != Subject.USER && rights > 7) throw new Rejected(INVALID);
        if ((rights & Permission.EDIT.bit) != 0 && (rights != 33 || kind != Resource.documents)) throw new Rejected(INVALID);
        if (kind == Resource.documents && rights != 0) {
            var tier = item(scope, id).classification();
            if (tier == Classification.RESTRICTED || (tier == Classification.CONFIDENTIAL &&
                    (!owner || type != Subject.USER || (rights & 24) != 0))) throw new Rejected(CONFLICT);
        }
        if (expiresAt != null && (!expiresAt.isAfter(now()) || expiresAt.isAfter(now().plusYears(10)))) throw new Rejected(INVALID);
        if (!download && rights != Permission.READ.bit) throw new Rejected(INVALID);
        store.setGrant(scope,kind,id,type,subject,rights,owner,legacy,expiresAt,download);
        String target = kind == Resource.documents ? "DOCUMENT" : "FOLDER";
        event(scope,target + (rights == 0 ? "_GRANT_REVOKED" : "_GRANT_SET"),id);
    }

    private Item ownedItem(Scope scope, UUID id) {
        var current = item(scope,id);
        if (!current.owned()) throw new Rejected(HIDDEN);
        return current;
    }

    private Item writable(Scope scope, UUID id) {
        var current = item(scope,id);
        if ((current.rights() & (Permission.WRITE.bit | Permission.EDIT.bit)) == 0) throw new Rejected(HIDDEN);
        return current;
    }

    public Download download(Scope scope, UUID id, UUID version) {
        var request = transactions.execute(tx -> {
            authorize(scope, false);
            var current = store.downloadSource(scope,id).orElseThrow(() -> new Rejected(HIDDEN));
            event(scope, "DOWNLOAD_AUTHORIZED", id);
            if (version == null) return new DownloadRequest(current.filename(), current.contentType(), current.sizeBytes(), current.location());
            var selected = findVersion(scope,id,version);
            var location = store.versionFile(scope,id,version).orElseThrow(() -> new Rejected(HIDDEN));
            return new DownloadRequest(selected.filename(),selected.contentType(),selected.sizeBytes(),location);
        });
        return new Download(request.filename(),request.contentType(),request.sizeBytes(),storage.open(request.object()));
    }

    @Transactional
    public void checkDownload(Scope scope, UUID id) {
        authorize(scope, false);
        if (!item(scope,id).allowDownload()) throw new Rejected(HIDDEN);
    }

    private Item item(Scope scope, UUID id) {
        return store.document(scope, id).orElseThrow(() -> new Rejected(HIDDEN));
    }

    private Folder requireFolder(Scope scope, UUID id) {
        return id == null ? null : store.folder(scope, id).orElseThrow(() -> new Rejected(HIDDEN));
    }

    private List<Folder> lineage(Scope scope, UUID id) {
        if (id == null) return List.of();
        var folders = store.breadcrumbs(scope, id);
        if (folders.isEmpty()) throw new Rejected(HIDDEN);
        return folders;
    }

    private void authorize(Scope scope, boolean write) {
        organizations.requireActiveMember(scope.organization(), scope.actor(), write);
    }

    private void event(Scope scope, String event, UUID subject) {
        organizations.recordEvent(scope.organization(), scope.actor(), event, subject);
    }

    private OffsetDateTime now() { return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC); }

    public record Download(String filename, String contentType, long sizeBytes, StorageService.Content content) { }
    private record DownloadRequest(String filename, String contentType, long sizeBytes, FileLocation object) { }
    private record Publication(Item item, Version version) { }
}
