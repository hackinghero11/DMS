package com.dms.identity.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthStore {
    boolean insertAccount(Account account, String passwordHash, Instant now);

    Optional<Credentials> credentials(String email);

    void insertSession(UUID id, UUID userId, Instant now, Instant expiresAt);

    Optional<UUID> sessionIdForToken(byte[] hash);

    Optional<SessionState> lockSession(UUID sessionId);

    boolean tokenWasConsumed(byte[] hash);

    void consumeToken(byte[] hash, Instant now);

    void insertToken(byte[] hash, UUID sessionId, Instant now);

    void revokeSession(UUID sessionId, Instant now, RevokeReason reason);

    Optional<ActiveSession> findActiveSession(UUID sessionId, UUID userId, Instant now);

    record Account(UUID id, String email) { }

    record Credentials(Account account, String passwordHash, boolean enabled) {
        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    record SessionState(UUID id, UUID userId, Instant expiresAt, Instant revokedAt, boolean userEnabled) {
        boolean isActive(Instant now) {
            return userEnabled && revokedAt == null && now.isBefore(expiresAt);
        }
    }

    record ActiveSession(Account account, Instant createdAt, Instant expiresAt, UUID sessionId, boolean emailVerified) { }

    enum RevokeReason { LOGOUT, TOKEN_REUSE, REPLACED }
}
