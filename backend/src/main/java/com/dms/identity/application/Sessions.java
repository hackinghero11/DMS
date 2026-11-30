package com.dms.identity.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.identity.application.AuthStore.RevokeReason;
import com.dms.identity.application.AuthStore.SessionState;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Sessions {
    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final AuthStore store;
    private final AuthSettings settings;
    private final Clock clock;

    public Sessions(AuthStore store, AuthSettings settings, Clock clock) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SessionGrant open(UUID userId, String currentRefresh) {
        lockedSession(currentRefresh).ifPresent(session -> revoke(session, RevokeReason.REPLACED));
        UUID sessionId = UUID.randomUUID();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(settings.refreshTtl());
        store.insertSession(sessionId, userId, now, expiresAt);
        return issueRefresh(sessionId, userId, now, expiresAt);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<SessionGrant> refresh(String token) {
        var locked = lockedSession(token);
        Instant now = clock.instant();
        if (locked.isEmpty() || !locked.get().isActive(now)) {
            return Optional.empty();
        }
        var session = locked.get();
        byte[] hash = tokenHash(token);
        // This read occurs after the row lock in a new READ COMMITTED statement.
        if (store.tokenWasConsumed(hash)) {
            store.revokeSession(session.id(), now, RevokeReason.TOKEN_REUSE);
            // Return normally so revocation commits before the HTTP layer returns 401.
            return Optional.empty();
        }
        if (!now.plusSeconds(1).isBefore(session.expiresAt())) {
            return Optional.empty();
        }
        store.consumeToken(hash, now);
        return Optional.of(issueRefresh(session.id(), session.userId(), now, session.expiresAt()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void logout(String token) {
        lockedSession(token).ifPresent(session -> revoke(session, RevokeReason.LOGOUT));
    }

    public Optional<ActiveSession> findActive(UUID sessionId, UUID userId) {
        return store.findActiveSession(sessionId, userId, clock.instant());
    }

    private Optional<SessionState> lockedSession(String token) {
        if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
            return Optional.empty();
        }
        return store.sessionIdForToken(tokenHash(token)).flatMap(store::lockSession);
    }

    private void revoke(SessionState session, RevokeReason reason) {
        if (session.revokedAt() == null) {
            store.revokeSession(session.id(), clock.instant(), reason);
        }
    }

    private SessionGrant issueRefresh(UUID sessionId, UUID userId, Instant now, Instant expiresAt) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        store.insertToken(tokenHash(refresh), sessionId, now);
        return new SessionGrant(sessionId, userId, refresh, now, expiresAt);
    }

    private static byte[] tokenHash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record SessionGrant(UUID sessionId, UUID userId, String refreshToken,
                               Instant issuedAt, Instant expiresAt) {
        @Override
        public String toString() {
            return "SessionGrant[redacted]";
        }
    }
}
