package com.dms.document.application;

import com.dms.document.application.DocumentModels.*;
import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.identity.application.Sessions;
import com.dms.organization.application.Organizations;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

import static com.dms.document.application.DocumentModels.Failure.*;

@Service
public class ShareLinks {
    public record Link(UUID id, OffsetDateTime expiresAt, boolean external, boolean allowDownload, boolean protectedByPassword) { }
    public record Issued(UUID id, String token) {
        @Override public String toString() { return "Issued[redacted]"; }
    }
    public record Info(String filename, String contentType, long sizeBytes, boolean allowDownload) { }
    public record Target(UUID organizationId, UUID documentId, boolean external, UUID linkId, String passwordHash, boolean allowDownload) {
        @Override public String toString() { return "Target[redacted]"; }
    }
    public record Transfer(Documents.Download data, Runnable recheck) { }

    public interface Store {
        void lock(UUID org);
        void insert(Scope scope, UUID doc, UUID id, byte[] digest, String passwordHash,
                    OffsetDateTime expiresAt, boolean external, boolean download);
        boolean revoke(Scope scope, UUID doc, UUID id);
        List<Link> list(Scope scope, UUID doc, int limit, int offset);
        Optional<Target> resolve(byte[] digest, UUID actor);
        Optional<Info> info(Target target);
        Optional<FileLocation> location(Target target);
    }

    private final Store links;
    private final DocumentStore documents;
    private final Organizations organizations;
    private final DocumentStorage storage;
    private final PasswordEncoder passwords;
    private final Sessions sessions;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    ShareLinks(Store links, DocumentStore documents, Organizations organizations, DocumentStorage storage,
               PasswordEncoder passwords, Sessions sessions, TransactionTemplate transactions, Clock clock) {
        this.links=links;
        this.documents=documents;
        this.organizations=organizations;
        this.storage=storage;
        this.passwords=passwords;
        this.sessions=sessions;
        this.transactions=transactions;
        this.clock=clock;
    }

    private Item owner(Scope scope, UUID doc, boolean write) {
        organizations.requireActiveMember(scope.organization(),scope.actor(),write);
        return documents.document(scope,doc).filter(Item::owned).orElseThrow(()->new Rejected(HIDDEN));
    }

    @Transactional
    public Page<Link> list(Scope scope, UUID doc, int limit, int offset) {
        owner(scope,doc,false);
        return Page.from(links.list(scope,doc,limit+1,offset),limit,offset);
    }

    @Transactional
    public void revoke(Scope scope, UUID doc, UUID id) {
        owner(scope,doc,true);
        if (!links.revoke(scope,doc,id)) throw new Rejected(HIDDEN);
        organizations.recordEvent(scope.organization(),scope.actor(),"DOCUMENT_LINK_REVOKED",doc);
    }

    public Issued create(Scope scope, UUID doc, OffsetDateTime expiresAt, boolean external, boolean download,
                         String password, OffsetDateTime expectedModifiedAt) {
        if (password!=null && (password.isBlank() || password.length()<12 || password.getBytes(StandardCharsets.UTF_8).length>72))
            throw new Rejected(INVALID);
        Item requested = transactions.execute(tx->owner(scope,doc,false));
        if (expectedModifiedAt != null && !requested.modifiedAt().isEqual(expectedModifiedAt)) throw new Rejected(CONFLICT);
        String hash = password==null ? null : passwords.encode(password);
        return transactions.execute(tx->{
            Item item = owner(scope,doc,true);
            // A revision or policy change during password hashing precedes the insert,
            // so the database invalidation triggers cannot revoke this pending link.
            if (!item.equals(requested)) throw new Rejected(CONFLICT);
            var now = OffsetDateTime.now(clock);
            if (!expiresAt.isAfter(now) || expiresAt.isAfter(now.plusDays(30))) throw new Rejected(INVALID);
            if (item.classification().privateRoot() || external && (item.classification()!=Classification.PUBLIC
                    || !organizations.externalSharing(scope.organization(),scope.actor()))) throw new Rejected(CONFLICT);
            byte[] bytes=new byte[32];
            random.nextBytes(bytes);
            String secret=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            var id=UUID.randomUUID();
            links.insert(scope,doc,id,digest(secret),hash,expiresAt,external,download);
            organizations.recordEvent(scope.organization(),scope.actor(),"DOCUMENT_LINK_CREATED",doc);
            return new Issued(id,secret);
        });
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private Target validate(byte[] hash, ActiveSession session, boolean download) {
        UUID actor=session==null ? null : session.account().id();
        if (actor!=null && sessions.findActive(session.sessionId(),actor).isEmpty()) throw new Rejected(HIDDEN);
        return links.resolve(hash,actor).filter(t->!download || t.allowDownload()).orElseThrow(()->new Rejected(HIDDEN));
    }

    private byte[] authenticate(String token, String password, ActiveSession session, boolean download) {
        byte[] hash=digest(token);
        var target=validate(hash,session,download);
        if (target.passwordHash()!=null && (password==null || password.getBytes(StandardCharsets.UTF_8).length>72
                || !passwords.matches(password,target.passwordHash()))) throw new Rejected(HIDDEN);
        return hash;
    }

    private record Read(Info info, FileLocation location) { }

    // Resolve the capability again after expensive password verification. Use the
    // tenant read lock so the file cannot change between resolution and lookup.
    private Read read(byte[] hash, ActiveSession session, boolean download) {
        return transactions.execute(tx->{
            Target initial=validate(hash,session,download);
            links.lock(initial.organizationId());
            Target target=validate(hash,session,download);
            var info=links.info(target).orElseThrow(()->new Rejected(HIDDEN));
            var location=download ? links.location(target).orElseThrow(()->new Rejected(HIDDEN)) : null;
            // An authenticated visitor can belong to a different tenant. External
            // capabilities never disclose that identity to the issuer's audit feed.
            organizations.recordEvent(target.organizationId(),target.external() ? null : session.account().id(),
                    download ? "DOCUMENT_LINK_DOWNLOAD" : "DOCUMENT_LINK_OPENED",target.documentId());
            return new Read(info,location);
        });
    }

    public Info inspect(String token, String password, ActiveSession session) {
        return read(authenticate(token,password,session,false),session,false).info();
    }

    public Transfer download(String token, String password, ActiveSession session) {
        byte[] hash=authenticate(token,password,session,true);
        Read read=read(hash,session,true);
        var info=read.info();
        return new Transfer(new Documents.Download(info.filename(),info.contentType(),info.sizeBytes(),storage.open(read.location())),
                ()->validate(hash,session,true));
    }
}
