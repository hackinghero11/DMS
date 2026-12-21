package com.dms.document.application;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
    private final ContentStore content;
    private final MeterRegistry metrics;
    private final DocumentStore store;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final StorageSettings settings;

    DocumentStorage(List<StorageService> services, StorageSettings settings, DocumentStore store,
                    TransactionTemplate transactions, Clock clock, ContentStore content, MeterRegistry metrics) {
        this.content = content;
        this.metrics = metrics;
        for (StorageService service : services) providers.put(service.provider(), service);
        if (!providers.containsKey(settings.defaultProvider())) {
            throw new IllegalArgumentException("The default storage provider must be enabled");
        }
        if (providers.containsKey(StorageService.Provider.LOCAL)) {
            metrics.gauge("folio.storage.usable.bytes", settings, s -> s.localDirectory().toFile().getUsableSpace());
        }
        this.settings = settings;
        this.store = store;
        this.transactions = transactions;
        this.clock = clock;
    }

    StorageService.Provider defaultProvider() { return settings.defaultProvider(); }

    void save(FileLocation object, UploadPayload payload) {
        measure(object,"store",() -> {
            provider(object).store(object.storageKey(), payload.path(), payload.contentType());
            return true;
        });
    }

    StorageService.Content open(FileLocation object) {
        return measure(object,"open",() -> provider(object).open(object.storageKey()));
    }

    private <T> T measure(FileLocation file, String action, java.util.function.Supplier<T> operation) {
        var timer = metrics.timer("folio.storage.duration","provider",file.storageProvider().name(),"operation",action);
        try {
            return timer.record(operation);
        } catch (RuntimeException failure) {
            metrics.counter("folio.storage.errors","operation",action).increment();
            throw failure;
        }
    }

    private void delete(FileLocation file) {
        measure(file,"delete",() -> {
            provider(file).delete(file.storageKey());
            return true;
        });
    }

    void verify(FileLocation object, DocumentModels.Version version) {
        verify(object,version.sizeBytes(),version.sha256());
    }

    private void verify(FileLocation object, long size, String hash) {
        try (var content = open(object)) {
            if (content.length() != size) throw new StorageService.Unavailable(null);
            var digest = MessageDigest.getInstance("SHA-256");
            var input = content.stream();
            byte[] buffer = new byte[64 * 1024];
            long remaining = size;
            while (remaining > 0) {
                int read = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (read <= 0) throw new StorageService.Unavailable(null);
                digest.update(buffer, 0, read);
                remaining -= read;
            }
            if (input.read() != -1 || !HexFormat.of().formatHex(digest.digest()).equals(hash)) {
                throw new StorageService.Unavailable(null);
            }
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new StorageService.Unavailable(failure);
        }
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
            metrics.counter("folio.jobs.retry","job","reconcile").increment();
            LOG.warn("Document reconciliation deferred ({})", ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${dms.storage.maintenance-interval:PT5S}")
    void maintain() {
        if (!settings.cleanupEnabled()) return;
        drain("links", () -> {
            transactions.executeWithoutResult(tx -> content.expireLinks());
            return false; // one bounded batch per tick
        });
        drain("retire", () -> Boolean.TRUE.equals(transactions.execute(tx -> retire())));
        drain("compact", this::compact);
    }

    private void drain(String job, java.util.function.BooleanSupplier work) {
        try {
            for (int i=0; i<100; i++) {
                if (!work.getAsBoolean()) break;
            }
        } catch (RuntimeException failure) {
            metrics.counter("folio.jobs.retry","job",job).increment();
            LOG.warn("Content job deferred ({})",failure.getClass().getSimpleName());
        }
    }

    private record Comparison(ContentStore.Pending pending, UUID target) { }

    private boolean compact() {
        var candidate = transactions.execute(tx -> {
            var job = content.claim().orElse(null);
            if (job == null) return null;
            var target = content.canonical(job).orElse(null);
            if (target == null) {
                content.promote(job);
            } else {
                // Reserve until the next retry deadline. A crash here leaves a
                // readable, independent payload that another worker can reclaim.
                content.defer(job.at(job.key()));
            }
            return new Comparison(job, target);
        });
        if (candidate == null) return false;
        if (candidate.target() == null) return true;

        var job = candidate.pending();
        try {
            verify(job.at(candidate.target()), job.sizeBytes(), job.sha256());
        } catch (StorageService.Unavailable failure) {
            metrics.counter("folio.jobs.retry", "job", "compact").increment();
            return true;
        }

        // The deadline can pass during a slow read. Neither the lease nor a
        // successful digest check grants authority to reuse an obsolete target.
        boolean merged = Boolean.TRUE.equals(transactions.execute(tx -> {
            if (!content.lockPending(job)
                    || content.canonical(job).filter(candidate.target()::equals).isEmpty()) return false;
            content.consolidate(job, candidate.target());
            return true;
        }));
        if (merged) metrics.counter("folio.content.merges").increment();
        return true;
    }

    private boolean retire() {
        var object = content.retired().orElse(null);
        if (object == null) return false;
        try {
            delete(object);
            content.finish(object);
        } catch (StorageService.Unavailable failure) {
            content.defer(object);
            metrics.counter("folio.jobs.retry","job","retire").increment();
        }
        return true;
    }

    private void remove(FileLocation object) {
        // The DELETED transition releases exactly one tracked reference. Only
        // uncommitted reservations can be removed directly by reservation key.
        if (content.tracked(object)) {
            store.markCleanup(object,true,null);
            return;
        }
        try {
            delete(object);
        } catch (StorageService.Unavailable ex) {
            metrics.counter("folio.jobs.retry","job","cleanup").increment();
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
