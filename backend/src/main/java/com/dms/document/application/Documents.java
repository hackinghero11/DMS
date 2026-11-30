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

    Documents(Organizations organizations, DocumentStore store, DocumentStorage storage,
              TransactionTemplate transactions, StorageSettings settings, Clock clock) {
        this.organizations = organizations;
        this.store = store;
        this.storage = storage;
        this.transactions = transactions;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional
    public Page<Folder> folders(Scope scope, UUID parent, int limit, int offset) {
        authorize(scope, false);
        requireFolder(scope, parent);
        return Page.from(store.folders(scope, parent, limit + 1, offset), limit, offset);
    }

    @Transactional
    public List<Folder> breadcrumbs(Scope scope, UUID folder) {
        authorize(scope, false);
        return lineage(scope, folder);
    }

    @Transactional
    public Folder createFolder(Scope scope, UUID parent, String rawName) {
        authorize(scope, true);
        if (lineage(scope, parent).size() >= MAX_DEPTH) throw new Rejected(CONFLICT);
        String name = UploadPayload.safeName(rawName);
        UUID id = UUID.randomUUID();
        store.insertFolder(scope, id, parent, name);
        event(scope, "FOLDER_CREATED", id);
        return new Folder(id, parent, name);
    }

    @Transactional
    public Folder renameFolder(Scope scope, UUID id, String rawName) {
        authorize(scope, true);
        Folder folder = requireFolder(scope, id);
        String name = UploadPayload.safeName(rawName);
        store.updateFolder(scope, id, folder.parentId(), name);
        event(scope, "FOLDER_RENAMED", id);
        return new Folder(id, folder.parentId(), name);
    }

    @Transactional
    public Folder moveFolder(Scope scope, UUID id, UUID parent) {
        authorize(scope, true);
        Folder folder = requireFolder(scope, id);
        List<Folder> ancestry = lineage(scope, parent);
        if (ancestry.stream().anyMatch(ancestor -> ancestor.id().equals(id))
                || ancestry.size() + store.subtreeHeight(scope, id) > MAX_DEPTH) throw new Rejected(CONFLICT);
        store.updateFolder(scope, id, parent, folder.name());
        event(scope, "FOLDER_MOVED", id);
        return new Folder(id, parent, folder.name());
    }

    @Transactional
    public void deleteFolder(Scope scope, UUID id) {
        authorize(scope, true);
        requireFolder(scope, id);
        if (store.folderHasContents(scope, id)) throw new Rejected(CONFLICT);
        store.deactivateFolder(scope, id);
        event(scope, "FOLDER_DELETED", id);
    }

    @Transactional
    public Page<Item> list(Scope scope, UUID folder, String search, Sort sort, int limit, int offset) {
        authorize(scope, false);
        requireFolder(scope, folder);
        return Page.from(store.documents(scope, folder, search.strip(), sort, limit + 1, offset), limit, offset);
    }

    @Transactional
    public Item metadata(Scope scope, UUID id) {
        authorize(scope, false);
        return item(scope, id);
    }

    @Transactional
    public Item rename(Scope scope, UUID id, String rawName) {
        authorize(scope, true);
        Item previous = item(scope, id);
        String name = UploadPayload.safeName(rawName);
        if (!UploadPayload.typeOf(name).equals(previous.contentType())) throw new Rejected(UNSUPPORTED);
        store.updateDocument(scope, id, previous.folderId(), name);
        event(scope, "DOCUMENT_RENAMED", id);
        return item(scope, id);
    }

    @Transactional
    public Item move(Scope scope, UUID id, UUID destination) {
        authorize(scope, true);
        Item previous = item(scope, id);
        requireFolder(scope, destination);
        store.updateDocument(scope, id, destination, previous.filename());
        event(scope, "DOCUMENT_MOVED", id);
        return item(scope, id);
    }

    public Item upload(Scope scope, UUID folder, String filename, InputStream input) {
        transactions.executeWithoutResult(tx -> {
            authorize(scope, false);
            requireFolder(scope, folder);
        });
        try (var payload = UploadPayload.stage(input, filename, settings.maxUploadSize().toBytes())) {
            var object = new FileLocation(scope.organization(), UUID.randomUUID(), storage.defaultProvider(), UUID.randomUUID());
            transactions.executeWithoutResult(tx -> {
                authorize(scope, true);
                requireFolder(scope, folder);
                store.reserve(scope, object, folder, payload.filename(), payload.contentType(),
                        payload.size(), payload.sha256(), now().plusMinutes(15));
            });
            try {
                transactions.executeWithoutResult(tx -> {
                    if (!store.lockUpload(scope, object.id(), now())) throw new Rejected(CONFLICT);
                    storage.save(object, payload);
                });
                return transactions.execute(tx -> {
                    authorize(scope, true);
                    requireFolder(scope, folder);
                    if (!store.publish(scope, object.id(), now())) throw new Rejected(CONFLICT);
                    event(scope, "DOCUMENT_UPLOADED", object.id());
                    return item(scope, object.id());
                });
            } catch (RuntimeException ex) {
                try {
                    // If the publication commit succeeded but its acknowledgement was lost, leave AVAILABLE intact.
                    transactions.executeWithoutResult(tx ->
                            store.abandonUpload(scope, object.id(), now().plusMinutes(5)));
                } catch (RuntimeException cleanupFailure) {
                    ex.addSuppressed(cleanupFailure);
                }
                throw ex;
            }
        }
    }

    public void delete(Scope scope, UUID id) {
        FileLocation object = transactions.execute(tx -> {
            authorize(scope, true);
            FileLocation found = available(scope, id);
            store.deleteDocument(scope, id, now());
            event(scope, "DOCUMENT_DELETED", id);
            return found;
        });
        storage.removeNow(scope, object);
    }

    public Download download(Scope scope, UUID id) {
        var authorized = transactions.execute(tx -> {
            authorize(scope, false);
            var request = new DownloadRequest(item(scope, id), available(scope, id));
            event(scope, "DOWNLOAD_AUTHORIZED", id);
            return request;
        });
        return new Download(authorized.item(), storage.open(authorized.object()));
    }

    @Transactional
    public void checkDownload(Scope scope, UUID id) {
        authorize(scope, false);
        available(scope, id);
    }

    private FileLocation available(Scope scope, UUID id) {
        return store.availableFile(scope, id).orElseThrow(() -> new Rejected(HIDDEN));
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
        organizations.requireActiveMember(scope.organization(), scope.owner(), write);
    }

    private void event(Scope scope, String event, UUID subject) {
        organizations.recordEvent(scope.organization(), scope.owner(), event, subject);
    }

    private OffsetDateTime now() { return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC); }

    public record Download(Item item, StorageService.Content content) { }
    private record DownloadRequest(Item item, FileLocation object) { }
}
