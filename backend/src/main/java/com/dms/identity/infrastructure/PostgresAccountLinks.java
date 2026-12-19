package com.dms.identity.infrastructure;

import java.util.Optional;
import java.util.UUID;
import com.dms.identity.application.AccountLinks.Purpose;
import com.dms.identity.application.AccountLinkStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAccountLinks implements AccountLinkStore {
    private final JdbcClient jdbc;
    PostgresAccountLinks(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public void queue(String email, Purpose purpose) {
        jdbc.sql("""
                INSERT INTO dms.account_links (user_id, purpose)
                SELECT id, :purpose FROM dms.users WHERE email=:email AND enabled
                AND ((:purpose='VERIFY' AND email_verified_at IS NULL)
                  OR (:purpose='RESET' AND (email_verified_at IS NOT NULL OR NOT legacy_login)))
                ON CONFLICT (user_id, purpose) DO UPDATE SET requested_at=now(), deliver_after=now()
                WHERE account_links.requested_at < now() - interval '1 minute'
                """).param("purpose", purpose.name()).param("email", email).update();
    }

    @Override public Optional<LinkAccount> lock(byte[] hash, Purpose purpose) {
        return jdbc.sql("""
                SELECT u.id, u.password_hash FROM dms.users u JOIN dms.account_links l ON l.user_id=u.id
                WHERE l.token_hash=:hash AND l.purpose=:purpose AND u.enabled FOR UPDATE OF u
                """).param("hash", hash).param("purpose", purpose.name()).query((rs,n) ->
                    new LinkAccount(rs.getObject(1, UUID.class), rs.getString(2))).optional();
    }

    @Override public boolean consume(UUID user, byte[] hash, Purpose purpose) {
        return jdbc.sql("""
                UPDATE dms.account_links SET token_hash=NULL, expires_at=NULL, deliver_after=NULL
                WHERE user_id=:user AND token_hash=:hash AND purpose=:purpose AND expires_at>clock_timestamp()
                """).param("user", user).param("hash", hash).param("purpose", purpose.name()).update()==1;
    }

    @Override public void replacePassword(UUID user, String encoded) {
        jdbc.sql("UPDATE dms.users SET password_hash=:hash WHERE id=:user")
                    .param("user", user).param("hash", encoded).update();
        jdbc.sql("""
                    WITH closed AS (UPDATE dms.auth_sessions SET revoked_at=now(), revoke_reason='PASSWORD_RESET'
                    WHERE user_id=:user AND revoked_at IS NULL RETURNING user_id)
                    INSERT INTO dms.organization_events(id,actor_id,action,request_id)
                    SELECT gen_random_uuid(),user_id,'SESSION_REVOKED_PASSWORD_RESET',:request FROM closed
                    """).param("request", com.dms.audit.application.Correlation.id()).param("user", user).update();
    }

    @Override public void finish(UUID user) {
        jdbc.sql("UPDATE dms.users SET email_verified_at=coalesce(email_verified_at,now()), legacy_login=false WHERE id=:user")
                .param("user", user).update();
        jdbc.sql("UPDATE dms.account_links SET token_hash=NULL, expires_at=NULL, deliver_after=NULL WHERE user_id=:user")
                .param("user", user).update();
    }

}
