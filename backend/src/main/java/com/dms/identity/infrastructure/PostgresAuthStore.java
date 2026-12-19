package com.dms.identity.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.dms.identity.application.AuthStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
class PostgresAuthStore implements AuthStore {
    private final JdbcClient jdbc;

    PostgresAuthStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertAccount(Account account, String passwordHash, Instant now) {
        return jdbc.sql("""
                INSERT INTO dms.users (id, email, password_hash, created_at)
                VALUES (:id, :email, :passwordHash, :now) ON CONFLICT (email) DO NOTHING
                """)
                .param("id", account.id()).param("email", account.email())
                .param("passwordHash", passwordHash).param("now", timestamp(now)).update() == 1;
    }

    @Override
    public Optional<Credentials> credentials(String email) {
        return jdbc.sql("SELECT id, email, password_hash, (enabled AND (legacy_login OR email_verified_at IS NOT NULL)) AS enabled FROM dms.users WHERE email = :email FOR UPDATE")
                .param("email", email)
                .query((rs, row) -> new Credentials(new Account(rs.getObject("id", UUID.class), rs.getString("email")),
                        rs.getString("password_hash"), rs.getBoolean("enabled"))).optional();
    }

    @Override
    public void insertSession(UUID id, UUID userId, Instant now, Instant expiresAt) {
        jdbc.sql("""
                WITH opened AS (INSERT INTO dms.auth_sessions (id, user_id, created_at, expires_at)
                VALUES (:id, :userId, :createdAt, :expiresAt) RETURNING user_id)
                INSERT INTO dms.organization_events(id,actor_id,action,request_id)
                SELECT gen_random_uuid(),user_id,'LOGIN',:request FROM opened
                """).param("request", com.dms.audit.application.Correlation.id())
                .param("id", id).param("userId", userId).param("createdAt", timestamp(now))
                .param("expiresAt", timestamp(expiresAt)).update();
    }

    @Override
    public Optional<UUID> sessionIdForToken(byte[] hash) {
        return jdbc.sql("SELECT session_id FROM dms.refresh_tokens WHERE token_hash = :hash")
                .param("hash", hash).query(UUID.class).optional();
    }

    @Override
    public Optional<SessionState> lockSession(UUID sessionId) {
        return jdbc.sql("""
                SELECT s.id, s.user_id, s.expires_at, s.revoked_at, u.enabled
                FROM dms.auth_sessions s JOIN dms.users u ON u.id = s.user_id
                WHERE s.id = :sessionId FOR UPDATE OF s
                """)
                .param("sessionId", sessionId)
                .query((rs, row) -> new SessionState(rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class), instant(rs, "expires_at"),
                        instant(rs, "revoked_at"), rs.getBoolean("enabled"))).optional();
    }

    @Override
    public boolean tokenWasConsumed(byte[] hash) {
        return jdbc.sql("SELECT consumed_at IS NOT NULL FROM dms.refresh_tokens WHERE token_hash = :hash")
                .param("hash", hash).query(Boolean.class).single();
    }

    @Override
    public void consumeToken(byte[] hash, Instant now) {
        int updated = jdbc.sql("""
                WITH rotated AS (UPDATE dms.refresh_tokens SET consumed_at = :now
                    WHERE token_hash = :hash AND consumed_at IS NULL RETURNING session_id)
                INSERT INTO dms.organization_events(id,actor_id,action,request_id)
                SELECT gen_random_uuid(),s.user_id,'REFRESH',:request
                FROM rotated r JOIN dms.auth_sessions s ON s.id=r.session_id
                """).param("request", com.dms.audit.application.Correlation.id())
                .param("hash", hash).param("now", timestamp(now)).update();
        Assert.state(updated == 1, "Refresh token was not consumed");
    }

    @Override
    public void insertToken(byte[] hash, UUID sessionId, Instant now) {
        jdbc.sql("INSERT INTO dms.refresh_tokens (token_hash, session_id, issued_at) VALUES (:hash, :sessionId, :now)")
                .param("hash", hash).param("sessionId", sessionId).param("now", timestamp(now)).update();
    }

    @Override
    public void revokeSession(UUID sessionId, Instant now, RevokeReason reason) {
        jdbc.sql("""
                WITH closed AS (UPDATE dms.auth_sessions SET revoked_at = :now, revoke_reason = :reason
                WHERE id = :sessionId AND revoked_at IS NULL RETURNING user_id,revoke_reason)
                INSERT INTO dms.organization_events(id,actor_id,action,request_id)
                SELECT gen_random_uuid(),user_id,'SESSION_REVOKED_' || revoke_reason,:request FROM closed
                """).param("request", com.dms.audit.application.Correlation.id())
                .param("sessionId", sessionId).param("now", timestamp(now)).param("reason", reason.name()).update();
    }

    @Override
    public Optional<ActiveSession> findActiveSession(UUID sessionId, UUID userId, Instant now) {
        return jdbc.sql("""
                SELECT s.id, s.user_id, s.created_at, s.expires_at, u.email, u.email_verified_at IS NOT NULL AS verified
                FROM dms.auth_sessions s JOIN dms.users u ON u.id = s.user_id
                WHERE s.id = :sessionId AND u.id = :userId AND u.enabled AND s.revoked_at IS NULL AND s.expires_at > :now
                """)
                .param("sessionId", sessionId).param("userId", userId).param("now", timestamp(now))
                .query((rs, row) -> new ActiveSession(new Account(rs.getObject("user_id", UUID.class),
                        rs.getString("email")), instant(rs, "created_at"), instant(rs, "expires_at"), rs.getObject("id", UUID.class),rs.getBoolean("verified"))).optional();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet result, String column) throws SQLException {
        OffsetDateTime timestamp = result.getObject(column, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
