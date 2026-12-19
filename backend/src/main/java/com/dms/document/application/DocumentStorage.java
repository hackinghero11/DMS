package com.dms.document.application;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.dms.document.application.DocumentModels.FileLocation;
import com.dms.document.application.DocumentModels.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class DocumentStorage {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentStorage.class);
    private final Map<StorageService.Provider, StorageService> providers = new EnumMap<>(StorageService.Provider.class);
    private final DocumentStore store;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final StorageSettings settings;

    DocumentStorage(List<StorageService> services, StorageSettings settings, DocumentStore store,
                    TransactionTemplate transactions, Clock clock) {
        for (StorageService service : services) providers.put(service.provider(), service);
        if (!providers.containsKey(settings.defaultProvider())) {
            throw new IllegalArgumentException("The default storage provider must be enabled");
        }
        this.settings = settings;
        this.store = store;
        this.transactions = transactions;
        this.clock = clock;
    }

    StorageService.Provider defaultProvider() { return settings.defaultProvider(); }

    void save(FileLocation object, UploadPayload payload) {
        provider(object).store(object.storageKey(), payload.path(), payload.contentType());
    }

    StorageService.Content open(FileLocation object) {
        return provider(object).open(object.storageKey());
    }

    void removeNow(Scope scope, FileLocation object) {
        try {
            transactions.executeWithoutResult(tx -> store.claimDeletion(scope, object.id(), now()).ifPresent(this::remove));
        } catch (RuntimeException ex) {
            LOG.warn("Document deletion remains queued ({})", ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${dms.storage.cleanup-interval}")
    void reconcile() {
        if (!settings.cleanupEnabled()) return;
        try {
            for (int index = 0; index < 10; index++) {
                if (!Boolean.TRUE.equals(transactions.execute(tx -> store.expireOne()))) break;
            }
            for (int index = 0; index < 10; index++) {
                boolean found = Boolean.TRUE.equals(transactions.execute(tx -> store.claimCleanup(now()).map(object -> {
                    remove(object);
                    return true;
                }).orElse(false)));
                if (!found) return;
            }
        } catch (RuntimeException ex) {
            LOG.warn("Document reconciliation deferred ({})", ex.getClass().getSimpleName());
        }
    }

    private void remove(FileLocation object) {
        try {
            provider(object).delete(object.storageKey());
        } catch (StorageService.Unavailable ex) {
            store.markCleanup(object, false, now().plusMinutes(5));
            return;
        }
        store.markCleanup(object, true, null);
    }

    private StorageService provider(FileLocation object) {
        StorageService provider = providers.get(object.storageProvider());
        if (provider == null) throw new StorageService.Unavailable(null);
        return provider;
    }

    private OffsetDateTime now() { return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC); }
}
